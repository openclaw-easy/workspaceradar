package com.licencereclaim.google.write

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.ActionRules
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.Transport
import com.licencereclaim.config.RestClientConfig
import okhttp3.Protocol
import okhttp3.internal.http2.ErrorCode
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.web.client.RestClient
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread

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

    /** Data transfer spec §4.3: the fourth write, on the client that cannot re-send, behaves as the other POST does. */
    @Test
    fun `a transfer request on a pooled connection that dies after it arrived is sent once`() {
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"T2"}"""))
        val w = writer(base())
        w.listTransfers("g1")
        val call = w.insertTransfer("g1", "g2", com.licencereclaim.agent.DataTransferRules.applications(includeCalendar = true))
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

    /**
     * The JDK client's read timeout ends when the headers arrive, so nothing but the writer's own deadline bounds the body.
     * A real socket, because the block is in the client's stream: the server sends the headers and half a body, then nothing.
     */
    private fun stallingServer(afterHeaders: (java.io.OutputStream) -> Unit = {}) = StallingServer(afterHeaders)

    class StallingServer(private val afterHeaders: (java.io.OutputStream) -> Unit) : AutoCloseable {
        private val socket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val accepted = AtomicInteger()
        val clientHungUp = CountDownLatch(1)
        val base = "http://127.0.0.1:${socket.localPort}"
        private val worker = thread(isDaemon = true) {
            while (!socket.isClosed) {
                val s = try { socket.accept() } catch (e: java.io.IOException) { break }
                accepted.incrementAndGet()
                thread(isDaemon = true) { serve(s) }
            }
        }
        private fun serve(s: java.net.Socket) {
            try {
                s.use {
                    val input = s.getInputStream()
                    val request = StringBuilder()
                    while (!request.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) return; request.append(c.toChar()) }
                    val out = s.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1000\r\n\r\n{\"kind\":".toByteArray())
                    out.flush()
                    afterHeaders(out)
                    // Silence. The read ends only when the client gives up the connection.
                    while (input.read() >= 0) { /* a request body, if any */ }
                }
            } catch (e: java.io.IOException) {
                // The client reset the connection: it gave up, the same as an end of stream.
            }
            clientHungUp.countDown()
        }
        override fun close() { socket.close(); worker.join(1000) }
    }

    private fun deadlined(base: String, deadline: Duration = Duration.ofMillis(400)) =
        HttpGoogleWorkspaceWriter(client, { "tok" }, base, base, maxAttempts = 3, baseBackoffMs = 1, sleep = {}, callDeadline = deadline)

    @Test
    fun `a body that stalls after the headers ends at the deadline, once, as maybe sent, and frees the connection`() {
        stallingServer().use { stalled ->
            val call = assertTimeoutPreemptively(Duration.ofSeconds(15)) { deadlined(stalled.base).releaseLicence("p", "s", "u@x") }
            assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
            assertThat(call.status).isNull()
            assertThat(call.responseJson).isEqualTo("""{"error":"DeadlineExceeded"}""")
            assertThat(ActionRules.outcomeOf(call.status, call.transport).first).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
            assertThat(stalled.accepted.get()).isEqualTo(1)
            // The interrupt reached the blocked read: the reader let go, it is not parked behind a returned call.
            assertThat(stalled.clientHungUp.await(10, TimeUnit.SECONDS)).isTrue()
        }
    }

    @Test
    fun `a body that trickles for ever ends at the deadline too, since each byte would reset a read timeout`() {
        val trickle: (java.io.OutputStream) -> Unit = { out -> while (true) { out.write(' '.code); out.flush(); Thread.sleep(50) } }
        stallingServer(trickle).use { stalled ->
            val call = assertTimeoutPreemptively(Duration.ofSeconds(15)) { deadlined(stalled.base).setSuspended("g", true) }
            assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
            assertThat(stalled.accepted.get()).isEqualTo(1)
        }
    }

    @Test
    fun `a stalled read before a write says so and the thread is free for the next tenant's call`() {
        stallingServer().use { stalled ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"skuId":"s"}"""))
            val first = assertTimeoutPreemptively(Duration.ofSeconds(15)) { deadlined(stalled.base).getLicenceAssignment("p", "s", "u@x") }
            assertThat(first.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
            val next = assertTimeoutPreemptively(Duration.ofSeconds(15)) { deadlined(base()).getLicenceAssignment("p", "s", "u@x") }
            assertThat(next.status).isEqualTo(200)
        }
    }

    @Test
    fun `a token refresh that stalls ends at the deadline, and nothing was sent`() {
        server.start()
        val stuck = CountDownLatch(1)
        val w = HttpGoogleWorkspaceWriter(client, { stuck.await(); "tok" }, base(), base(), maxAttempts = 3, baseBackoffMs = 1, sleep = {}, callDeadline = Duration.ofMillis(200))
        val call = assertTimeoutPreemptively(Duration.ofSeconds(15)) { w.releaseLicence("p", "s", "u@x") }
        assertThat(call.transport).isEqualTo(Transport.NOT_SENT)
        assertThat(call.responseJson).isEqualTo("""{"error":"DeadlineExceeded"}""")
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun `a plain-text body beginning with a number comes back as valid json, the number not taken for the answer`() {
        server.start()
        server.enqueue(MockResponse().setResponseCode(404).setBody("404 Not Found"))
        val call = writer(base()).getLicenceAssignment("p", "s", "u@x")
        assertThat(call.responseJson).isEqualTo("""{"raw":"404 Not Found"}""")
    }
}

