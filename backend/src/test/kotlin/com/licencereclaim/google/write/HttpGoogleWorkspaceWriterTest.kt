package com.licencereclaim.google.write

import com.licencereclaim.agent.ActionRules
import com.licencereclaim.agent.Transport
import com.licencereclaim.config.RestClientConfig
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.boot.web.client.ClientHttpRequestFactories
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.http.HttpConnectTimeoutException
import java.time.Duration

class HttpGoogleWorkspaceWriterTest {
    private lateinit var server: MockWebServer
    private val waits = mutableListOf<Long>()

    @BeforeEach fun start() { server = MockWebServer(); server.start() }
    @AfterEach fun stop() { server.shutdown() }

    private fun writer(readTimeoutMs: Long = 2_000): HttpGoogleWorkspaceWriter {
        val base = server.url("").toString().trimEnd('/')
        val settings = ClientHttpRequestFactorySettings.DEFAULTS.withConnectTimeout(Duration.ofSeconds(2)).withReadTimeout(Duration.ofMillis(readTimeoutMs))
        return HttpGoogleWorkspaceWriter(
            restClient = RestClient.builder().requestFactory(ClientHttpRequestFactories.get(settings)).build(),
            accessToken = { "tok" }, licensingBaseUrl = base, adminBaseUrl = base, maxAttempts = 3, baseBackoffMs = 1, sleep = { waits += it },
        )
    }

