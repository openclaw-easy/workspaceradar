package com.licencereclaim.google

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Spec 2026-11-20 §1.1: each admin's `login_success` methods, capped at three pages, nothing else of their sign-ins kept. */
class SignInMethodsTest {
    private lateinit var server: MockWebServer
    private val answers = ConcurrentHashMap<String, ArrayDeque<MockResponse>>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val recorded = CopyOnWriteArrayList<Pair<String, String>>()
    private val start = Instant.parse("2026-10-21T08:00:00.123Z")

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setBody(body)
    private fun answer(user: String, vararg responses: MockResponse) { answers.getOrPut(user) { ArrayDeque() }.addAll(responses) }
    private fun page(vararg items: String, next: String? = null) =
        json(200, """{${next?.let { "\"nextPageToken\":\"$it\"," } ?: ""}"items":[${items.joinToString(",")}]}""")
    private fun signIn(time: String, methods: String) =
        """{"id":{"time":"$time"},"ipAddress":"203.0.113.9","events":[{"name":"login_success","parameters":[$methods,
           {"name":"login_type","value":"google_password"},{"name":"is_suspicious","boolValue":false}]},{"name":"login_verification","parameters":[]}]}"""
    private fun multi(vararg m: String) = """{"name":"login_challenge_method","multiValue":[${m.joinToString(",") { "\"$it\"" }}]}"""
    private fun one(m: String) = """{"name":"login_challenge_method","value":"$m"}"""

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val user = request.requestUrl!!.pathSegments.dropWhile { it != "users" }[1]
                return answers[user]?.removeFirstOrNull() ?: page()
            }
        }
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, body, _ -> recorded += endpoint to body },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1, now = { Instant.parse("2026-11-20T08:00:00Z") },
    )

    @Test
    fun `reads both forms of the method, drops what is not a method name, and keeps the latest phone-code sign-in`() {
        answer("carol@x.test", page(
            signIn("2026-11-01T09:00:00Z", multi("password", "idv_preregistered_phone")),
            signIn("2026-11-15T09:00:00Z", one("idv_any_phone")),
            signIn("2026-11-10T09:00:00Z", multi("Passkey!", "google_prompt", "x".repeat(41))),
        ))

        val listing = client().getSignInMethods(listOf("Carol@X.test"), start)

        assertThat(listing.byEmail).containsOnlyKeys("carol@x.test")
        assertThat(listing.byEmail["carol@x.test"]).isEqualTo(SignInMethods(
            SignInState.READ, setOf("password", "idv_preregistered_phone", "idv_any_phone", "google_prompt"), Instant.parse("2026-11-15T09:00:00Z"),
        ))
        val url = asked.single().requestUrl!!
        assertThat(url.encodedPath).isEqualTo("/admin/reports/v1/activity/users/carol@x.test/applications/login")
        assertThat(url.queryParameter("eventName")).isEqualTo("login_success")
        assertThat(url.queryParameter("startTime")).isEqualTo("2026-10-21T08:00:00Z")
        assertThat(url.queryParameter("maxResults")).isEqualTo("1000")
        assertThat(url.queryParameter("fields")).isEqualTo("nextPageToken,items(id/time,events(name,parameters(name,value,multiValue)))")
    }

    @Test
    fun `the evidence keeps each sign-in's time and method and nothing else`() {
        answer("carol@x.test", page(signIn("2026-11-01T09:00:00Z", multi("password", "idv_preregistered_phone"))))

        client().getSignInMethods(listOf("carol@x.test"), start)

        val body = recorded.single { it.first == "activities.list login login_success" }.second
        assertThat(body).contains("idv_preregistered_phone").contains("2026-11-01T09:00:00Z")
            .doesNotContain("login_type").doesNotContain("google_password").doesNotContain("is_suspicious")
            .doesNotContain("203.0.113").doesNotContain("login_verification")
    }

    @Test
    fun `past three pages the methods seen still count and nothing is claimed absent`() {
        answer("admin@x.test",
            page(signIn("2026-11-01T09:00:00Z", one("passkey")), next = "p2"),
            page(signIn("2026-11-02T09:00:00Z", one("password")), next = "p3"),
            page(signIn("2026-11-03T09:00:00Z", one("idv_preregistered_phone")), next = "p4"),
            page(signIn("2026-11-04T09:00:00Z", one("security_key"))),
        )

        val methods = client().getSignInMethods(listOf("admin@x.test"), start).byEmail["admin@x.test"]!!

        assertThat(methods.state).isEqualTo(SignInState.PARTIAL)
        assertThat(methods.methods).containsExactlyInAnyOrder("passkey", "password", "idv_preregistered_phone")
        assertThat(methods.phoneCodeAt).isEqualTo(Instant.parse("2026-11-03T09:00:00Z"))
        assertThat(asked).hasSize(3)
        assertThat(asked.map { it.requestUrl!!.queryParameter("pageToken") }).containsExactly(null, "p2", "p3")
    }

    @Test
    fun `a 404 is that admin's, a 403 stops the rest without a request, an outage too`() {
        answer("gone@x.test", json(404, """{"error":{"code":404}}"""))
        answer("bob@x.test", page(signIn("2026-11-01T09:00:00Z", one("passkey"))))
        answer("refused@x.test", json(403, """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))

        val listing = client().getSignInMethods(listOf("gone@x.test", "bob@x.test", "refused@x.test", "after@x.test"), start)

        assertThat(listing.byEmail.mapValues { it.value.state }).containsExactlyEntriesOf(mapOf(
            "gone@x.test" to SignInState.UNREAD, "bob@x.test" to SignInState.READ, "refused@x.test" to SignInState.UNREAD, "after@x.test" to SignInState.UNREAD,
        ))
        assertThat(asked.map { it.requestUrl!!.pathSegments[5] }).containsExactly("gone@x.test", "bob@x.test", "refused@x.test")

        asked.clear()
        answer("first@x.test", json(503, "{}"), json(503, "{}"))
        val outage = client().getSignInMethods(listOf("first@x.test", "second@x.test"), start)
        assertThat(outage.byEmail.values.map { it.state }).containsOnly(SignInState.UNREAD)
        assertThat(asked).hasSize(2)
    }

    @Test
    fun `a body that is not a JSON object, or a repeated page token, leaves that admin unread and the next is read`() {
        answer("odd@x.test", json(200, "[]"))
        answer("loop@x.test", page(signIn("2026-11-01T09:00:00Z", one("passkey")), next = "same"), page(next = "same"))
        answer("fine@x.test", page())

        val listing = client().getSignInMethods(listOf("odd@x.test", "loop@x.test", "fine@x.test"), start)

        assertThat(listing.byEmail["odd@x.test"]!!.state).isEqualTo(SignInState.UNREAD)
        assertThat(listing.byEmail["loop@x.test"]).isEqualTo(SignInMethods.UNREAD)
        assertThat(listing.byEmail["fine@x.test"]).isEqualTo(SignInMethods(SignInState.READ, emptySet(), null))
    }
}
