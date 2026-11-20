package com.licencereclaim.google

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.hygiene.SeatHygiene
import com.licencereclaim.persistence.AdminAccountRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.HygieneScanRecord
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.scan.AdminAccountStage
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.scan.Roster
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
import org.springframework.test.web.servlet.get
import org.springframework.web.client.RestClient
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Review Focus 1, ruling 410: a super admin's recovery phone and email are reduced to presence inside the client. The fixture's
 * fake values are in Google's answers and must be in no table, no evidence row, no log line and no API response afterwards.
 */
class RecoveryPrivacyTest : ApiTestBase() {
    @Autowired lateinit var stage: AdminAccountStage
    @Autowired lateinit var facts: AdminAccountRepository
    @Autowired lateinit var evidence: EvidenceRepository
    @Autowired lateinit var hygiene: HygieneRepository

    private lateinit var server: MockWebServer
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val appender = ListAppender<ILoggingEvent>()
    private val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger

    private val phone = "+15550100100"
    private val address = "fixture.recovery@example.net"
    private val leaks = listOf(phone, "5550100100", address, "fixture.recovery")

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setBody(body)

    private val answers = mapOf(
        "g-admin" to json(200, """{"id":"g-admin","recoveryEmail":"$address","recoveryPhone":"$phone"}"""),
        "g-carol" to json(200, """{"id":"g-carol"}"""),
        "g-blank" to json(200, """{"id":"g-blank","recoveryEmail":"  ","recoveryPhone":"$phone"}"""),
        // Not the id asked: nothing may be said of it, whatever it holds.
        "g-other" to json(200, """{"id":"g-someone-else","recoveryEmail":"$address"}"""),
        "g-gone" to json(404, """{"error":{"code":404,"message":"Resource Not Found: userKey","errors":[{"reason":"notFound"}]}}"""),
        // An error body that echoes a value is still never recorded as Google sent it.
        "g-refused" to json(403, """{"error":{"code":403,"message":"Not Authorized to access $phone","errors":[{"reason":"forbidden","message":"$address"}]}}"""),
    )

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val segments = request.requestUrl!!.pathSegments
                if ("directory" in segments) return answers[segments.last()] ?: json(500, "{}")
                return json(200, """{"items":[]}""")
            }
        }
        server.start()
        appender.start()
        root.addAppender(appender)
    }

    @AfterEach
    fun down() {
        root.detachAppender(appender)
        server.shutdown()
    }

    @Test
    fun `a recovery read that fails permanently never throws, and the stage keeps the sign-ins it already read`() {
        val tenant = tenants.create("C-recovery-perm", "recovery-perm.test")
        val admin = GoogleUser("g-admin", "admin@recovery-perm.test", false, false, "/", Instant.parse("2024-01-01T00:00:00Z"), null, isAdmin = true, isSuperAdmin = true)
        seats.upsertAll(tenant.id, listOf(admin))
        val job = jobs.create(tenant.id, 90)
        var calls = 0
        // The sign-in read gets its token; the recovery read's token refresh then fails as Google refusing the grant would.
        val client = HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(),
            accessToken = { if (calls++ == 0) "t" else throw GooglePermissionDeniedException("token refused") }, customerId = "C1",
            rawRecorder = RawResponseRecorder { api, endpoint, params, body, status -> evidence.record(tenant.id, job.id, api, endpoint, params, body, status) },
            adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
            maxAttempts = 2, baseBackoffMs = 1,
        )
        assertThat(client.getRecoveryPresence(listOf("g-x", "g-y")).byUserId)
            .describedAs("every user unread, nothing thrown").containsExactlyEntriesOf(mapOf("g-x" to RecoveryPresence.UNREAD, "g-y" to RecoveryPresence.UNREAD))

        calls = 0
        stage.run(tenant, job, client, Roster(listOf(admin), emptyList()))
        val fact = facts.facts(tenant.id, job.id).getValue(ReclamationCalculator.seatIdFor(tenant.id, "g-admin"))
        assertThat(fact.signInState).isEqualTo(SignInState.READ)
        assertThat(fact.recoveryState).isEqualTo(RecoveryState.UNREAD)
    }

    @Test
    fun `the fixture's recovery phone and address reach no table, evidence row, log line or response, and only presence is kept`() {
        val tenant = tenants.create("C-recovery", "recovery.test")
        val names = listOf("admin", "carol", "blank", "other", "gone")
        val users = names.map {
            GoogleUser("g-$it", "$it@recovery.test", false, false, "/", Instant.parse("2024-01-01T00:00:00Z"), null, isAdmin = true, isSuperAdmin = true)
        }
        seats.upsertAll(tenant.id, users)
        val job = jobs.create(tenant.id, 90)
        val client = HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
            rawRecorder = RawResponseRecorder { api, endpoint, params, body, status -> evidence.record(tenant.id, job.id, api, endpoint, params, body, status) },
            adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
            maxAttempts = 2, baseBackoffMs = 1,
        )

        stage.run(tenant, job, client, Roster(users, emptyList()))

        fun seat(name: String) = ReclamationCalculator.seatIdFor(tenant.id, "g-$name")
        val stored = facts.facts(tenant.id, job.id)
        assertThat(stored[seat("admin")]!!.let { Triple(it.recoveryState, it.recoveryEmailSet, it.recoveryPhoneSet) })
            .isEqualTo(Triple(RecoveryState.READ, true, true))
        assertThat(stored[seat("carol")]!!.let { Triple(it.recoveryState, it.recoveryEmailSet, it.recoveryPhoneSet) })
            .isEqualTo(Triple(RecoveryState.READ, false, false))
        assertThat(stored[seat("blank")]!!.let { Triple(it.recoveryState, it.recoveryEmailSet, it.recoveryPhoneSet) })
            .isEqualTo(Triple(RecoveryState.READ, false, true))
        listOf("other", "gone").forEach { assertThat(stored[seat(it)]!!.recoveryState).describedAs(it).isEqualTo(RecoveryState.UNREAD) }

        // A 403 stops the rest: the one after it is never asked. Its error body, echoing the values, is not recorded as sent.
        val refused = client.getRecoveryPresence(listOf("g-refused", "g-after"))
        assertThat(refused.byUserId).containsExactlyEntriesOf(mapOf("g-refused" to RecoveryPresence.UNREAD, "g-after" to RecoveryPresence.UNREAD))
        // Only users.get with its own mask: the users listing is never asked for anyone's recovery details.
        val recoveryAsks = asked.filter { "directory" in it.requestUrl!!.pathSegments }
        assertThat(recoveryAsks.map { it.requestUrl!!.pathSegments.last() }).containsExactlyInAnyOrder("g-admin", "g-carol", "g-blank", "g-other", "g-gone", "g-refused")
        assertThat(recoveryAsks).allSatisfy { assertThat(it.requestUrl!!.queryParameter("fields")).isEqualTo("id,recoveryEmail,recoveryPhone") }

        val recorded = jdbc.sql("select response_body::text from scan_evidence where scan_job_id = ? and endpoint = 'users.get recovery'")
            .param(job.id).query(String::class.java).list()
        assertThat(recorded).hasSize(6)
        assertThat(recorded.joinToString()).contains("[present]").contains("[absent]").contains("forbidden")
        // Ruling 487: whether each key was in Google's answer at all, so a later check can tell "not set" from "not returned".
        val byId = recorded.map { objectMapper.readTree(it) }.filter { it.has("id") }.associateBy { it["id"].asText() }
        assertThat(byId.getValue("g-admin")["keysReturned"].toString()).isEqualTo("""{"recoveryEmail":true,"recoveryPhone":true}""")
        assertThat(byId.getValue("g-carol")["keysReturned"].toString()).isEqualTo("""{"recoveryEmail":false,"recoveryPhone":false}""")
        assertThat(byId.getValue("g-blank")["keysReturned"].toString()).isEqualTo("""{"recoveryEmail":true,"recoveryPhone":true}""")

        // The scan finishes, so the hygiene screen's response can be read too.
        hygiene.save(tenant.id, job.id, HygieneScanRecord(true, null, LocalDate.of(2026, 11, 17), true),
            users.map { SeatHygiene(ReclamationCalculator.seatIdFor(tenant.id, it.id), true, true, null, 1, 0, null, null, null, null, null, superAdmin = true) })
        jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 11, 17))
        val dto = mockMvc.get("/api/v1/scans/${job.id}/hygiene") { signedIn(tenant.id) }.andReturn().response.contentAsString
        assertThat(dto).contains("admin@recovery.test")

        val tables = jdbc.sql("select table_name from information_schema.tables where table_schema = 'public' and table_type = 'BASE TABLE'")
            .query(String::class.java).list()
        assertThat(tables).contains("scan_evidence", "admin_account_fact")
        val leaking = tables.filter { table ->
            leaks.any { value -> jdbc.sql("select count(*) from \"$table\" x where x::text like ?").param("%$value%").query(Int::class.java).single() > 0 }
        }
        assertThat(leaking).describedAs("tables holding a recovery value").isEmpty()
        val logged = appender.list.joinToString("\n") { e ->
            e.formattedMessage + generateSequence(e.throwableProxy) { it.cause }.joinToString { it.message.orEmpty() }
        }
        leaks.forEach { assertThat(logged).doesNotContain(it) }
        leaks.forEach { assertThat(dto).doesNotContain(it) }
    }
}
