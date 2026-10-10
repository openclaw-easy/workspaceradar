package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * [GoogleRetry]'s waits, through an injected sleeper so nothing here actually waits. 2026-10-10
 * audit: a `Retry-After` was capped at the 32 s exponential ceiling, so Google asking for a
 * minute got half of it and the next attempt was spent on another 429.
 */
class GoogleRetryTest {

    private val slept = mutableListOf<Long>()

    private fun failingThen(failures: Int, retryAfterMs: Long?): () -> String {
        var calls = 0
        return {
            calls++
            if (calls <= failures) throw RetryableGoogleException("429", retryAfterMs = retryAfterMs)
            "ok"
        }
    }

    @Test
    fun `a Retry-After longer than the exponential ceiling is honoured`() {
        val result = GoogleRetry.withBackoff(baseBackoffMs = 1, sleep = { slept += it }, block = failingThen(1, 90_000))

        assertThat(result).isEqualTo("ok")
        assertThat(slept).containsExactly(90_000L)
    }

    @Test
    fun `a huge Retry-After is capped at the Retry-After ceiling`() {
        GoogleRetry.withBackoff(baseBackoffMs = 1, sleep = { slept += it }, block = failingThen(1, 3_600_000))

        assertThat(slept).containsExactly(GoogleRetry.DEFAULT_MAX_RETRY_AFTER_MS)
    }

    /** Honouring long waits must not let one call park a scan thread for many minutes. */
    @Test
    fun `the total time one call spends waiting stays within its budget`() {
        assertThatThrownBy {
            GoogleRetry.withBackoff(baseBackoffMs = 1, sleep = { slept += it }, block = failingThen(100, 120_000))
        }.isInstanceOf(RetryableGoogleException::class.java)

        assertThat(slept.sum()).isLessThanOrEqualTo(GoogleRetry.DEFAULT_TOTAL_WAIT_BUDGET_MS)
        assertThat(slept).isNotEmpty()
    }

    @Test
    fun `without a Retry-After the exponential schedule is unchanged`() {
        assertThatThrownBy {
            GoogleRetry.withBackoff(maxAttempts = 4, baseBackoffMs = 10, sleep = { slept += it }, block = failingThen(100, null))
        }.isInstanceOf(RetryableGoogleException::class.java)

        assertThat(slept).hasSize(3)
        slept.forEachIndexed { attempt, ms -> assertThat(ms).isBetween((1L shl attempt) * 10, (1L shl attempt) * 10 + 10) }
    }
}
