package com.licencereclaim.google.write

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.ActionRules
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.Transport
import com.licencereclaim.config.RestClientConfig
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.web.client.RestClient
import java.net.InetAddress

/**
 * The writer over the client production gives it, against a real socket: a write that may have landed is never re-sent by the
 * HTTP layer. The shared client (OkHttp) did exactly that, after a dropped connection and after a 408, so a landed DELETE
 * was sent again, Google answered 404, and the record said FAILED with no undo for a licence that was gone.
 */
class WriterTransportTest {
    private lateinit var server: MockWebServer
    @BeforeEach fun start() { server = MockWebServer() }
    @AfterEach fun stop() { server.shutdown() }

    private val client = GoogleWriteConfig.writerRestClient(RestClient.builder())
    private fun writer(base: String) = HttpGoogleWorkspaceWriter(client, { "tok" }, base, base, maxAttempts = 3, baseBackoffMs = 1, sleep = {})
    private fun base() = server.url("").toString().trimEnd('/')
    private fun methods() = List(server.requestCount) { server.takeRequest().method }

    @Test
    fun `the writer's client is the JDK one with the read client's timeouts`() {
        val factory = ReflectionTestUtils.getField(client, "clientRequestFactory")
        assertThat(factory).isInstanceOf(JdkClientHttpRequestFactory::class.java)
        assertThat(ReflectionTestUtils.getField(factory!!, "readTimeout")).isEqualTo(RestClientConfig.READ_TIMEOUT)
        val http = ReflectionTestUtils.getField(factory, "httpClient") as java.net.http.HttpClient
        assertThat(http.connectTimeout()).contains(RestClientConfig.CONNECT_TIMEOUT)
        assertThat(http.followRedirects()).isEqualTo(java.net.http.HttpClient.Redirect.NEVER)
    }

    @Test
    fun `a DELETE on a pooled connection that dies after it arrived is sent once and reads as maybe sent`() {
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"skuId":"s"}"""))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        // Were it re-sent, it would find the licence gone, as Google would answer after the first one landed.
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":404}}"""))
        val w = writer(base())
        w.getLicenceAssignment("p", "s", "u@x")
        val call = w.releaseLicence("p", "s", "u@x")
        assertThat(methods()).containsExactly("GET", "DELETE")
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
        assertThat(ActionRules.outcomeOf(call.status, call.transport).first).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
    }

    @Test
    fun `a POST on a pooled connection that dies after it arrived is sent once`() {
        server.start()
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":409}}"""))
        val w = writer(base())
        w.getLicenceAssignment("p", "s", "u@x")
        val call = w.reassignLicence("p", "s", "u@x")
        assertThat(methods()).containsExactly("GET", "POST")
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
    }

    @Test
    fun `a PUT that dies after it arrived is sent once`() {
        server.start()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val call = writer(base()).setSuspended("g", true)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
    }

    @Test
    fun `a first-time DELETE that dies after arriving, on a host with a second address, is not re-sent and does not read as never sent`() {
        // localhost resolves to 127.0.0.1 and ::1, and the server listens on the first only: two routes, as googleapis.com has.
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) }
        val call = writer("http://localhost:${server.port}").releaseLicence("p", "s", "u@x")
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
    }

    @Test
    fun `a 408 on a DELETE is an answer and is not re-sent`() {
        server.start()
        server.enqueue(MockResponse().setResponseCode(408).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        val call = writer(base()).releaseLicence("p", "s", "u@x")
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(call.status).isEqualTo(408)
    }

    @Test
    fun `a redirect on a write is not followed`() {
        server.start()
        for (code in listOf(307, 308)) server.enqueue(MockResponse().setResponseCode(code).setHeader("Location", server.url("/elsewhere").toString()))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val w = writer(base())
        assertThat(w.releaseLicence("p", "s", "u@x").status).isEqualTo(307)
        assertThat(w.setSuspended("g", true).status).isEqualTo(308)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `a plain-text body beginning with a number comes back as valid json, the number not taken for the answer`() {
        server.start()
        server.enqueue(MockResponse().setResponseCode(404).setBody("404 Not Found"))
        val call = writer(base()).getLicenceAssignment("p", "s", "u@x")
        assertThat(call.responseJson).isEqualTo("""{"raw":"404 Not Found"}""")
    }
}

/** The bean production runs, not just the method above: nothing else builds the writer. */
class WriterWiringTest : PostgresTestBase() {
    @org.springframework.beans.factory.annotation.Autowired lateinit var factory: GoogleWriterFactory

    @Test
    fun `the production writer factory uses the client that cannot re-send`() {
        val writer = factory.forTenant(java.util.UUID.randomUUID())
        val client = ReflectionTestUtils.getField(writer, "restClient")!!
        assertThat(ReflectionTestUtils.getField(client, "clientRequestFactory")).isInstanceOf(JdkClientHttpRequestFactory::class.java)
    }
}