/**
 * HTTP/2 over TLS, as Google speaks it: the JDK client with the production settings and a trust store for the test certificate.
 * MockWebServer negotiates h2 by ALPN, and the JDK client refuses cleartext h2 without an upgrade, so `WriterTransportTest` above
 * is HTTP/1.1 only.
 */
class WriterTransportHttp2Test {
    private lateinit var server: MockWebServer
    private lateinit var client: RestClient

    @BeforeEach fun start() {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server = MockWebServer()
        server.useHttps(serverCerts.sslSocketFactory(), false)
        server.protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
        server.start()
        val sslContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(clientCerts.trustManager), null) }
        val http = java.net.http.HttpClient.newBuilder()
            .sslContext(sslContext)
            .connectTimeout(RestClientConfig.CONNECT_TIMEOUT)
            .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
            .build()
        client = RestClient.builder().requestFactory(JdkClientHttpRequestFactory(http).apply { setReadTimeout(RestClientConfig.READ_TIMEOUT) }).build()
    }
    @AfterEach fun stop() { server.shutdown() }

    private fun writer(deadline: Duration = Duration.ofSeconds(10)): HttpGoogleWorkspaceWriter {
        val base = "https://localhost:${server.port}"
        return HttpGoogleWorkspaceWriter(client, { "tok" }, base, base, maxAttempts = 3, baseBackoffMs = 1, sleep = {}, callDeadline = deadline)
    }

    private fun resetWith(code: ErrorCode) = MockResponse().setSocketPolicy(SocketPolicy.RESET_STREAM_AT_START).setHttp2ErrorCode(code.httpCode)

    @Test
    fun `a stream the server refused is re-sent by the JDK client, since RFC 9113 says it was not processed`() {
        server.enqueue(resetWith(ErrorCode.REFUSED_STREAM))
        server.enqueue(MockResponse().setResponseCode(204))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(call.status).isEqualTo(204)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `any other reset is not re-sent and reads as maybe sent`() {
        server.enqueue(resetWith(ErrorCode.INTERNAL_ERROR))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
    }

    @Test
    fun `each write goes through over HTTP-2 with its body and comes back answered`() {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(200).setBody("""{"kind":"ok"}""")) }
        val w = writer()
        val put = w.setSuspended("g", true)
        assertThat(put.status).isEqualTo(200)
        assertThat(server.takeRequest().let { it.method to it.body.readUtf8() }).isEqualTo("PUT" to """{"suspended":true}""")
        val post = w.reassignLicence("p", "s", "u@x")
        assertThat(post.status).isEqualTo(200)
        assertThat(server.takeRequest().let { it.method to it.body.readUtf8() }).isEqualTo("POST" to """{"userId":"u@x"}""")
    }

    @Test
    fun `a stalled body over HTTP-2 ends at the deadline as maybe sent`() {
        // A first burst of the body, then a pause longer than the deadline, which is long enough for the handshake.
        // A DELETE, because MockWebServer applies the same throttle to reading a request's body.
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"kind\":\"" + "x".repeat(4096) + "\"}").throttleBody(16, 6, TimeUnit.SECONDS))
        val call = assertTimeoutPreemptively(Duration.ofSeconds(30)) { writer(Duration.ofSeconds(3)).releaseLicence("p", "s", "u@x") }
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
        assertThat(call.responseJson).isEqualTo("""{"error":"DeadlineExceeded"}""")
        assertThat(server.requestCount).isEqualTo(1)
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
