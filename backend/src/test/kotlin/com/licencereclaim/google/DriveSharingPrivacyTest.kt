package com.licencereclaim.google

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.DriveFixtures.DOC_ID
import com.licencereclaim.google.DriveFixtures.SHARED_DRIVE
import com.licencereclaim.google.DriveFixtures.TITLE
import com.licencereclaim.google.DriveFixtures.event
import com.licencereclaim.google.DriveFixtures.item
import com.licencereclaim.google.DriveFixtures.p
import com.licencereclaim.google.DriveFixtures.page
import com.licencereclaim.google.DriveFixtures.pb
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.DriveSharingRepository
import com.licencereclaim.persistence.DriveUse
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuCoverage
import com.licencereclaim.scan.AddOnStage
import com.licencereclaim.scan.AdminAccountStage
import com.licencereclaim.scan.AdminLogStage
import com.licencereclaim.scan.AiSeatStage
import com.licencereclaim.scan.CustomerReportStage
import com.licencereclaim.scan.DormancyStage
import com.licencereclaim.scan.DriveSharingStage
import com.licencereclaim.scan.EditionStage
import com.licencereclaim.scan.ForwardingStage
import com.licencereclaim.scan.HygieneStage
import com.licencereclaim.scan.LeaverStage
import com.licencereclaim.scan.MailDnsStage
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.scan.Roster
import com.licencereclaim.scan.SavingsRecomputeService
import com.licencereclaim.scan.ScanFailureWriter
import com.licencereclaim.scan.ScanOrchestrator
import com.licencereclaim.scan.SecurityReadStage
import com.licencereclaim.signedIn
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.test.web.servlet.get
import org.springframework.web.client.RestClient
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Review Focus 1 (drive sharing spec §9): Google's answers carry the canary title, the canary file id, a shared drive's name and
 * outside people's local parts on every event. After a whole scan through the real client, stage and repository, and a second
 * read with the coverage probe, none of them is in any table, any evidence row, any log line at TRACE, or any API response.
 */
class DriveSharingPrivacyTest : ApiTestBase() {
    @Autowired lateinit var repo: DriveSharingRepository
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var evidence: EvidenceRepository
    @Autowired lateinit var dormancyStage: DormancyStage
    @Autowired lateinit var failures: ScanFailureWriter
    @Autowired lateinit var aiSeatStage: AiSeatStage
    @Autowired lateinit var hygieneStage: HygieneStage
    @Autowired lateinit var forwardingStage: ForwardingStage
    @Autowired lateinit var editionStage: EditionStage
    @Autowired lateinit var leaverStage: LeaverStage
    @Autowired lateinit var addOnStage: AddOnStage
    @Autowired lateinit var adminLogStage: AdminLogStage
    @Autowired lateinit var adminAccountStage: AdminAccountStage
    @Autowired lateinit var mailDnsStage: MailDnsStage
    @Autowired lateinit var customerReportStage: CustomerReportStage
    @Autowired lateinit var recompute: SavingsRecomputeService
    @Autowired lateinit var securityReadStage: SecurityReadStage
    @Autowired lateinit var findingRepo: com.licencereclaim.persistence.FindingRepository
    @Autowired lateinit var proposalRepo: com.licencereclaim.persistence.ProposalRepository

    private lateinit var server: MockWebServer
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val appender = ListAppender<ILoggingEvent>()
    private val traced = listOf("com.licencereclaim", "org.springframework.web", "org.springframework.http", "okhttp3", "mockwebserver")
    private val levels = mutableMapOf<String, Level?>()

    private val sharee = "client-secret-local"
    private val gmailLocal = "someone-secret-local"
    private val member = "contractor-secret-local"
    private val outsideActor = "outsider-secret-local"
    private val canaries = listOf(TITLE, DOC_ID, DOC_ID.lowercase(), SHARED_DRIVE, sharee, gmailLocal, member, outsideActor)

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    private fun ago(days: Long) = now.minus(Duration.ofDays(days)).toString()
    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    private val owner = "bs-active-0@fixture.example"
    private val other = "bs-active-1@fixture.example"

