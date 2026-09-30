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
 *
 * **Sized to Google's quota windows** (pre-launch audit). Admin SDK quotas refill per minute;
 * the old schedule (250 ms doubling, 5 attempts) gave up after about 4 seconds, so a burst
 * failed the whole scan (Directory, Licensing) or dropped a sampled date (Reports) while the
 * quota was still refilling. Now: 1 s doubling, each wait capped at [maxBackoffMs], 7
 * attempts -- about a minute in the worst case. A `Retry-After` Google sends
 * ([RetryableGoogleException.retryAfterMs]) is the least we wait, still within the cap.
 */
object GoogleRetry {
    private val log = LoggerFactory.getLogger(GoogleRetry::class.java)

    const val DEFAULT_MAX_ATTEMPTS = 7
    const val DEFAULT_BASE_BACKOFF_MS = 1_000L
    const val DEFAULT_MAX_BACKOFF_MS = 32_000L

    fun <T> withBackoff(
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
        maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
        block: () -> T,
    ): T {
        var lastFailure: RuntimeException? = null
        repeat(maxAttempts) { attempt ->
            try {
                return block()
            } catch (e: RetryableGoogleException) {
                lastFailure = e
                // No point waiting after the last attempt: nothing follows it.
                if (attempt == maxAttempts - 1) return@repeat
                val exponential = (1L shl attempt) * baseBackoffMs + Random.nextLong(baseBackoffMs.coerceAtLeast(1L))
                val backoffMs = maxOf(exponential, e.retryAfterMs ?: 0L).coerceAtMost(maxBackoffMs)
                log.warn("Google call failed (attempt {}/{}), retrying in {}ms", attempt + 1, maxAttempts, backoffMs)
                Thread.sleep(backoffMs)
            }
        }
        throw lastFailure ?: IllegalStateException("retry exhausted without a recorded failure")
    }
}

/** [retryAfterMs] is Google's own `Retry-After`, when it sent one: the least [GoogleRetry] waits. */
class RetryableGoogleException(
    message: String,
    cause: Throwable? = null,
    val retryAfterMs: Long? = null,
) : RuntimeException(message, cause)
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
