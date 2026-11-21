package com.licencereclaim.google

import com.licencereclaim.google.TokenFixtures.CANARY_EMAIL
import com.licencereclaim.google.TokenFixtures.CANARY_REQUESTER
import com.licencereclaim.google.TokenFixtures.CANARY_SCOPE
import com.licencereclaim.google.TokenFixtures.Ev
import com.licencereclaim.google.TokenFixtures.page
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Token log spec §2: one listing per name, in order, capped and budgeted, every failure path, every recorded body rebuilt first. */
class HttpGoogleWorkspaceClientTokenTest {
    private lateinit var server: MockWebServer
    private val answers = ConcurrentHashMap<String, ArrayDeque<MockResponse>>()
    private val always = ConcurrentHashMap<String, () -> MockResponse>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val recorded = CopyOnWriteArrayList<Triple<String, String, Int>>()
    private val start = Instant.parse("2026-10-22T08:00:00Z")
    private val clock = AtomicReference(Instant.parse("2026-11-21T08:00:00Z"))
    private var onRequest: () -> Unit = {}

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun error(status: Int, reason: String) =
        json(status, """{"error":{"code":$status,"message":"secret message $CANARY_EMAIL","errors":[{"reason":"$reason","message":"m"}]}}""")
    private fun answer(name: String, vararg responses: MockResponse) { answers.getOrPut(name) { ArrayDeque() }.addAll(responses) }
    private fun names() = asked.mapNotNull { it.requestUrl!!.queryParameter("eventName") }

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                onRequest()
                val key = request.requestUrl!!.queryParameter("eventName") ?: ""
                answers[key]?.removeFirstOrNull()?.let { return it }
                always[key]?.let { return it() }
                return json(200, page())
            }
        }
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private fun client(maxAttempts: Int = 2) = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, body, status -> recorded += Triple(endpoint, body, status) },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = maxAttempts, baseBackoffMs = 1L, now = { clock.get() },
    )

    private fun read(budget: Duration = TokenLogRead.BUDGET, maxAttempts: Int = 2) = client(maxAttempts).getTokenLogEvents(start, budget)

    @Test
    fun `asks the three names in order, one request each, with the mask, the start and no end time`() {
        val listing = read()
        assertThat(names()).containsExactly("request", "revoke", "authorize")
        assertThat(asked).allSatisfy { r ->
            val url = r.requestUrl!!
            assertThat(url.encodedPath).isEqualTo("/admin/reports/v1/activity/users/all/applications/token")
            assertThat(url.queryParameter("startTime")).isEqualTo("2026-10-22T08:00:00Z")
            assertThat(url.queryParameter("maxResults")).isEqualTo("1000")
            assertThat(url.queryParameter("fields")).isEqualTo(TokenLogRead.FIELDS)
            assertThat(url.queryParameter("endTime")).isNull()
            assertThat(r.method).isEqualTo("GET")
        }
        assertThat(TokenLogRead.FIELDS).doesNotContain("multiValue").doesNotContain("ipAddress").doesNotContain("profileId")
        assertThat(listing.readByName.values).containsOnly(TokenNameRead.READ)
        assertThat(listing.refused).isNull()
        assertThat(recorded.map { it.first }).containsExactly("activities.list token request", "activities.list token revoke", "activities.list token authorize")
    }

    @Test
    fun `pages are followed, events from every name come back with per-call ordinals, and nothing recorded holds an address or scope`() {
        answer("request", json(200, page(Ev("request", qualifier = "a", requester = CANARY_REQUESTER), next = "p2")), json(200, page(Ev("request", qualifier = "b", requester = CANARY_REQUESTER))))
        answer("authorize", json(200, page(Ev("authorize", qualifier = "c"), Ev("authorize", qualifier = "c"))))
        val listing = read()
        assertThat(listing.pagesByName).containsEntry("request", 2).containsEntry("authorize", 1)
        assertThat(listing.events.map { it.name to it.person }).describedAs("a repeated key counts once").containsExactly(
            "request" to "p1", "request" to "p1", "authorize" to "p2",
        )
        assertThat(asked.last { it.requestUrl!!.queryParameter("eventName") == "request" }.requestUrl!!.queryParameter("pageToken")).isEqualTo("p2")
        assertThat(recorded).allSatisfy { (_, body, _) ->
            assertThat(body).doesNotContain(CANARY_EMAIL).doesNotContain(CANARY_REQUESTER).doesNotContain(CANARY_SCOPE)
        }
        assertThat(listing.toString()).doesNotContain(CANARY_EMAIL)
    }

    @Test
    fun `ruling 806 - a 403 on the first page of the first name is REFUSED with its reason code, and nothing else is asked`() {
        answer("request", error(403, "forbidden"))
        val listing = read()
        assertThat(names()).containsExactly("request")
        assertThat(listing.refused).isEqualTo("HTTP_403:forbidden")
        assertThat(listing.readByName.values).containsOnly(TokenNameRead.UNREAD)
        assertThat(listing.events).isEmpty()
        assertThat(recorded.single().second).describedAs("Google's message is never kept").doesNotContain("secret message").doesNotContain(CANARY_EMAIL)
    }

    @Test
    fun `ruling 829 (review M2) - a 400 or 404 on the first name is that name NOT_READABLE, and the other names are still read`() {
        for (status in listOf(400, 404)) {
            asked.clear()
            answer("request", error(status, "invalid"))
            answer("authorize", json(200, page(Ev("authorize"))))
            val listing = read()
            assertThat(names()).describedAs("HTTP $status").containsExactly("request", "revoke", "authorize")
            assertThat(listing.refused).isNull()
            assertThat(listing.readByName).containsEntry("request", TokenNameRead.NOT_READABLE).containsEntry("revoke", TokenNameRead.READ)
                .containsEntry("authorize", TokenNameRead.READ)
            assertThat(listing.reasonByName["request"]).isEqualTo("HTTP_$status")
            assertThat(listing.events.map { it.name }).containsExactly("authorize")
        }
    }

    @Test
    fun `a scope error stops every remaining name without a request`() {
        answer("request", error(403, "insufficientPermissions"))
        val listing = read()
        assertThat(names()).containsExactly("request")
        assertThat(listing.refused).isNull()
        assertThat(listing.reasonByName.values).containsOnly(TokenLogRead.PERMISSION_DENIED)
        assertThat(listing.readByName.values).containsOnly(TokenNameRead.UNREAD)
    }

    @Test
    fun `a later 400 is that name NOT_READABLE and the rest are still read, a later 403 stops the rest`() {
        answer("revoke", error(400, "invalid"))
        val l1 = read()
        assertThat(l1.readByName).containsEntry("request", TokenNameRead.READ).containsEntry("revoke", TokenNameRead.NOT_READABLE).containsEntry("authorize", TokenNameRead.READ)
        assertThat(l1.reasonByName["revoke"]).isEqualTo("HTTP_400")
        asked.clear()
        answer("revoke", error(403, "forbidden"))
        val l2 = read()
        assertThat(names()).containsExactly("request", "revoke")
        assertThat(l2.readByName).containsEntry("revoke", TokenNameRead.UNREAD).containsEntry("authorize", TokenNameRead.UNREAD)
        assertThat(l2.reasonByName["authorize"]).isEqualTo(TokenLogRead.PERMISSION_DENIED)
    }

    @Test
    fun `a spent retry budget stops the rest as TRANSIENT_ERROR, a 500 on a later page leaves the name PARTIAL with its events`() {
        always["request"] = { json(503, "{}") }
        val l1 = read(maxAttempts = 2)
        assertThat(l1.readByName.values).containsOnly(TokenNameRead.UNREAD)
        assertThat(l1.reasonByName.values).containsOnly(TokenLogRead.TRANSIENT_ERROR)
        always.clear()
        asked.clear()
        answer("authorize", json(200, page(Ev("authorize"), next = "n")), error(404, "notFound"))
        val l2 = read()
        assertThat(l2.readByName["authorize"]).isEqualTo(TokenNameRead.PARTIAL)
        assertThat(l2.reasonByName["authorize"]).isEqualTo("HTTP_404")
        assertThat(l2.events.map { it.name }).containsExactly("authorize")
    }

    @Test
    fun `ruling 805 - the name cap makes a name PARTIAL, the scan cap leaves later names unread, the budget stops new requests`() {
        var n = 0
        always["authorize"] = { n++; json(200, page(Ev("authorize", qualifier = "q$n"), next = "t$n")) }
        val l1 = read()
        assertThat(l1.readByName["authorize"]).isEqualTo(TokenNameRead.PARTIAL)
        assertThat(l1.reasonByName["authorize"]).isEqualTo(TokenLogRead.NAME_PAGE_CAP)
        assertThat(l1.pagesByName["authorize"]).isEqualTo(TokenLogRead.MAX_PAGES_PER_NAME)
        assertThat(l1.events).hasSize(TokenLogRead.MAX_PAGES_PER_NAME)

        asked.clear()
        always.clear()
        var m = 0
        always["request"] = { m++; json(200, page(Ev("request", qualifier = "r$m"), next = "u$m")) }
        always["revoke"] = { m++; json(200, page(Ev("revoke", qualifier = "r$m"), next = "u$m")) }
        always["authorize"] = { m++; json(200, page(Ev("authorize", qualifier = "r$m"), next = "u$m")) }
        val l2 = read()
        assertThat(l2.pagesByName["request"]!! + l2.pagesByName["revoke"]!!).isEqualTo(10)
        assertThat(l2.readByName["authorize"]).isEqualTo(TokenNameRead.PARTIAL)
        assertThat(l2.pagesByName["authorize"]).isEqualTo(2)
        assertThat(l2.reasonByName["authorize"]).isEqualTo(TokenLogRead.PAGE_CAP)

        asked.clear()
        always.clear()
        onRequest = { clock.set(clock.get().plusSeconds(40)) }
        val l3 = read(budget = Duration.ofSeconds(60))
        assertThat(names()).containsExactly("request", "revoke")
        assertThat(l3.readByName["authorize"]).isEqualTo(TokenNameRead.UNREAD)
        assertThat(l3.reasonByName["authorize"]).isEqualTo(TokenLogRead.TIME_BUDGET)
    }

    @Test
    fun `an unreadable body or time, a repeated page token and a non-object answer each cut the name, never failing the read`() {
        answer("request", json(200, "[]"))
        answer("revoke", json(200, page(Ev("revoke", time = "garbage"))))
        answer("authorize", json(200, page(Ev("authorize"), next = "same")), json(200, page(Ev("authorize", qualifier = "x"), next = "same")))
        val l = read()
        assertThat(l.readByName).containsEntry("request", TokenNameRead.UNREAD).containsEntry("revoke", TokenNameRead.UNREAD)
            .containsEntry("authorize", TokenNameRead.PARTIAL)
        assertThat(l.reasonByName.values).containsOnly(TokenLogRead.UNREADABLE_RESPONSE)
        assertThat(l.events).hasSize(2)
    }

    @Test
    fun `the interface default answers UNREAD NOT_SUPPORTED`() {
        val l = FixtureDomain.client.getTokenLogEvents(start, Duration.ofSeconds(1))
        assertThat(l.readByName.values).containsOnly(TokenNameRead.UNREAD)
        assertThat(l.reasonByName.values).containsOnly(TokenLogRead.NOT_SUPPORTED)
    }
}
