package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.Instant

/**
 * The mail-forwarding audit read (feature 14): the login log's `email_forwarding_out_of_domain`
 * events, reduced to who turned forwarding on, to which outside domain, and when. The outside
 * address is not ours to keep: only its domain reaches the result, and its local part is blanked
 * in the recorded raw response too.
 */
class HttpForwardingClientTest {

    private lateinit var server: MockWebServer
    private val start = Instant.parse("2026-04-08T00:00:00Z")
    private val end = Instant.parse("2026-10-05T00:00:00Z")

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private val recorded = mutableListOf<String>()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(),
        accessToken = { "t" },
        customerId = "C1",
        rawRecorder = RawResponseRecorder { _, _, _, body, _ -> recorded += body },
        adminBaseUrl = server.url("").toString().trimEnd('/'),
        licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2,
        baseBackoffMs = 1,
        now = { Instant.parse("2026-10-06T00:00:00Z") },
    )

    private fun page(items: String, next: String? = null) =
        MockResponse().setResponseCode(200).setBody(
            """{"kind":"admin#reports#activities",${next?.let { "\"nextPageToken\":\"$it\"," } ?: ""}"items":[$items]}""",
        )

    private fun item(actor: String, time: String, address: String) = """
        {"id":{"time":"$time"},"actor":{"email":"$actor"},
         "events":[{"name":"email_forwarding_out_of_domain",
                    "parameters":[{"name":"email_forwarding_destination_address","value":"$address"}]}]}"""

    @Test
    fun `reads who turned forwarding on, to which outside domain, and when -- only the domain is kept`() {
        server.enqueue(page(item("Anna@Example.com", "2026-09-01T10:00:00Z", "anna.private@Gmail.com")))

        val result = client().getMailForwardingEvents(start, end)

        assertThat(result.fetched).isTrue()
        assertThat(result.events).containsExactly(ForwardingEvent("anna@example.com", "gmail.com", Instant.parse("2026-09-01T10:00:00Z")))
        val request = server.takeRequest().path!!
        assertThat(request).contains("/admin/reports/v1/activity/users/all/applications/login")
        assertThat(request).contains("eventName=email_forwarding_out_of_domain")
        assertThat(request).contains("fields=")
    }

    @Test
    fun `the recorded raw response keeps the domain and blanks the outside address's local part`() {
        server.enqueue(page(item("anna@example.com", "2026-09-01T10:00:00Z", "anna.private@gmail.com")))

        client().getMailForwardingEvents(start, end)

        assertThat(recorded.single()).doesNotContain("anna.private").contains("***@gmail.com")
        // Everything else stays as Google said it: the actor is the customer's own user.
        val value = ObjectMapper().readTree(recorded.single())["items"][0]["actor"]["email"].asText()
        assertThat(value).isEqualTo("anna@example.com")
    }

    @Test
    fun `follows every page`() {
        server.enqueue(page(item("a@example.com", "2026-09-01T10:00:00Z", "x@one.test"), next = "P2"))
        server.enqueue(page(item("b@example.com", "2026-09-02T10:00:00Z", "y@two.test")))

        val result = client().getMailForwardingEvents(start, end)

        assertThat(result.events.map { it.destinationDomain }).containsExactly("one.test", "two.test")
        server.takeRequest()
        assertThat(server.takeRequest().path).contains("pageToken=P2")
    }

    @Test
    fun `an event without a usable destination is skipped, not guessed`() {
        server.enqueue(page(item("a@example.com", "2026-09-01T10:00:00Z", "no-at-sign")))

        assertThat(client().getMailForwardingEvents(start, end).events).isEmpty()
    }

    @Test
    fun `no events is a real empty answer`() {
        server.enqueue(page(""))

        val result = client().getMailForwardingEvents(start, end)
        assertThat(result.fetched).isTrue()
        assertThat(result.events).isEmpty()
    }

    @Test
    fun `a refused read is could-not-check, never an empty list`() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))

        val result = client().getMailForwardingEvents(start, end)
        assertThat(result.fetched).isFalse()
        assertThat(result.unavailableReason).isNotBlank()
    }
}
