package com.licencereclaim.google.write

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.agent.DataTransferRules
import com.licencereclaim.agent.Transport
import com.licencereclaim.config.RestClientConfig
import com.licencereclaim.google.GoogleRetry
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random

/**
 * The RestClient implementation of [GoogleWorkspaceWriter]. Two things differ from the read
 * client's retry ([GoogleRetry]): a retry happens only when the request provably did not change
 * anything (it never left, or Google answered 429 before processing it), at most [maxAttempts]
 * times; and nothing is thrown. Every outcome, including no answer at all, comes back as a
 * [GoogleCall] for the evidence row, and [com.licencereclaim.agent.ActionRules] decides what it means.
 *
 * A `Retry-After` is honoured up to [maxRetryAfterMs] (30 s by default), not the read client's
 * two minutes: one execution must stay well inside its kind's claim timeout ([com.licencereclaim.agent.ActionRules.claimTimeout]),
 * which states the arithmetic.
 *
 * Each token refresh and each exchange runs under [callDeadline], whole. The client's read timeout ends when the headers
 * arrive, so a body that stalls after them would park the caller for ever, and the caller is the one thread every tenant's
 * approvals run on ([com.licencereclaim.agent.ActionConfig]). See [withinDeadline].
 *
 * URLs are built from the eight path segments below and nothing else: [com.licencereclaim.ArchitectureTest]
 * reads every slash-opening string literal in this package and allows exactly those.
 */
