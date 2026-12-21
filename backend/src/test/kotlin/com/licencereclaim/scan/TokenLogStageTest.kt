package com.licencereclaim.scan

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.TokenEvent
import com.licencereclaim.google.TokenLogEvents
import com.licencereclaim.google.TokenLogListing
import com.licencereclaim.google.TokenLogRead
import com.licencereclaim.google.TokenNameRead
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TokenLogRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.SyncTaskExecutor
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Token log spec §3 and §6, rulings 805, 815, 817, 825: the read's states as stored, the stage isolated from the scan, the flag off. */
class TokenLogStageTest : ApiTestBase() {
    @Autowired lateinit var repo: TokenLogRepository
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

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    private fun stage(on: Boolean = true) = TokenLogStage(repo, FeatureGates(agentProps, tokenLogEnabled = on), Clock.fixed(now, ZoneOffset.UTC))

    private class TokenOnly(
        private val events: List<TokenEvent> = emptyList(),
        private val read: Map<String, TokenNameRead> = TokenLogEvents.NAMES.associateWith { TokenNameRead.READ },
        private val refused: String? = null,
        private val reasons: Map<String, String> = emptyMap(),
    ) : GoogleWorkspaceClient by FixtureDomain.client {
        val calls = AtomicInteger()
        var start: Instant? = null
        override fun getTokenLogEvents(start: Instant, budget: Duration): TokenLogListing {
            calls.incrementAndGet()
            this.start = start
            if (refused != null) return TokenLogListing(emptyList(), TokenLogEvents.NAMES.associateWith { TokenNameRead.UNREAD }, TokenLogEvents.NAMES.associateWith { TokenLogRead.REFUSED }, refused)
            return TokenLogListing(events, read, reasons, null)
        }
    }

    private var n = 0
    private fun ev(name: String, client: String? = "zoom-id", app: String? = "Zoom", person: String? = "p1", daysAgo: Long = 2) =
        TokenEvent("k${n++}", name, now.minus(Duration.ofDays(daysAgo)), client, app, person)