    /** The fixture: every counted kind, internal sharing, a shared drive, an outside-owned file, and errors that echo the title. */
    private fun answer(name: String): MockResponse = when (name) {
        DriveLogEvents.PUBLISH -> json(200, page(item(ago(12), "p1", owner,
            event(name, p("owner", owner), p("new_publish_visibility", "public_on_the_web"), p("doc_type", "document")))))
        DriveLogEvents.MEMBERSHIP -> json(200, page(item(ago(8), "m1", other,
            event(name, p("owner", SHARED_DRIVE), pb("owner_is_shared_drive", true), p("membership_change_type", "add_to_shared_drive"),
                p("added_role", "writer"), p("target_user", "$member@agency-outside.example"), docId = null))))
        DriveLogEvents.VISIBILITY -> json(200, page(
            item(ago(5), "v1", owner, event(name, p("owner", owner), p("new_value", "public_on_the_web"))),
            item(ago(6), "v2", other, event(name, p("owner", SHARED_DRIVE), pb("owner_is_shared_drive", true), p("new_value", "people_with_link"), docId = "SHAREDDRIVEFILE$DOC_ID")),
            item(ago(4), "v3", "owner@other-company.example", event(name, p("owner", "owner@other-company.example"), p("new_value", "people_with_link"))),
            next = "next-v",
        )).takeIf { asked.count { it.requestUrl!!.queryParameter("eventName") == name } % 2 == 1 }
            ?: json(200, page(item(ago(3), "v4", owner, event(name, p("owner", owner), p("new_value", "people_with_link"), title = "$TITLE second page"))))
        DriveLogEvents.USER_ACCESS -> json(200, page(
            item(ago(10), "u1", other, event(name, p("owner", other), p("target_user", "$sharee@partner-outside.example"), p("new_value", "can_view"), p("visibility_change", "external"))),
            item(ago(9), "u2", "$outsideActor@partner-outside.example", event(name, p("owner", other), p("target_user", "$gmailLocal@gmail.com"), p("new_value", "can_edit"))),
            item(ago(8), "u3", other, event(name, p("owner", other), p("target_user", "bs-active-2@fixture.example"), p("new_value", "can_edit"))),
        ))
        DriveLogEvents.ACCESS_SCOPE_HR -> json(400, """{"error":{"code":400,"message":"No such event for $TITLE ($DOC_ID)","errors":[{"reason":"invalid","message":"$TITLE"}]}}""")
        else -> json(200, page())
    }

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val url = request.requestUrl!!
                val name = url.queryParameter("eventName")
                if (name != null) return answer(name)
                // The probe: a seat's own Drive events, with someone else's file and a shared drive item among them.
                val email = url.pathSegments[url.pathSegments.size - 3]
                if (email.startsWith("bp-active-1")) return json(403, """{"error":{"code":403,"message":"$TITLE is not yours","errors":[{"reason":"forbidden"}]}}""")
                return json(200, page(item(ago(1), "pr", email,
                    event("edit", p("owner", "bs-active-0@fixture.example")),
                    event("view", p("owner", SHARED_DRIVE), pb("owner_is_shared_drive", true)),
                    event("rename", p("owner", email), p("old_value", "$TITLE old"), p("new_value", "$TITLE new")))))
            }
        }
        server.start()
        appender.start()
        traced.forEach { name ->
            val logger = LoggerFactory.getLogger(name) as Logger
            levels[name] = logger.level
            logger.level = Level.TRACE
        }
        (LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger).addAppender(appender)
    }

    @AfterEach
    fun down() {
        (LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger).detachAppender(appender)
        traced.forEach { (LoggerFactory.getLogger(it) as Logger).level = levels[it] }
        server.shutdown()
    }

    private fun http(tenantId: UUID, job: () -> UUID) = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { api, endpoint, params, body, status -> evidence.record(tenantId, job(), api, endpoint, params, body, status) },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1,
    )

    /** The fixture domain for every other read; the Drive log through the real HTTP client. */
    private class DriveOverHttp(private val http: HttpGoogleWorkspaceClient) : GoogleWorkspaceClient by FixtureDomain.client {
        override fun getDriveSharingEvents(start: Instant, budget: Duration, probeEmails: (Set<String>) -> List<String>, ownDomains: Set<String>) =
            http.getDriveSharingEvents(start, budget, probeEmails, ownDomains)
    }

    private fun stage() = DriveSharingStage(repo, seats, FeatureGates(agentProps, driveSharingEnabled = true))

    private fun orchestrator() = ScanOrchestrator(
        tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, SyncTaskExecutor(), SyncTaskExecutor(),
        failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage,
        mailDnsStage, customerReportStage, recompute, securityReadStage, Duration.ofSeconds(60), driveSharing = stage(),
    )

    @Test
    fun `no title, file id, shared drive name or outside local part reaches a table, an evidence row, a log line or a response`() {
        seedPrices()
        val tenant = tenants.create("C-drive-privacy", "drive-privacy.test")
        val latestJob = { jdbc.sql("select id from scan_job where tenant_id = ? order by started_at desc limit 1").param(tenant.id).query(UUID::class.java).single() }

        // A whole scan, the Drive read last.
        val job = orchestrator().runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, DriveOverHttp(http(tenant.id, latestJob)), FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(asked.mapNotNull { it.requestUrl!!.queryParameter("eventName") }.distinct()).containsExactlyElementsOf(DriveLogEvents.NAMES)
        val scan = repo.scan(tenant.id, job.id)!!
        assertThat(scan.fetched).isTrue()
        assertThat(scan.notReadable).containsExactly(DriveLogEvents.ACCESS_SCOPE_HR)
        assertThat(scan.outsideOwnerEvents).isEqualTo(1)
        val seat = { local: String -> ReclamationCalculator.seatIdFor(tenant.id, local) }
        val rows = repo.owners(tenant.id, job.id)
        val ownerRow = rows.single { it.kind == DriveOwnerKind.SEAT && it.seatId == seat("bs-active-0") }
        assertThat(listOf(ownerRow.publicFiles, ownerRow.publishedFiles, ownerRow.linkFiles)).containsExactly(1, 1, 1)
        val sharerRow = rows.single { it.kind == DriveOwnerKind.SEAT && it.seatId == seat("bs-active-1") }
        assertThat(sharerRow.outsideFiles).isEqualTo(1)
        assertThat(sharerRow.outsideFileDomains).containsExactly("gmail.com", "partner-outside.example")
        val driveRow = rows.single { it.kind == DriveOwnerKind.SHARED_DRIVE }
        assertThat(driveRow.seatId).isEqualTo(seat("bs-active-1"))
        assertThat(driveRow.outsideMembers).isEqualTo(1)
        assertThat(driveRow.memberDomains).containsExactly("agency-outside.example")
        assertThat(driveRow.outsideFileDomains).isEmpty()

        // A second read, through the stage alone, where the coverage probe runs on seats that used Drive.
        val second = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val users = FixtureDomain.client.listUsers()
        val roster = Roster(users, FixtureDomain.client.listLicenceAssignments().keyedByDirectoryId(users))
        val active = mapOf(
            seat("bp-active-0") to now.minus(Duration.ofDays(1)), seat("bp-active-1") to now.minus(Duration.ofDays(2)),
            seat("ent-active-0") to now.minus(Duration.ofDays(1)),
        )
        stage().run(tenants.find(tenant.id)!!, second, DriveOverHttp(http(tenant.id) { second.id }), roster, DriveUse(active, users.map { seat(it.id) }.toSet()))
        val probes = asked.filter { it.requestUrl!!.queryParameter("eventName") == null }
        assertThat(probes).describedAs("bp-active-0, bp-active-1 (refused), and none after the refusal").hasSize(2)
        val coverage = repo.scan(tenant.id, second.id)!!.coverage
        assertThat(coverage[FixtureDomain.SKU_STANDARD]).isEqualTo(SkuCoverage.LOGGED)
        assertThat(coverage[FixtureDomain.SKU_PLUS]).describedAs("bp-active-0's own file was in its answer").isEqualTo(SkuCoverage.LOGGED)
        assertThat(coverage[FixtureDomain.SKU_ENTERPRISE]).isEqualTo(SkuCoverage.UNREAD)
        assertThat(coverage[FixtureDomain.SKU_FRONTLINE]).isEqualTo(SkuCoverage.NO_SIGNAL)

        // The API: the scan's whole evidence bundle, every page, as an admin would open it.
        val responses = mutableListOf<String>()
        var pageNo = 0
        do {
            val body = mockMvc.get("/api/v1/seats/${seat("bs-active-0")}/evidence?scope=job&jobId=${job.id}&size=200&page=$pageNo") { signedIn(tenant.id) }
                .andReturn().response.contentAsString
            responses += body
            pageNo++
        } while (objectMapper.readTree(body)["rows"].size() == 200)
        assertThat(responses.joinToString()).contains("activities.list drive publish_change", "radarFile", "***@partner-outside.example")
        responses += mockMvc.get("/api/v1/scans/${job.id}") { signedIn(tenant.id) }.andReturn().response.contentAsString

        // Security's endpoint with the gate on (Batch B carry, Task 5), and Ask Radar's answer from the same rows.
        val controller = com.licencereclaim.api.DriveSharingController(tenants, jobs, repo, seats, results, findingRepo, proposalRepo, FeatureGates(agentProps, driveSharingEnabled = true))
        val request = org.springframework.mock.web.MockHttpServletRequest().apply {
            setSession(org.springframework.mock.web.MockHttpSession().also { sess -> com.licencereclaim.signedInAttributes(tenant.id).forEach(sess::setAttribute) })
        }
        val endpoint = controller.driveSharing(job.id, request)
        assertThat(endpoint.body!!.state).isEqualTo(com.licencereclaim.drive.DriveSharingState.PARTIAL)
        assertThat(endpoint.body!!.rows).isNotEmpty()
        responses += objectMapper.writeValueAsString(endpoint.body)
        val askScan = com.licencereclaim.ask.AskScan(
            job.id, job.startedAt!!, java.time.LocalDate.now(), 0, false, 90, java.time.ZoneOffset.UTC, java.time.LocalDate.now(),
            com.licencereclaim.money.Currency.EUR, com.licencereclaim.savings.PlanType.UNKNOWN, null, "drive-privacy.test", "Radar", false,
        )
        responses += objectMapper.writeValueAsString(com.licencereclaim.ask.SecurityAnswers.driveSharedOutside(
            askScan, com.licencereclaim.ask.DriveInputs(scan, rows, seats.emails(tenant.id), results.skuNames(tenant.id, job.id), null),
        ))

        // The agent's side (Batch B carry): the briefing facts and their email, and the finding and review built from the rows.
        val on = FeatureGates(agentProps, driveSharingEnabled = true)
        val drive = com.licencereclaim.agent.DriveBriefingReader(repo, jobs, results, on).facts(tenants.find(tenant.id)!!, job)
        assertThat(drive.empty).describedAs("the first read's news has something to brief").isFalse()
        val facts = com.licencereclaim.agent.BriefingFixtures.priced().copy(drive = drive)
        responses += objectMapper.writeValueAsString(facts)
        val links = com.licencereclaim.agent.BriefingEmail.Links("https://app.test/home", { "https://app.test/p/$it" }, "https://app.test/u", "https://app.test/s")
        val email = com.licencereclaim.agent.BriefingEmail.render(facts, com.licencereclaim.agent.BriefingTemplate.write(facts), emptyMap(), links, "Radar", "a@app.test")
        responses += email.text
        responses += email.html
        listOf("@", "partner-outside", "agency-outside", "gmail", "other-company").forEach { leak ->
            assertThat(email.text.replace("a@app.test", "")).describedAs("the email names nobody and no outside domain").doesNotContain(leak)
            assertThat(email.html.replace("a@app.test", "")).describedAs("nor does its HTML").doesNotContain(leak)
        }
        val candidates = com.licencereclaim.agent.FindingProducers.drivePublic(com.licencereclaim.agent.FindingInputs(
            currency = com.licencereclaim.money.Currency.EUR, verdicts = emptyList(), savingsLines = emptyList(), activePricedLines = emptyList(),
            neverUsedSeatSkus = emptyMap(), atRiskBeforeRenewalSeatIds = emptySet(), unusedAiAddons = emptyList(), hygiene = emptyList(),
            hygieneFetched = false, forwardingBySeat = emptyMap(), sharedMailboxSeats = emptyList(), editionOversized = null, unassigned = null,
            currentSeatIds = emptySet(), previousSeatIds = null, releasedLicenceValueBySeat = emptyMap(), previousAdminSeatIds = null,
            previousForwardingSeatIds = null, unavailableKinds = emptySet(), drive = scan, driveOwners = rows,
        ))
        assertThat(candidates.map { it.subjectId }).contains(seat("bs-active-0"), seat("bs-active-1"))
        candidates.forEach { c ->
            responses += objectMapper.writeValueAsString(c.details)
            val d = com.licencereclaim.agent.DriveFindingDetails.of(objectMapper.readValue(objectMapper.writeValueAsString(
                mapOf("details" to c.details)), Map::class.java).let { m ->
                com.licencereclaim.agent.Finding(
                    UUID.randomUUID(), tenant.id, c.kind, c.subjectType, c.subjectId, null, c.key, null, null, null, c.confidence,
                    @Suppress("UNCHECKED_CAST") (m["details"] as Map<String, Any?>), now, now, job.id, job.id, null, null,
                    com.licencereclaim.agent.AdminState.OPEN, null, null,
                )
            })!!
            responses += com.licencereclaim.agent.ProposalText.drivePublic(d, "owner@fixture.example", d.sharedDrive, settingsOpen = false)
        }

        // Every table, every row, as text.
        val tables = jdbc.sql("select table_name from information_schema.tables where table_schema = 'public' and table_type = 'BASE TABLE'")
            .query(String::class.java).list()
        assertThat(tables).contains("scan_evidence", "drive_sharing_scan", "drive_sharing_owner")
        val evidenceRows = jdbc.sql("select count(*) from scan_evidence where endpoint like 'activities.list drive%'").query(Int::class.java).single()
        assertThat(evidenceRows).describedAs("the Drive pages were recorded, so the scan below has something to find").isGreaterThanOrEqualTo(11)
        val leaking = tables.filter { table ->
            canaries.any { value -> jdbc.sql("select count(*) from \"$table\" x where x::text ilike ?").param("%$value%").query(Int::class.java).single() > 0 }
        }
        assertThat(leaking).describedAs("tables holding a title, a file id, a shared drive name or an outside local part").isEmpty()

        val logged = appender.list.joinToString("\n") { e ->
            e.formattedMessage + generateSequence(e.throwableProxy) { it.cause }.joinToString { it.message.orEmpty() }
        }
        assertThat((LoggerFactory.getLogger(HttpGoogleWorkspaceClient::class.java) as Logger).isTraceEnabled).describedAs("logging was captured at TRACE").isTrue()
        assertThat(appender.list).describedAs("the appender saw the scan").isNotEmpty()
        canaries.forEach { assertThat(logged).describedAs("logs").doesNotContainIgnoringCase(it) }
        canaries.forEach { c -> responses.forEach { assertThat(it).describedAs("a response").doesNotContainIgnoringCase(c) } }

        // Spec §4.6: the stage's own line holds codes and counts, never an address or a domain.
        val stageLines = appender.list.filter { it.loggerName == DriveSharingStage::class.java.name }.map { it.formattedMessage }
        assertThat(stageLines).hasSize(2)
        stageLines.forEach { line ->
            assertThat(line).contains("drive sharing for scan", "publish_change=READ")
            listOf("@", "fixture.example", "partner-outside", "agency-outside", "gmail", "other-company").forEach { assertThat(line).doesNotContain(it) }
        }
    }
}