class HttpGoogleWorkspaceWriter(
    private val restClient: RestClient,
    private val accessToken: () -> String,
    private val licensingBaseUrl: String = DEFAULT_LICENSING_BASE_URL,
    private val adminBaseUrl: String = DEFAULT_ADMIN_BASE_URL,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val baseBackoffMs: Long = GoogleRetry.DEFAULT_BASE_BACKOFF_MS,
    private val maxRetryAfterMs: Long = MAX_RETRY_AFTER_MS,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val callDeadline: Duration = CALL_DEADLINE,
) : GoogleWorkspaceWriter {
    // Trailing tokens fail: Jackson would otherwise read `404 Not Found` as the number 404 and pass it on as JSON, which jsonb refuses.
    private val json = ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    private val log = LoggerFactory.getLogger(HttpGoogleWorkspaceWriter::class.java)

    override fun getLicenceAssignment(productId: String, skuId: String, userEmail: String): GoogleCall =
        perform("licensing.licenseAssignments.get", "GET", licenceUrl(productId, skuId, userEmail), licenceParams(productId, skuId, userEmail), null)

    override fun getUser(userId: String): GoogleCall =
        perform("directory.users.get", "GET", "$adminBaseUrl$USERS${enc(userId)}?projection=basic&fields=${enc(USER_READ_FIELDS)}", mapOf("userId" to userId), null)

    override fun releaseLicence(productId: String, skuId: String, userEmail: String): GoogleCall =
        perform("licensing.licenseAssignments.delete", "DELETE", licenceUrl(productId, skuId, userEmail), licenceParams(productId, skuId, userEmail), null)

    override fun reassignLicence(productId: String, skuId: String, userEmail: String): GoogleCall =
        perform("licensing.licenseAssignments.insert", "POST", "$licensingBaseUrl$PRODUCT${enc(productId)}$SKU${enc(skuId)}$USER_COLLECTION",
            licenceParams(productId, skuId, userEmail), json.writeValueAsString(mapOf("userId" to userEmail)))

    override fun setSuspended(userId: String, suspended: Boolean): GoogleCall =
        perform("directory.users.update", "PUT", "$adminBaseUrl$USERS${enc(userId)}?projection=basic&fields=${enc(USER_WRITE_FIELDS)}", mapOf("userId" to userId, "suspended" to suspended), json.writeValueAsString(mapOf("suspended" to suspended)))

    override fun getTransferParty(userId: String): GoogleCall =
        perform("directory.users.get", "GET", "$adminBaseUrl$USERS${enc(userId)}?projection=basic&fields=${enc(TRANSFER_PARTY_FIELDS)}", mapOf("userId" to userId), null)

    override fun listTransferApplications(): GoogleCall =
        perform("datatransfer.applications.list", "GET", "$adminBaseUrl$TRANSFER_APPLICATIONS?maxResults=$TRANSFER_PAGE", mapOf("maxResults" to TRANSFER_PAGE), null)

    override fun listTransfers(oldOwnerUserId: String): GoogleCall =
        perform("datatransfer.transfers.list", "GET", "$adminBaseUrl$TRANSFERS?oldOwnerUserId=${enc(oldOwnerUserId)}&maxResults=$TRANSFER_PAGE",
            mapOf("oldOwnerUserId" to oldOwnerUserId, "maxResults" to TRANSFER_PAGE), null)

    override fun insertTransfer(oldOwnerUserId: String, newOwnerUserId: String, applications: List<DataTransferRules.TransferApplication>): GoogleCall {
        val body = json.writeValueAsString(DataTransferRules.requestBody(oldOwnerUserId, newOwnerUserId, applications))
        // The request recorded is the body sent: the two owners and the applications with their parameters, nothing else.
        return perform("datatransfer.transfers.insert", "POST", "$adminBaseUrl$TRANSFERS", json.readValue(body, Map::class.java).mapKeys { it.key as String }, body)
    }

    override fun getTransfer(transferId: String): GoogleCall =
        perform("datatransfer.transfers.get", "GET", "$adminBaseUrl$TRANSFER${enc(transferId)}", mapOf("dataTransferId" to transferId), null)

    private fun licenceUrl(productId: String, skuId: String, userEmail: String) = "$licensingBaseUrl$PRODUCT${enc(productId)}$SKU${enc(skuId)}$USER${enc(userEmail)}"
    private fun licenceParams(productId: String, skuId: String, userEmail: String) = mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail)

    /** One try: what happened, and the `Retry-After` Google sent with it, if any. */
    private class Attempt(val call: GoogleCall, val retryAfterMs: Long? = null)

    private fun perform(endpoint: String, verb: String, url: String, params: Map<String, Any?>, body: String?): GoogleCall {
        val requestJson = json.writeValueAsString(params)
        var attemptNo = 0
        while (true) {
            val attempt = attempt(endpoint, verb, url, requestJson, body)
            val call = attempt.call
            // A NOT_SENT with a body is a local failure (no token, bad URL) that retrying will not fix; without one, the connection failed.
            val retryable = (call.transport == Transport.NOT_SENT && call.responseJson == null) || call.status == 429
            attemptNo++
            if (!retryable || attemptNo >= maxAttempts) return call
            val backoff = (1L shl (attemptNo - 1)) * baseBackoffMs + Random.nextLong(baseBackoffMs.coerceAtLeast(1L))
            val wait = maxOf(backoff, attempt.retryAfterMs ?: 0L)
            log.warn("Google {} {} did not go through (attempt {}/{}); retrying in {}ms", verb, endpoint, attemptNo, maxAttempts, wait)
            sleep(wait)
        }
    }

    private fun attempt(endpoint: String, verb: String, url: String, requestJson: String, body: String?): Attempt {
        // Everything that can fail before a byte leaves (the token source refreshing, a malformed URL)
        // is caught here: nothing was sent, retrying cannot fix it, and the reason goes in the evidence.
        val uri: URI
        val token: String
        try {
            uri = URI.create(url)
            token = withinDeadline(accessToken)
        } catch (e: Exception) {
            val reason = json.writeValueAsString(mapOf("error" to e.javaClass.simpleName))
            return Attempt(GoogleCall(endpoint, verb, requestJson, null, reason, Transport.NOT_SENT))
        }
        val spec = when (verb) {
            "GET" -> restClient.get().uri(uri)
            "DELETE" -> restClient.delete().uri(uri)
            "POST" -> restClient.post().uri(uri).contentType(MediaType.APPLICATION_JSON).body(body!!)
            "PUT" -> restClient.put().uri(uri).contentType(MediaType.APPLICATION_JSON).body(body!!)
            else -> error("verb $verb is not one this writer makes")
        }
        return try {
            withinDeadline {
                spec.header("Authorization", "Bearer $token").exchange { _, response ->
                    val retryAfterMs = response.headers.getFirst("Retry-After")?.trim()?.toLongOrNull()?.let { (it * 1000).coerceIn(0L, maxRetryAfterMs) }
                    val answered = GoogleCall(endpoint, verb, requestJson, response.statusCode.value(), asJson(response.body.readBytes().toString(Charsets.UTF_8)), Transport.ANSWERED)
                    Attempt(answered, retryAfterMs)
                }!!
            }
        } catch (e: ResourceAccessException) {
            Attempt(GoogleCall(endpoint, verb, requestJson, null, null, transportOf(e)))
        } catch (e: Exception) {
            // Anything else failed once the request was under way, so it proves nothing about whether it left: unknown,
            // never retried, with the reason in the evidence. Thrown on, the executor would have recorded a plain FAILED.
            // A deadline that expired is one of these: an answer may be on its way, and the write may have landed.
            Attempt(GoogleCall(endpoint, verb, requestJson, null, json.writeValueAsString(mapOf("error" to e.javaClass.simpleName)), Transport.MAY_HAVE_BEEN_SENT))
        }
    }

    /** Past [callDeadline]: its simple name is what the evidence row records. */
    private class DeadlineExceeded : RuntimeException()

    /**
     * Runs [block] on a thread of its own and waits at most [callDeadline] for it. On expiry the thread is interrupted, which
     * frees a stalled reader (the JDK client's stream answers an interrupt by cancelling the exchange and throwing), and the
     * caller goes on whether or not it did. Closing the response instead could make a blocked read return end-of-stream,
     * which would look like a complete body. A separate thread rather than a watchdog on the caller's own, so a late
     * interrupt can never land on the action thread's next call.
     */
    private fun <T> withinDeadline(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task, "google-write-call").apply { isDaemon = true }.start()
        try {
            return task.get(callDeadline.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            task.cancel(true)
            throw DeadlineExceeded()
        } catch (e: InterruptedException) {
            // The caller is being shut down. Its flag stays set for whoever owns it; the call's end is unknown like any other.
            task.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /**
     * Only a failure to connect proves nothing left: refused, no host, or a connect timeout (the
     * TCP handshake never finished, so no byte of the request was sent). Any other timeout,
     * a read timeout above all, came after the request may have gone, and proves nothing (spec §4.3).
     * The JDK client's connect timeout is matched by its simple name: `ArchitectureTest` forbids
     * naming that client's package anywhere in main, so no second HTTP client can creep in.
     */
    private fun transportOf(e: Throwable): Transport {
        val notSent = generateSequence(e) { it.cause }.any { c ->
            c is ConnectException || c is UnknownHostException || c.javaClass.simpleName == "HttpConnectTimeoutException" ||
                (c is SocketTimeoutException && c.message?.contains("connect timed out", ignoreCase = true) == true)
        }
        return if (notSent) Transport.NOT_SENT else Transport.MAY_HAVE_BEEN_SENT
    }

    /** `action_evidence` columns are jsonb: a body that is not JSON (an HTML 503, an empty 200) is kept verbatim inside a raw wrapper. */
    private fun asJson(body: String): String {
        val parsed = try { json.readTree(body) } catch (e: Exception) { null }
        return if (parsed != null && !parsed.isMissingNode) body else json.writeValueAsString(mapOf("raw" to body))
    }

    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    companion object {
        const val DEFAULT_LICENSING_BASE_URL = "https://licensing.googleapis.com"
        const val DEFAULT_ADMIN_BASE_URL = "https://admin.googleapis.com"
        const val DEFAULT_MAX_ATTEMPTS = 3
        /** The longest `Retry-After` this writer waits; see [com.licencereclaim.agent.ActionRules.CLAIM_TIMEOUT]. */
        const val MAX_RETRY_AFTER_MS = 30_000L
        /** The longest one token refresh, or one exchange with its whole body, may take: a connect and a read timeout. See [com.licencereclaim.agent.ActionRules.CLAIM_TIMEOUT]. */
        val CALL_DEADLINE: Duration = RestClientConfig.CONNECT_TIMEOUT.plus(RestClientConfig.READ_TIMEOUT)
        /** What the reads before a write need, and all that is stored of them: who the user is, whether they are suspended, whether they hold an admin role. */
        private const val USER_READ_FIELDS = "id,primaryEmail,suspended,isAdmin,isDelegatedAdmin"
        /** All Google's answer to the PUT keeps, verbatim, for 365 days: never the full profile (DPA Annex 1). */
        private const val USER_WRITE_FIELDS = "id,primaryEmail,suspended"
        /** What a data transfer's reads of the two users need and keep (data transfer spec §4.3): who, suspended, archived. */
        private const val TRANSFER_PARTY_FIELDS = "id,primaryEmail,suspended,archived"
        /** One page of applications or transfers: 100, Google's documented default; Google states no maximum. */
        private const val TRANSFER_PAGE = 100
        // The only path segments in this package (ArchitectureTest reads them as the allow-list).
        private const val PRODUCT = "/apps/licensing/v1/product/"
        private const val SKU = "/sku/"
        private const val USER = "/user/"
        private const val USER_COLLECTION = "/user"
        private const val USERS = "/admin/directory/v1/users/"
        private const val TRANSFER_APPLICATIONS = "/admin/datatransfer/v1/applications"
        private const val TRANSFERS = "/admin/datatransfer/v1/transfers"
        private const val TRANSFER = "/admin/datatransfer/v1/transfers/"
    }
}
