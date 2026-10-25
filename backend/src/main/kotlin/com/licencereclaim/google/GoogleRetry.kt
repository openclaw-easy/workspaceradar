package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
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
 * attempts -- about a minute in the worst case.
 *
 * **`Retry-After` is honoured up to [maxRetryAfterMs]** (2026-10-10 audit), not clipped to the
 * 32 s exponential ceiling: Google asking for a minute and getting 32 s only spent the next
 * attempt on another 429. Longer waits are bounded per call by [totalWaitBudgetMs]: a wait that
 * would take the call past it is not started, and the last failure is thrown instead. [sleep]
 * is injectable so tests assert the waits without serving them.
 */
object GoogleRetry {
    private val log = LoggerFactory.getLogger(GoogleRetry::class.java)

    const val DEFAULT_MAX_ATTEMPTS = 7
    const val DEFAULT_BASE_BACKOFF_MS = 1_000L
    const val DEFAULT_MAX_BACKOFF_MS = 32_000L
    /** The longest single wait a `Retry-After` can ask for. */
    const val DEFAULT_MAX_RETRY_AFTER_MS = 120_000L
    /** The most one call waits in total across its retries -- above the ~70 s default schedule. */
    const val DEFAULT_TOTAL_WAIT_BUDGET_MS = 180_000L

    fun <T> withBackoff(
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
        maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
        maxRetryAfterMs: Long = DEFAULT_MAX_RETRY_AFTER_MS,
        totalWaitBudgetMs: Long = DEFAULT_TOTAL_WAIT_BUDGET_MS,
        sleep: (Long) -> Unit = Thread::sleep,
        block: () -> T,
    ): T {
        var lastFailure: RuntimeException? = null
        var waitedMs = 0L
        for (attempt in 0 until maxAttempts) {
            try {
                return block()
            } catch (e: RetryableGoogleException) {
                lastFailure = e
                // No point waiting after the last attempt: nothing follows it.
                if (attempt == maxAttempts - 1) break
                val exponential = ((1L shl attempt) * baseBackoffMs + Random.nextLong(baseBackoffMs.coerceAtLeast(1L)))
                    .coerceAtMost(maxBackoffMs)
                val backoffMs = maxOf(exponential, (e.retryAfterMs ?: 0L).coerceAtMost(maxRetryAfterMs))
                if (waitedMs + backoffMs > totalWaitBudgetMs) {
                    log.warn("Google call failed (attempt {}/{}); retry budget spent, giving up", attempt + 1, maxAttempts)
                    break
                }
                log.warn("Google call failed (attempt {}/{}), retrying in {}ms", attempt + 1, maxAttempts, backoffMs)
                sleep(backoffMs)
                waitedMs += backoffMs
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
open class PermanentGoogleException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * A core read (Directory, Licensing, the usage report) answered 401, or a 403 that is not a quota
 * limit: the permission we were granted at connect is gone -- the admin narrowed the grant, or
 * lost the admin role (2026-10-10 audit). Like [GoogleCredentialRejectedException], only the
 * admin can fix it, so the scan fails as `AUTH_FAILED` and monitoring backs off instead of
 * retrying every few hours. Optional reads never raise it: there a refusal only makes that one
 * feature unavailable.
 */
class GooglePermissionDeniedException(message: String) : PermanentGoogleException(message)

/**
 * Google refused our credential itself: the token endpoint answered a refresh with
 * `invalid_grant` (the admin revoked the app, or the grant expired), or there is no stored token
 * at all. Not `invalid_client`/`unauthorized_client`: those are our own OAuth client's
 * configuration, which no reconnect fixes (2026-10-10 audit). Distinct from Google being unavailable, because only this one needs the admin to
 * reconnect -- the scan fails as `AUTH_FAILED`, and monitoring waits a week before trying again
 * rather than the hours a transient failure gets (decision D3). An [IllegalStateException], as
 * every token-endpoint failure was before this type existed.
 */
class GoogleCredentialRejectedException(message: String) : IllegalStateException(message)

/** The `error.errors[].reason` values Google uses for a quota limit reported as a 403. */
internal val RATE_LIMIT_REASONS = setOf("userRateLimitExceeded", "rateLimitExceeded", "quotaExceeded")

/**
 * Whether a 403 body is Google's quota limit rather than a permission refusal: Admin SDK reports
 * both with the same status, and only the body tells them apart. Shared by every Google call
 * that must retry the one and refuse on the other.
 */
internal fun isGoogleRateLimit(json: ObjectMapper, body: String): Boolean {
    val errors = try {
        json.readTree(body)?.get("error")?.get("errors")
    } catch (e: Exception) {
        null
    } ?: return false
    return errors.isArray && errors.any { e -> e["reason"]?.takeIf { !it.isNull }?.asText() in RATE_LIMIT_REASONS }
}
