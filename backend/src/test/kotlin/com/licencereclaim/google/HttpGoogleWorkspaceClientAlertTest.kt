package com.licencereclaim.google

import com.licencereclaim.google.AlertCenterFixtures.A
import com.licencereclaim.google.AlertCenterFixtures.CANARY_ASSIGNEE
import com.licencereclaim.google.AlertCenterFixtures.CANARY_DATA
import com.licencereclaim.google.AlertCenterFixtures.CANARY_EMAIL
import com.licencereclaim.google.AlertCenterFixtures.page
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Alert center spec §2: one listing, newest first, capped and budgeted, every failure path, every recorded body rebuilt first. */
class HttpGoogleWorkspaceClientAlertTest {
    private lateinit var server: MockWebServer
    private val answers = ArrayDeque<MockResponse>()
    private var always: (() -> MockResponse)? = null
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val recorded = CopyOnWriteArrayList<Triple<String, String, Int>>()
    private val apis = CopyOnWriteArrayList<String>()
    private val start = Instant.parse("2026-10-22T08:00:00Z")
    private val clock = AtomicReference(Instant.parse("2026-11-21T08:00:00Z"))
    private var onRequest: () -> Unit = {}

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun error(status: Int, reason: String?) =
        json(status, """{"error":{"code":$status,"message":"secret message $CANARY_EMAIL","status":"PERMISSION_DENIED"""" +
            (reason?.let { ""","errors":[{"reason":"$it","message":"m"}]""" } ?: "") + "}}")

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                onRequest()
                synchronized(answers) { answers.removeFirstOrNull() }?.let { return it }
                always?.let { return it() }
                return json(200, page())
            }
        }
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private fun answer(vararg r: MockResponse) = synchronized(answers) { answers.addAll(r) }

    private fun client(maxAttempts: Int = 2) = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { api, endpoint, _, body, status -> apis += api; recorded += Triple(endpoint, body, status) },
        adminBaseUrl = "http://127.0.0.1:1", licensingBaseUrl = "http://127.0.0.1:1",
        maxAttempts = maxAttempts, baseBackoffMs = 1L, now = { clock.get() },
        alertCenterBaseUrl = server.url("").toString().trimEnd('/'),
    )

    private fun read(budget: Duration = AlertCenterRead.BUDGET, maxAttempts: Int = 2) = client(maxAttempts).getAlerts(start, budget)

    @Test
    fun `asks alerts list once with the filter, order, mask and page size, and no customer id`() {
        answer(json(200, page(A("a1", "2026-11-20T10:00:00Z"), A("a2", "2026-11-01T10:00:00Z"))))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.READ)
        assertThat(listing.alerts.map { it.alertId }).containsExactly("a1", "a2")
        val r = asked.single()
        val url = r.requestUrl!!
        assertThat(r.method).isEqualTo("GET")
        assertThat(url.encodedPath).isEqualTo("/v1beta1/alerts")
        assertThat(url.queryParameter("filter")).isEqualTo("createTime >= \"2026-10-22T08:00:00Z\"")
        assertThat(url.queryParameter("orderBy")).isEqualTo("createTime desc")
        assertThat(url.queryParameter("pageSize")).isEqualTo("100")
        assertThat(url.queryParameter("fields")).isEqualTo(AlertCenterRead.FIELDS)
        assertThat(url.queryParameter("customerId")).isNull()
        assertThat(url.queryParameterNames).containsExactlyInAnyOrder("filter", "orderBy", "pageSize", "fields")
        assertThat(apis).containsOnly("alertcenter")
        assertThat(recorded.single().first).isEqualTo("alerts.list")
    }

    @Test
    fun `follows the page token, and every recorded body is rebuilt`() {
        answer(json(200, page(A("a1", "2026-11-20T10:00:00Z"), next = "p2")), json(200, page(A("a2", "2026-11-19T10:00:00Z"), A("a3", "2026-11-18T10:00:00Z", deleted = true))))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.READ)
        assertThat(listing.pages).isEqualTo(2)
        assertThat(listing.deletedSkipped).isOne()
        assertThat(listing.alerts.map { it.alertId }).containsExactly("a1", "a2")
        assertThat(asked[1].requestUrl!!.queryParameter("pageToken")).isEqualTo("p2")
        assertThat(recorded.map { it.second }).allSatisfy { assertThat(it).doesNotContain(CANARY_EMAIL, CANARY_ASSIGNEE, CANARY_DATA, "p2") }
    }

    @Test
    fun `past five pages the read is partial and keeps what it read`() {
        var n = 0
        always = { n++; json(200, page(A("a$n", "2026-11-20T10:00:00Z"), next = "t$n")) }
        val listing = read()
        assertThat(asked).hasSize(AlertCenterRead.MAX_PAGES)
        assertThat(listing.read).isEqualTo(AlertRead.PARTIAL)
        assertThat(listing.reason).isEqualTo(AlertCenterRead.PAGE_CAP)
        assertThat(listing.alerts).hasSize(AlertCenterRead.MAX_PAGES)
    }

    @Test
    fun `a repeated page token stops the read as unreadable, keeping the pages before`() {
        answer(json(200, page(A("a1", "2026-11-20T10:00:00Z"), next = "same")), json(200, page(A("a2", "2026-11-19T10:00:00Z"), next = "same")))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.PARTIAL)
        assertThat(listing.reason).isEqualTo(AlertCenterRead.UNREADABLE_RESPONSE)
        assertThat(asked).hasSize(2)
    }

    @Test
    fun `a spent budget starts no request`() {
        val listing = read(budget = Duration.ZERO)
        assertThat(asked).isEmpty()
        assertThat(listing.read).isEqualTo(AlertRead.UNREAD)
        assertThat(listing.reason).isEqualTo(AlertCenterRead.TIME_BUDGET)
    }

    @Test
    fun `the budget running out between pages makes the read partial`() {
        answer(json(200, page(A("a1", "2026-11-20T10:00:00Z"), next = "p2")))
        onRequest = { clock.set(clock.get().plusSeconds(31)) }
        val listing = read()
        assertThat(asked).hasSize(1)
        assertThat(listing.read).isEqualTo(AlertRead.PARTIAL)
        assertThat(listing.reason).isEqualTo(AlertCenterRead.TIME_BUDGET)
    }

    @Test
    fun `Google saying the token may not read alerts is permission denied with its code, never the stage's not granted (ruling 924)`() {
        answer(error(403, "insufficientPermissions"))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.UNREAD)
        assertThat(listing.reason).isEqualTo(AlertCenterRead.PERMISSION_DENIED)
        assertThat(listing.refused).isEqualTo("HTTP_403:insufficientPermissions")
    }

    @Test
    fun `a 401 is permission denied, with its status`() {
        answer(json(401, """{"error":{"code":401,"status":"UNAUTHENTICATED"}}"""))
        val listing = read()
        assertThat(listing.reason to listing.refused).isEqualTo(AlertCenterRead.PERMISSION_DENIED to "HTTP_401")
        assertThat(listing.reason).isNotEqualTo(AlertCenterRead.NOT_GRANTED)
    }

    @Test
    fun `the API switched off in the Cloud project is said as such`() {
        answer(error(403, "SERVICE_DISABLED"))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.UNREAD)
        assertThat(listing.reason).isEqualTo(AlertCenterRead.API_DISABLED)
    }

    @Test
    fun `any other 403 on the first page refuses the read, keeping Google's status and reason only`() {
        answer(error(403, "forbidden"))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.REFUSED)
        assertThat(listing.refused).isEqualTo("HTTP_403:forbidden")
        assertThat(listing.toString()).doesNotContain(CANARY_EMAIL, "secret")
        assertThat(recorded.single().second).doesNotContain(CANARY_EMAIL, "secret")
        assertThat(recorded.single().third).isEqualTo(403)
    }

    @Test
    fun `a 403 without a reason refuses with the status alone`() {
        answer(error(403, null))
        assertThat(read().refused).isEqualTo("HTTP_403")
    }

    @Test
    fun `a 403 after the first page is permission denied, keeping what was read`() {
        answer(json(200, page(A("a1", "2026-11-20T10:00:00Z"), next = "p2")), error(403, "forbidden"))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.PARTIAL)
        assertThat(listing.reason).isEqualTo(AlertCenterRead.PERMISSION_DENIED)
        assertThat(listing.alerts).hasSize(1)
    }

    @Test
    fun `a 400 or 404 on the first page is not readable`() {
        answer(error(400, "invalid"))
        assertThat(read().read).isEqualTo(AlertRead.NOT_READABLE)
        answer(error(404, "notFound"))
        val second = read()
        assertThat(second.read).isEqualTo(AlertRead.NOT_READABLE)
        assertThat(second.reason).isEqualTo("HTTP_404")
    }

    @Test
    fun `a 400 after the first page cuts the read there`() {
        answer(json(200, page(A("a1", "2026-11-20T10:00:00Z"), next = "p2")), error(400, "invalid"))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.PARTIAL)
        assertThat(listing.reason).isEqualTo("HTTP_400")
    }

    @Test
    fun `Google failing past the retries is a transient error, never no alerts`() {
        always = { json(503, """{"error":{"code":503}}""") }
        val listing = read(maxAttempts = 2)
        assertThat(asked).hasSize(2)
        assertThat(listing.read).isEqualTo(AlertRead.UNREAD)
        assertThat(listing.reason).isEqualTo(AlertCenterRead.TRANSIENT_ERROR)
    }

    @Test
    fun `an answer that is not JSON, or an unreadable alert, is unreadable`() {
        answer(json(200, "<html>oops</html>"))
        assertThat(read().reason).isEqualTo(AlertCenterRead.UNREADABLE_RESPONSE)
        assertThat(recorded.last().second).isEqualTo(AlertCenterEvidence.UNREADABLE_BODY)
        answer(json(200, """{"alerts":[{"alertId":"a1"}]}"""))
        val second = read()
        assertThat(second.read).isEqualTo(AlertRead.UNREAD)
        assertThat(second.reason).isEqualTo(AlertCenterRead.UNREADABLE_RESPONSE)
    }

    @Test
    fun `an empty answer is read, with no alerts`() {
        answer(json(200, "{}"))
        val listing = read()
        assertThat(listing.read).isEqualTo(AlertRead.READ)
        assertThat(listing.alerts).isEmpty()
    }

    @Test
    fun `the same alert on two pages counts once`() {
        answer(json(200, page(A("a1", "2026-11-20T10:00:00Z"), next = "p2")), json(200, page(A("a1", "2026-11-20T10:00:00Z"))))
        assertThat(read().alerts).hasSize(1)
    }
}