    @Test
    fun `a full read stores the window, every name read and one row per app`() {
        val t = tenants.create("C-tl-read", "tl-read.test")
        val job = jobs.create(t.id, 90)
        val client = TokenOnly(listOf(ev("request"), ev("request", person = "p2"), ev("authorize", client = "slack-id", app = "Slack"), ev("revoke", client = null, app = null)))
        stage().run(t, job, client)
        assertThat(client.calls.get()).isOne()
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.fetched).isTrue()
        assertThat(scan.read).containsExactlyInAnyOrderElementsOf(TokenLogEvents.NAMES)
        assertThat(scan.windowEnd).isEqualTo(now)
        // The window never starts after it ends: the job can start a second after [now] was taken.
        assertThat(scan.windowStart).isEqualTo(minOf(job.startedAt!!, now).truncatedTo(ChronoUnit.SECONDS).minus(Duration.ofDays(30)))
        assertThat(client.start).isEqualTo(scan.windowStart)
        assertThat(scan.eventsSeen).isEqualTo(4)
        assertThat(scan.unattributedEvents).isOne()
        assertThat(scan.unattributedRevokes).describedAs("ruling 830: the revoke named no app").isOne()
        assertThat(scan.unattributedRequests + scan.unattributedGrants).isZero()
        val apps = repo.apps(t.id, job.id)
        assertThat(apps.map { Triple(it.clientId, it.requesters, it.granters) }).containsExactlyInAnyOrder(Triple("slack-id", 0, 1), Triple("zoom-id", 2, 0))
    }

    @Test
    fun `a refused read is stored as REFUSED with its code, an unread one with its reason, and a partial read keeps what it read`() {
        val t = tenants.create("C-tl-states", "tl-states.test")
        val j1 = jobs.create(t.id, 90)
        stage().run(t, j1, TokenOnly(refused = "HTTP_403:forbidden"))
        assertThat(repo.scan(t.id, j1.id)!!.let { it.fetched to it.unavailableReason }).isEqualTo(false to "REFUSED:HTTP_403:forbidden")

        val j2 = jobs.create(t.id, 90)
        stage().run(t, j2, TokenOnly(read = TokenLogEvents.NAMES.associateWith { TokenNameRead.UNREAD }, reasons = TokenLogEvents.NAMES.associateWith { TokenLogRead.PERMISSION_DENIED }))
        assertThat(repo.scan(t.id, j2.id)!!.let { it.fetched to it.unavailableReason }).isEqualTo(false to TokenLogRead.PERMISSION_DENIED)

        val j3 = jobs.create(t.id, 90)
        stage().run(
            t, j3,
            TokenOnly(
                events = listOf(ev("request"), ev("authorize"), ev("revoke")),
                read = mapOf("request" to TokenNameRead.READ, "revoke" to TokenNameRead.NOT_READABLE, "authorize" to TokenNameRead.PARTIAL),
            ),
        )
        val s3 = repo.scan(t.id, j3.id)!!
        assertThat(s3.fetched).isTrue()
        assertThat(s3.read).containsExactly("request")
        assertThat(s3.partial).containsExactly("authorize")
        assertThat(s3.notReadable).containsExactly("revoke")
        assertThat(s3.eventsSeen).describedAs("an event of a name not read is never counted").isEqualTo(2)
        assertThat(repo.apps(t.id, j3.id).single().revokes).isZero()
    }

    @Test
    fun `ruling 815 - more than 200 apps keeps 200, the most asked first, and counts the rest`() {
        val t = tenants.create("C-tl-cap", "tl-cap.test")
        val job = jobs.create(t.id, 90)
        val events = (1..205).map { i -> ev("authorize", client = "app-$i", app = "App $i", daysAgo = (i % 20).toLong()) } + ev("request", client = "app-300", app = "Asked")
        stage().run(t, job, TokenOnly(events))
        val apps = repo.apps(t.id, job.id)
        assertThat(apps).hasSize(TokenLogRepository.MAX_APPS)
        assertThat(apps.map { it.clientId }).contains("app-300")
        assertThat(repo.scan(t.id, job.id)!!.moreApps).isEqualTo(6)
    }

    @Test
    fun `Spring hands the scan orchestrator the token stage, off by default`() {
        val field = ScanOrchestrator::class.java.getDeclaredField("tokenLog").apply { isAccessible = true }
        val wired = field.get(orchestrator) as TokenLogStage?
        assertThat(wired).isNotNull()
        assertThat(wired!!.enabled(tenants.create("C-tl-wired", "tl-wired.test"))).describedAs("TOKEN_LOG_ENABLED unset").isFalse()
    }

    private fun orchestrator(token: TokenLogStage?) = ScanOrchestrator(
        tenants, jobs, results, evidence, objectMapper, rosterStage, dormancyStage, SyncTaskExecutor(), SyncTaskExecutor(),
        failures, aiSeatStage, hygieneStage, forwardingStage, editionStage, leaverStage, addOnStage, adminLogStage, adminAccountStage,
        mailDnsStage, customerReportStage, recompute, securityReadStage, Duration.ofSeconds(60), tokenLog = token,
    )

    @Test
    fun `a token read that throws leaves the scan finished, with the read stored as unknown`() {
        seedPrices()
        val t = tenants.create("C-tl-throws", "tl-throws.test")
        val throwing = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getTokenLogEvents(start: Instant, budget: Duration): TokenLogListing = throw IllegalStateException("simulated bug in the token read")
        }
        val job = orchestrator(stage()).runNow(t.id, FixtureDomain.THRESHOLD_DAYS, throwing, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(results.verdicts(t.id, job.id)).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.fetched).isFalse()
        assertThat(scan.unavailableReason).isEqualTo(TokenLogStage.STAGE_ERROR)
        assertThat(scan.unread).containsExactlyInAnyOrderElementsOf(TokenLogEvents.NAMES)
    }

    @Test
    fun `ruling 817 - with the flag off a scan is what it was without the stage, with no request, no row, the same evidence and figures`() {
        seedPrices()
        fun scan(tag: String, token: TokenLogStage?): Triple<UUID, UUID, TokenOnly> {
            val t = tenants.create("C-tl-parity-$tag", "tl-parity-$tag.test")
            val client = TokenOnly(listOf(ev("request")))
            val job = orchestrator(token).runNow(t.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
            assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
            return Triple(t.id, job.id, client)
        }
        val (tNone, jNone, _) = scan("none", null)
        val (tOff, jOff, offClient) = scan("off", stage(on = false))
        val (tOn, jOn, onClient) = scan("on", stage(on = true))

        assertThat(offClient.calls.get()).isZero()
        assertThat(onClient.calls.get()).isOne()
        fun same(text: String) = text.replace(Regex("tl-parity-(none|off|on)\\.test"), "D")
        fun endpoints(t: UUID, j: UUID) = evidence.all(t, j).map { it.api to same(it.endpoint) }.sortedBy { "${it.first} ${it.second}" }
        assertThat(endpoints(tOff, jOff)).isEqualTo(endpoints(tNone, jNone))
        assertThat(endpoints(tOn, jOn) - endpoints(tNone, jNone).toSet()).containsExactly("reports" to "activities.list token")
        fun bodies(t: UUID, j: UUID) = evidence.all(t, j).map { same(it.responseBody) }.sorted()
        assertThat(bodies(tOff, jOff)).isEqualTo(bodies(tNone, jNone))
        listOf("token_log_scan", "token_log_app").forEach { table ->
            assertThat(jdbc.sql("select count(*) from $table where tenant_id in (?, ?)").params(tNone, tOff).query(Int::class.java).single()).describedAs(table).isZero()
        }
        assertThat(repo.scan(tOn, jOn)).isNotNull()
        fun verdicts(t: UUID, j: UUID) = results.verdicts(t, j).map { Triple(it.state, it.daysInactive, it.determiningSignal) }.sortedBy { it.toString() }
        fun savings(t: UUID, j: UUID) = results.savingsLines(t, j).let { ls -> ls.size to ls.sumOf { it.monthlyAmount?.minorUnits ?: 0L } }
        assertThat(verdicts(tOff, jOff)).isEqualTo(verdicts(tNone, jNone))
        assertThat(verdicts(tOn, jOn)).isEqualTo(verdicts(tNone, jNone))
        assertThat(savings(tOn, jOn)).isEqualTo(savings(tNone, jNone))
        assertThat(jobs.find(tOn, jOn)!!.status).isEqualTo(jobs.find(tNone, jNone)!!.status)
    }
}
