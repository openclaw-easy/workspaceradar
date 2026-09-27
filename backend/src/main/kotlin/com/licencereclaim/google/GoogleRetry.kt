package com.licencereclaim.google

import org.slf4j.LoggerFactory
import kotlin.random.Random

/**
 * Google rate-limits aggressively on Reports. Retries 429, 5xx and quota-limit 403s (the
 * caller decides which failures are [RetryableGoogleException]) with exponential backoff and
 * jitter; any other 4xx is a real error and is not retried.
 *
 * A date that ultimately cannot be fetched is dropped by the caller, which degrades the
 * scan's confidence. It must never be allowed to look like an empty report, because an
 * empty report means "no activity" and would manufacture dormancy.
 *
 * [baseBackoffMs] is a parameter rather than a fixed constant purely so tests can shrink the
 * delay and keep the suite fast -- the retry/backoff shape itself (exponential, jittered,
 * retried only for [RetryableGoogleException]) is unchanged from its default.
 */
object GoogleRetry {
    private val log = LoggerFactory.getLogger(GoogleRetry::class.java)

    fun <T> withBackoff(maxAttempts: Int = 5, baseBackoffMs: Long = 250L, block: () -> T): T {
        var lastFailure: RuntimeException? = null
        repeat(maxAttempts) { attempt ->
            try {
                return block()
            } catch (e: RetryableGoogleException) {
                lastFailure = e
                // No point waiting after the last attempt: nothing follows it.
                if (attempt == maxAttempts - 1) return@repeat
                val backoffMs = (1L shl attempt) * baseBackoffMs + Random.nextLong(baseBackoffMs.coerceAtLeast(1L))
                log.warn("Google call failed (attempt {}/{}), retrying in {}ms", attempt + 1, maxAttempts, backoffMs)
                Thread.sleep(backoffMs)
            }
        }
        throw lastFailure ?: IllegalStateException("retry exhausted without a recorded failure")
    }
}

class RetryableGoogleException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
class PermanentGoogleException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Google refused our credential itself: the token endpoint answered a refresh with 400/401
 * (`invalid_grant` once an admin revokes the app, `unauthorized_client`), or there is no stored
 * token at all. Distinct from Google being unavailable, because only this one needs the admin to
 * reconnect -- the scan fails as `AUTH_FAILED`, and monitoring waits a week before trying again
 * rather than the hours a transient failure gets (decision D3). An [IllegalStateException], as
 * every token-endpoint failure was before this type existed.
 */
class GoogleCredentialRejectedException(message: String) : IllegalStateException(message)
