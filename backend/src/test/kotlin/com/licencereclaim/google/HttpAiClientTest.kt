package com.licencereclaim.google

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.Instant

/**
 * The two AI reads on the real HTTP client. What they must never do is turn "could not read"
 * into "nothing there": a refused permission, an unexpected status, or a failure on a LATER page
 * all report `fetched = false`, never an empty-but-fetched result.
 */
class HttpAiClientTest {

    private lateinit var server: MockWebServer

    @BeforeEach
    fun start() {
        server = MockWebServer()
        // An unexpected extra request gets an immediate 404 instead of blocking forever on an
        // empty queue: a wrong code path should fail a test, not hang the build.
        (server.dispatcher as QueueDispatcher).setFailFast(true)
        server.start()
    }

    @AfterEach
    fun stop() {
        server.shutdown()
    }

    private fun client(now: Instant = Instant.parse("2026-09-27T12:00:00Z")) = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(),
        accessToken = { "test-token" },
        customerId = "C123",
        rawRecorder = RawResponseRecorder { _, _, _, _, _ -> },
        adminBaseUrl = server.url("").toString().trimEnd('/'),
        licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 3,
        baseBackoffMs = 5L,
        now = { now },
    )

    private fun json(body: String, status: Int = 200) =
        MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    private fun assignment(user: String, sku: String, name: String, product: String) =
        """{"userId":"$user","productId":"$product","skuId":"$sku","skuName":"$name"}"""

    private val start = Instant.parse("2026-06-25T00:00:00Z")
    private val end = Instant.parse("2026-09-23T00:00:00Z")

    // ---- AI add-on listing ----

    @Test
    fun `reads both AI products, following pagination, and keeps Google's sku names`() {
        server.enqueue(json("""{"items":[${assignment("a@ex.test", "1010470009", "AI Expanded Access", "101047")}],"nextPageToken":"p2"}"""))
        server.enqueue(json("""{"items":[${assignment("b@ex.test", "1010470007", "Gemini Meet", "101047")}]}"""))
        server.enqueue(json("""{"items":[${assignment("c@ex.test", "1010680001", "Gemini Enterprise Business Edition", "101068")}]}"""))

        val listing = client().listAiAddOnAssignments()

        assertThat(listing.fetched).isTrue()
        assertThat(listing.assignments.map { it.userId }).containsExactly("a@ex.test", "b@ex.test", "c@ex.test")
        assertThat(listing.assignments.map { it.skuName }).contains("AI Expanded Access")
        val paths = (1..3).map { server.takeRequest().path!! }
        assertThat(paths[0]).contains("/product/101047/")
        assertThat(paths[1]).contains("/product/101047/").contains("pageToken=p2")
        assertThat(paths[2]).contains("/product/101068/")
    }

    @Test
    fun `a refused listing is reported as not read -- never as no AI seats`() {
        server.enqueue(json("""{"error":{"code":403}}""", 403))

        val listing = client().listAiAddOnAssignments()

        assertThat(listing.fetched).isFalse()
        assertThat(listing.unavailableReason).isEqualTo("PERMISSION_DENIED")
        assertThat(listing.assignments).isEmpty()
    }

    @Test
    fun `an unexpected status on the second product also makes the whole listing unread`() {
        server.enqueue(json("""{"items":[${assignment("a@ex.test", "1010470009", "AI Expanded Access", "101047")}]}"""))
        server.enqueue(json("""{"error":{"code":400}}""", 400))

        val listing = client().listAiAddOnAssignments()

        // Returning the first product's seats as "fetched" would silently drop every seat on
        // the second product -- a partial list presented as a complete one.
        assertThat(listing.fetched).isFalse()
        assertThat(listing.unavailableReason).isEqualTo("HTTP_400")
        assertThat(listing.assignments).isEmpty()
    }

    @Test
    fun `a transient 503 is retried like every other Google call`() {
        server.enqueue(json("""{}""", 503))
        server.enqueue(json("""{"items":[]}"""))
        server.enqueue(json("""{"items":[]}"""))

        val listing = client().listAiAddOnAssignments()

        assertThat(listing.fetched).isTrue()
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun `retries that never succeed end as unread, not as an exception that fails the scan`() {
        repeat(3) { server.enqueue(json("""{}""", 503)) }

        val listing = client().listAiAddOnAssignments()

        assertThat(listing.fetched).isFalse()
        assertThat(listing.unavailableReason).isEqualTo("TRANSIENT_ERROR")
    }

    // ---- Gemini activity ----

    private fun activity(email: String?, time: String, events: Int = 1): String {
        val actor = if (email == null) "{}" else """{"email":"$email","profileId":"1"}"""
        val evs = (1..events).joinToString(",") { """{"type":"ai_usage_event","name":"feature_utilization"}""" }
        return """{"id":{"time":"$time","applicationName":"gemini_in_workspace_apps"},"actor":$actor,"events":[$evs]}"""
    }

    /**
     * B9: the log used to be read for the whole domain (users/all) -- since Jan 2025 every
     * Business user has Gemini, so that was every event anyone made, for up to 180 days. Only
     * the add-on holders are judged, so only they are asked about.
     */
    @Test
    fun `asks only about the add-on holders, following each one's pages, keeping the latest time`() {
        server.enqueue(json("""{"items":[${activity("A@Ex.Test", "2026-09-01T10:00:00Z")}],"nextPageToken":"n"}"""))
        server.enqueue(json("""{"items":[${activity("a@ex.test", "2026-09-10T09:00:00Z")}]}"""))
        server.enqueue(json("""{"items":[${activity("b@ex.test", "2026-08-01T10:00:00Z", events = 2)}]}"""))

        val result = client().getGeminiActivity(start, end, listOf("A@Ex.Test", "b@ex.test"))

        assertThat(result.fetched).isTrue()
        assertThat(result.byUserEmail["a@ex.test"]).isEqualTo(GeminiUserActivity(2, Instant.parse("2026-09-10T09:00:00Z")))
        assertThat(result.byUserEmail["b@ex.test"]!!.eventCount).isEqualTo(2)
        val paths = (1..3).map { server.takeRequest().path!! }
        assertThat(paths[0]).contains("/activity/users/a%40ex.test/applications/gemini_in_workspace_apps")
            .contains("startTime=2026-06-25T00:00:00Z").contains("endTime=2026-09-23T00:00:00Z")
        assertThat(paths[1]).contains("/users/a%40ex.test/").contains("pageToken=n")
        assertThat(paths[2]).contains("/users/b%40ex.test/")
        assertThat(paths).noneMatch { it.contains("/users/all/") }
    }

    @Test
    fun `a holder with no events has none, and is still counted as read`() {
        server.enqueue(json("""{"kind":"admin#reports#activities"}"""))

        val result = client().getGeminiActivity(start, end, listOf("quiet@ex.test"))

        assertThat(result.fetched).isTrue()
        assertThat(result.byUserEmail).isEmpty()
    }

    @Test
    fun `no holders means no request at all`() {
        val result = client().getGeminiActivity(start, end, emptyList())
        assertThat(result.fetched).isTrue()
        assertThat(server.requestCount).isZero()
    }

    @Test
    fun `a tenant without the activity permission gets unread activity, not zero activity`() {
        // Every tenant connected before this feature lacks the new scope. For them, "no Gemini
        // activity" for every seat would be a confident, universal false claim.
        server.enqueue(json("""{"error":{"code":403,"message":"Insufficient Permission"}}""", 403))

        val result = client().getGeminiActivity(start, end, listOf("a@ex.test"))

        assertThat(result.fetched).isFalse()
        assertThat(result.unavailableReason).isEqualTo("PERMISSION_DENIED")
        assertThat(result.windowStart).isEqualTo(start)
    }

    /**
     * 2026-10-10 audit: one holder Google cannot find (a 404/400 -- renamed or deleted since the
     * licence listing) used to make the whole result unread, so every other holder went
     * unjudged too. Now that one holder is unread and the rest are still read. The rule that
     * matters is unchanged: the holder whose log could not be read never reads as "no activity".
     */
    @Test
    fun `a holder Google cannot find is unread on their own, the others are still read`() {
        server.enqueue(json("""{"error":{"code":404}}""", 404))
        server.enqueue(json("""{"items":[${activity("b@ex.test", "2026-09-01T10:00:00Z")}],"nextPageToken":"p2"}"""))
        server.enqueue(json("""{"error":{"code":400}}""", 400))
        server.enqueue(json("""{"items":[${activity("c@ex.test", "2026-09-02T10:00:00Z")}]}"""))

        val result = client().getGeminiActivity(start, end, listOf("a@ex.test", "b@ex.test", "c@ex.test"))

        assertThat(result.fetched).isTrue()
        assertThat(result.unavailableUsers).describedAs("b's later page failed: a partial log is not used")
            .containsExactlyInAnyOrder("a@ex.test", "b@ex.test")
        assertThat(result.byUserEmail.keys).containsExactly("c@ex.test")
    }

    /** A refused permission is the domain's, not one user's: still the whole result unread. */
    @Test
    fun `a permission refusal for a later holder still makes the whole activity result unread`() {
        server.enqueue(json("""{"items":[${activity("a@ex.test", "2026-09-01T10:00:00Z")}]}"""))
        server.enqueue(json("""{"error":{"code":403}}""", 403))

        val result = client().getGeminiActivity(start, end, listOf("a@ex.test", "b@ex.test"))

        assertThat(result.fetched).describedAs("b would read as 'no activity'").isFalse()
        assertThat(result.byUserEmail).isEmpty()
    }

    /**
     * B24: the window ends at the end of today, which is always still ahead. Google documents
     * only that startTime must precede endTime and now; left out, endTime defaults to the time
     * of the request -- the same window, with nothing Google could reject.
     */
    @Test
    fun `a window that ends in the future is sent without an endTime`() {
        server.enqueue(json("""{"items":[]}"""))
        client(now = end.minusSeconds(3600)).getGeminiActivity(start, end, listOf("a@ex.test"))
        assertThat(server.takeRequest().path).contains("startTime=").doesNotContain("endTime=")
    }

    @Test
    fun `a window that has already ended keeps its endTime`() {
        server.enqueue(json("""{"items":[]}"""))
        client(now = end.plusSeconds(1)).getGeminiActivity(start, end, listOf("a@ex.test"))
        assertThat(server.takeRequest().path).contains("endTime=2026-09-23T00:00:00Z")
    }
}
