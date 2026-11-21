package com.licencereclaim.google

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.TokenFixtures.CANARY_EMAIL
import com.licencereclaim.google.TokenFixtures.CANARY_IP
import com.licencereclaim.google.TokenFixtures.CANARY_REQUESTER
import com.licencereclaim.google.TokenFixtures.CANARY_SCOPE
import com.licencereclaim.google.TokenFixtures.Ev
import com.licencereclaim.google.TokenFixtures.page
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TokenLogRepository
import com.licencereclaim.scan.TokenLogStage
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
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.web.client.RestClient

/**
 * Token log spec §4 and §7, rulings 809, 819, 827 (review M5): Google's answers carry requester and actor addresses, a scope, an IP
 * address and an address inside an app's name, and an error body echoes an address. After a read through the real client, the
 * stage and the repository, none of them is in any table, any evidence row, any log line at TRACE, or Security's answer.
 */
@TestPropertySource(properties = ["licencereclaim.token-log.enabled=true"])
class TokenLogPrivacyTest : ApiTestBase() {
    @Autowired lateinit var repo: TokenLogRepository
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var evidence: EvidenceRepository

    private lateinit var server: MockWebServer
    private val appender = ListAppender<ILoggingEvent>()
    private val traced = listOf("com.licencereclaim", "org.springframework.web", "org.springframework.http", "okhttp3", "mockwebserver")
    private val levels = mutableMapOf<String, Level?>()
    private val appOwner = "canary.owner"
    private val clientOwner = "canary.client"
    private val canaries = listOf("canary.person", "canary.requester", appOwner, clientOwner, CANARY_SCOPE, CANARY_IP)

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    private fun answer(name: String): MockResponse = when (name) {
        TokenLogEvents.REQUEST -> json(200, page(Ev("request", qualifier = "r1", requester = CANARY_REQUESTER), Ev("request", qualifier = "r2", actor = CANARY_EMAIL)))
        TokenLogEvents.REVOKE -> json(400, """{"error":{"code":400,"message":"no revoke for $CANARY_EMAIL","errors":[{"reason":"invalid","message":"$CANARY_REQUESTER"}]}}""")
        else -> json(200, page(
            Ev("authorize", qualifier = "a1", app = "Mailer for $appOwner@partner.example", client = "mailer-id"),
            // Re-review N2: a client ID shaped like an address is masked in the evidence and never trusted as a key.
            Ev("authorize", qualifier = "a2", app = "Service app", client = "$clientOwner@partner.example"),
        ))
    }

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request.requestUrl!!.queryParameter("eventName") ?: "")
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

    @Test
    fun `no address, scope or IP reaches a table, an evidence row, a log line or Security's answer`() {
        val tenant = tenants.create("C-token-privacy", "token-privacy.test")
        val job = jobs.create(tenant.id, 90)
        val http = HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
            rawRecorder = RawResponseRecorder { api, endpoint, params, body, status -> evidence.record(tenant.id, job.id, api, endpoint, params, body, status) },
            adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
            maxAttempts = 2, baseBackoffMs = 1,
        )
        TokenLogStage(repo, FeatureGates(agentProps, tokenLogEnabled = true)).run(tenant, job, http)
        val scan = repo.scan(tenant.id, job.id)!!
        assertThat(scan.read).containsExactlyInAnyOrder("request", "authorize")
        assertThat(scan.notReadable).containsExactly("revoke")
        val apps = repo.apps(tenant.id, job.id)
        assertThat(apps.single { it.requests > 0 }.requesters).describedAs("two people, counted, not kept").isEqualTo(2)
        assertThat(apps.single { it.clientId == "mailer-id" }.appName).isEqualTo("Mailer for ***@partner.example")
        assertThat(apps.single { it.appName == "Service app" }.clientId).describedAs("an address is not a client ID").isNull()
        assertThat(jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, null)).isTrue()

        val answer = mockMvc.get("/api/v1/scans/${job.id}/token-log") { signedIn(tenant.id) }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertThat(objectMapper.readTree(answer)["state"].asText()).isEqualTo("PARTIAL")

        val tables = jdbc.sql(
            "select table_name from information_schema.tables where table_schema = current_schema() and table_type = 'BASE TABLE'",
        ).query(String::class.java).list()
        val stored = tables.filter { table ->
            canaries.any { canary ->
                jdbc.sql("""select exists (select 1 from "$table" r where r::text ilike ?)""").param("%$canary%").query(Boolean::class.java).single()
            }
        }
        val rows = evidence.all(tenant.id, job.id).filter { it.endpoint.startsWith("activities.list token") }
        assertThat(rows.map { it.endpoint }).containsExactlyInAnyOrder("activities.list token request", "activities.list token revoke", "activities.list token authorize")
        assertThat(rows.joinToString { it.responseBody }).contains("radarPerson", "***@partner.example").doesNotContain("@x.test")
        val logs = appender.list.joinToString("\n") { it.formattedMessage + (it.throwableProxy?.message ?: "") }
        assertThat(logs).contains("token log for scan")
        canaries.forEach { canary ->
            assertThat(answer).describedAs("Security's answer").doesNotContain(canary)
            assertThat(logs).describedAs("the log").doesNotContain(canary)
        }
        assertThat(stored).describedAs("tables holding a canary").isEmpty()
    }
}