    @Test
    fun `release sends one DELETE to the exact licensing path with the bearer token and records the answer verbatim`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        val call = writer().releaseLicence("Google-Apps", "1010020027", "Alex@Example.com")
        val req = server.takeRequest()
        assertThat(req.method).isEqualTo("DELETE")
        assertThat(req.path).isEqualTo("/apps/licensing/v1/product/Google-Apps/sku/1010020027/user/Alex%40Example.com")
        assertThat(req.getHeader("Authorization")).isEqualTo("Bearer tok")
        assertThat(call.endpoint).isEqualTo("licensing.licenseAssignments.delete")
        assertThat(call.verb).isEqualTo("DELETE")
        assertThat(call.status).isEqualTo(200)
        assertThat(call.transport).isEqualTo(Transport.ANSWERED)
        assertThat(call.requestJson).isEqualTo("""{"productId":"Google-Apps","skuId":"1010020027","userId":"Alex@Example.com"}""")
        assertThat(call.responseJson).describedAs("an empty body is still valid jsonb").isEqualTo("""{"raw":""}""")
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `reassign POSTs the userId body to the collection path, suspend PUTs the flag to the user`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"userId":"a@x.test","skuId":"1010020027"}"""))
        val insert = writer().reassignLicence("Google-Apps", "1010020027", "a@x.test")
        val req = server.takeRequest()
        assertThat(req.method).isEqualTo("POST")
        assertThat(req.path).isEqualTo("/apps/licensing/v1/product/Google-Apps/sku/1010020027/user")
        assertThat(req.body.readUtf8()).isEqualTo("""{"userId":"a@x.test"}""")
        assertThat(req.getHeader("Content-Type")).startsWith("application/json")
        assertThat(insert.endpoint).isEqualTo("licensing.licenseAssignments.insert")
        assertThat(insert.responseJson).isEqualTo("""{"userId":"a@x.test","skuId":"1010020027"}""")

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"g1","primaryEmail":"a@x.test","suspended":true}"""))
        val put = writer().setSuspended("g1", true)
        val req2 = server.takeRequest()
        assertThat(req2.method).isEqualTo("PUT")
        // The mask is what keeps the rest of the profile out of the evidence row (DPA Annex 1): a real server honours it, so the request is what to pin.
        assertThat(req2.path).isEqualTo("/admin/directory/v1/users/g1?projection=basic&fields=id%2CprimaryEmail%2Csuspended")
        assertThat(req2.body.readUtf8()).isEqualTo("""{"suspended":true}""")
        assertThat(put.endpoint).isEqualTo("directory.users.update")
        assertThat(put.requestJson).isEqualTo("""{"userId":"g1","suspended":true}""")
    }

    @Test
    fun `the precondition reads are GETs on the same paths, with projection basic for the user`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":404}}"""))
        val lic = writer().getLicenceAssignment("Google-Apps", "1010020027", "a@x.test")
        assertThat(server.takeRequest().let { it.method to it.path }).isEqualTo("GET" to "/apps/licensing/v1/product/Google-Apps/sku/1010020027/user/a%40x.test")
        assertThat(lic.endpoint).isEqualTo("licensing.licenseAssignments.get")
        assertThat(lic.status).isEqualTo(404)
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"suspended":false}"""))
        val user = writer().getUser("g1")
        assertThat(server.takeRequest().let { it.method to it.path }).isEqualTo("GET" to "/admin/directory/v1/users/g1?projection=basic&fields=id%2CprimaryEmail%2Csuspended%2CisAdmin%2CisDelegatedAdmin")
        assertThat(user.endpoint).isEqualTo("directory.users.get")
        assertThat(user.responseJson).isEqualTo("""{"suspended":false}""")
    }

    @Test
    fun `the data transfer calls use the documented paths, the request body names only the owners and the applications`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"g1","primaryEmail":"a@x.test","suspended":true}"""))
        val party = writer().getTransferParty("g1")
        assertThat(server.takeRequest().let { it.method to it.path }).isEqualTo("GET" to "/admin/directory/v1/users/g1?projection=basic&fields=id%2CprimaryEmail%2Csuspended%2Carchived")
        assertThat(party.endpoint).isEqualTo("directory.users.get")

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"applications":[]}"""))
        val apps = writer().listTransferApplications()
        assertThat(server.takeRequest().let { it.method to it.path }).isEqualTo("GET" to "/admin/datatransfer/v1/applications?maxResults=100")
        assertThat(apps.endpoint).isEqualTo("datatransfer.applications.list")

        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val list = writer().listTransfers("g 1")
        assertThat(server.takeRequest().let { it.method to it.path }).isEqualTo("GET" to "/admin/datatransfer/v1/transfers?oldOwnerUserId=g%201&maxResults=100")
        assertThat(list.requestJson).isEqualTo("""{"oldOwnerUserId":"g 1","maxResults":100}""")

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"T1","overallTransferStatusCode":"new"}"""))
        val insert = writer().insertTransfer("g1", "g2", com.licencereclaim.agent.DataTransferRules.applications(includeCalendar = false))
        val req = server.takeRequest()
        assertThat(req.method).isEqualTo("POST")
        assertThat(req.path).isEqualTo("/admin/datatransfer/v1/transfers")
        val sent = req.body.readUtf8()
        assertThat(sent).isEqualTo(
            """{"oldOwnerUserId":"g1","newOwnerUserId":"g2","applicationDataTransfers":[{"applicationId":"55656082996","applicationTransferParams":[{"key":"PRIVACY_LEVEL","value":["PRIVATE","SHARED"]}]}]}""",
        )
        assertThat(insert.requestJson).describedAs("the evidence keeps the body sent").isEqualTo(sent)
        assertThat(insert.endpoint).isEqualTo("datatransfer.transfers.insert")
        assertThat(insert.verb).isEqualTo("POST")
        assertThat(insert.responseJson).isEqualTo("""{"id":"T1","overallTransferStatusCode":"new"}""")

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"T/1"}"""))
        val get = writer().getTransfer("T/1")
        assertThat(server.takeRequest().let { it.method to it.path }).isEqualTo("GET" to "/admin/datatransfer/v1/transfers/T%2F1")
        assertThat(get.endpoint).isEqualTo("datatransfer.transfers.get")
        assertThat(server.requestCount).isEqualTo(5)
    }

    @Test
    fun `a 403 is answered once, never retried`() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(call.status).isEqualTo(403)
        assertThat(call.transport).isEqualTo(Transport.ANSWERED)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(waits).isEmpty()
    }

    @Test
    fun `a 429 is retried with Retry-After, then the last answer is recorded`() {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "2").setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(429).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(429).setBody("{}"))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(server.requestCount).isEqualTo(3)
        assertThat(call.status).isEqualTo(429)
        assertThat(waits).hasSize(2)
        assertThat(waits[0]).isGreaterThanOrEqualTo(2_000)
    }

    @Test
    fun `a Retry-After longer than the writer's cap is clamped to it`() {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "600").setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(call.status).isEqualTo(200)
        assertThat(waits).containsExactly(HttpGoogleWorkspaceWriter.MAX_RETRY_AFTER_MS)
        assertThat(HttpGoogleWorkspaceWriter.MAX_RETRY_AFTER_MS).isEqualTo(30_000L)
    }

    /**
     * The claim timeout must outlast any live execution, or the sweep reaps a call that is still
     * waiting for Google. Worst case: two calls (the read, the write), each [HttpGoogleWorkspaceWriter.DEFAULT_MAX_ATTEMPTS]
     * attempts of a token refresh and a request (each cut off at the writer's deadline, stalled body included), with the
     * longest honoured wait between attempts. The exponential backoff (under 3 s) is inside that wait.
     */
    @Test
    fun `one execution's worst case stays well inside the claim timeout`() {
        val attempt = HttpGoogleWorkspaceWriter.CALL_DEADLINE.multipliedBy(2)
        val maxAttempts = HttpGoogleWorkspaceWriter.DEFAULT_MAX_ATTEMPTS.toLong()
        val perCall = attempt.multipliedBy(maxAttempts).plus(Duration.ofMillis(HttpGoogleWorkspaceWriter.MAX_RETRY_AFTER_MS).multipliedBy(maxAttempts - 1))
        // The Directory read, the licence read, the write.
        val execution = perCall.multipliedBy(3)
        assertThat(execution).isEqualTo(Duration.ofSeconds(810))
        // Data transfer spec §4.3: the two Directory reads, the applications list, the transfer list, the request (ruling 1068).
        val transfer = perCall.multipliedBy(5)
        assertThat(transfer).isEqualTo(Duration.ofSeconds(1350))
        assertThat(ActionRules.TRANSFER_CLAIM_TIMEOUT).isGreaterThanOrEqualTo(transfer.multipliedBy(2))
        // Ruling 1087: every other kind keeps the 30 minutes its three calls need.
        assertThat(ActionRules.CLAIM_TIMEOUT).isEqualTo(Duration.ofMinutes(30))
        assertThat(ActionRules.claimTimeout(com.licencereclaim.agent.ProposalKind.RELEASE_LICENCE)).isEqualTo(ActionRules.CLAIM_TIMEOUT)
        assertThat(ActionRules.claimTimeout(com.licencereclaim.agent.ProposalKind.TRANSFER_DATA)).isEqualTo(ActionRules.TRANSFER_CLAIM_TIMEOUT)
        // Not the client's timeouts alone: those stop once the headers arrive.
        assertThat(HttpGoogleWorkspaceWriter.CALL_DEADLINE).isEqualTo(RestClientConfig.CONNECT_TIMEOUT.plus(RestClientConfig.READ_TIMEOUT))
        assertThat(ActionRules.CLAIM_TIMEOUT).isGreaterThanOrEqualTo(execution.multipliedBy(2))
    }

    private fun failingWith(e: IOException) = HttpGoogleWorkspaceWriter(
        RestClient.builder().requestFactory(ClientHttpRequestFactory { _, _ -> throw e }).build(),
        { "tok" }, "http://127.0.0.1:1", "http://127.0.0.1:1", maxAttempts = 3, baseBackoffMs = 1, sleep = { waits += it },
    )

    @Test
    fun `a connect timeout never opened the connection, so it is NOT_SENT and retried`() {
        for (e in listOf(SocketTimeoutException("Connect timed out"), SocketTimeoutException("connect timed out"), HttpConnectTimeoutException("HTTP connect timed out"))) {
            waits.clear()
            val call = failingWith(e).releaseLicence("p", "s", "u@x")
            assertThat(call.transport).describedAs(e.toString()).isEqualTo(Transport.NOT_SENT)
            assertThat(call.responseJson).isNull()
            assertThat(waits).describedAs("retried, as nothing left").hasSize(2)
        }
    }

    @Test
    fun `a read timeout, or a timeout that does not say it was the connect, may have been sent and is not retried`() {
        for (e in listOf(SocketTimeoutException("Read timed out"), SocketTimeoutException(null as String?), java.net.http.HttpTimeoutException("request timed out"))) {
            waits.clear()
            val call = failingWith(e).releaseLicence("p", "s", "u@x")
            assertThat(call.transport).describedAs(e.toString()).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
            assertThat(waits).isEmpty()
        }
    }

    @Test
    fun `a 5xx is answered once and never retried, since the write may have landed`() {
        server.enqueue(MockResponse().setResponseCode(503).setBody("<html>bad gateway</html>"))
        val call = writer().releaseLicence("p", "s", "u@x")
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(call.status).isEqualTo(503)
        assertThat(call.transport).isEqualTo(Transport.ANSWERED)
        assertThat(call.responseJson).isEqualTo("""{"raw":"<html>bad gateway</html>"}""")
    }

    @Test
    fun `a read timeout after sending is MAY_HAVE_BEEN_SENT with no status and no retry`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val call = writer(readTimeoutMs = 200).releaseLicence("p", "s", "u@x")
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
        assertThat(call.status).isNull()
        assertThat(call.responseJson).isNull()
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `a connection refused is retried and ends NOT_SENT`() {
        val port = server.port
        server.shutdown()
        val w = HttpGoogleWorkspaceWriter(RestClient.builder().build(), { "tok" }, "http://127.0.0.1:$port", "http://127.0.0.1:$port", maxAttempts = 3, baseBackoffMs = 1, sleep = { waits += it })
        val call = w.releaseLicence("p", "s", "u@x")
        assertThat(call.transport).isEqualTo(Transport.NOT_SENT)
        assertThat(call.status).isNull()
        assertThat(waits).hasSize(2)
        server = MockWebServer(); server.start() // for @AfterEach
    }

    @Test
    fun `the access token is read per call, never cached here`() {
        var n = 0
        val base = server.url("").toString().trimEnd('/')
        val w = HttpGoogleWorkspaceWriter(RestClient.builder().build(), { "tok-${++n}" }, base, base, maxAttempts = 1, baseBackoffMs = 1, sleep = {})
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        w.getUser("g1"); w.getUser("g1")
        assertThat(server.takeRequest().getHeader("Authorization")).isEqualTo("Bearer tok-1")
        assertThat(server.takeRequest().getHeader("Authorization")).isEqualTo("Bearer tok-2")
    }

    @Test
    fun `a token source that throws is NOT_SENT with the reason recorded, never retried and never thrown`() {
        val base = server.url("").toString().trimEnd('/')
        val w = HttpGoogleWorkspaceWriter(RestClient.builder().build(), { throw IllegalStateException("no refresh token") }, base, base, maxAttempts = 3, baseBackoffMs = 1, sleep = { waits += it })
        val call = w.releaseLicence("Google-Apps", "1010020027", "a@x.test")
        assertThat(call.transport).isEqualTo(Transport.NOT_SENT)
        assertThat(call.status).isNull()
        assertThat(call.responseJson).isEqualTo("""{"error":"IllegalStateException"}""")
        assertThat(call.requestJson).contains("1010020027")
        assertThat(server.requestCount).isEqualTo(0)
        assertThat(waits).isEmpty()
    }

    @Test
    fun `an unexpected error once the request was under way is MAY_HAVE_BEEN_SENT, never retried and never thrown`() {
        server.enqueue(MockResponse().setResponseCode(204))
        val base = server.url("").toString().trimEnd('/')
        // The request reaches Google, then something other than an I/O failure goes wrong on the way back.
        val client = RestClient.builder().requestInterceptor { req, body, exec -> exec.execute(req, body); throw IllegalStateException("boom") }.build()
        val w = HttpGoogleWorkspaceWriter(client, { "tok" }, base, base, maxAttempts = 3, baseBackoffMs = 1, sleep = { waits += it })
        val call = w.releaseLicence("Google-Apps", "1010020027", "a@x.test")
        assertThat(call.transport).isEqualTo(Transport.MAY_HAVE_BEEN_SENT)
        assertThat(call.status).isNull()
        assertThat(call.responseJson).isEqualTo("""{"error":"IllegalStateException"}""")
        assertThat(server.requestCount).describedAs("never retried: the first one may have landed").isEqualTo(1)
        assertThat(waits).isEmpty()
    }

    @Test
    fun `a product or sku id with a space or brace is percent-encoded into a valid path rather than thrown`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val call = writer().releaseLicence("Google Apps{", "sku 1", "a@x.test")
        assertThat(call.transport).isEqualTo(Transport.ANSWERED)
        assertThat(server.takeRequest().path).isEqualTo("/apps/licensing/v1/product/Google%20Apps%7B/sku/sku%201/user/a%40x.test")
    }
}
