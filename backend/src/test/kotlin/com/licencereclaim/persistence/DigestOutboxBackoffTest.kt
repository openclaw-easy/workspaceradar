package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.util.UUID

/**
 * A failed digest waits [retryAfter] before its second attempt, then twice as long before each
 * later one, so the attempts spread over days rather than being spent in the first hours of a
 * mail outage (2026-10-25 audit).
 */
class DigestOutboxBackoffTest(
    @Autowired val outbox: DigestOutboxRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private val retryAfter = Duration.ofMinutes(30)

    private fun claim() = outbox.claimDue(10, maxAttempts = 8, maxAge = Duration.ofDays(7), retryAfter = retryAfter)

    private fun lastAttemptMinutesAgo(id: UUID, minutes: Long) =
        jdbc.sql("update digest_outbox set last_attempt_at = now() - (? * interval '1 minute') where id = ?").params(minutes, id).update()

    @Test
    fun `the wait between attempts doubles after each failure`() {
        val tenant = tenants.create("C-outbox-backoff", "outbox-backoff.test")
        val job = jobs.create(tenant.id, 90)
        val id = UUID.randomUUID()
        jdbc.sql("insert into digest_outbox (id, tenant_id, scan_job_id, recipient, facts) values (?, ?, ?, ?, '{}'::jsonb)")
            .params(id, tenant.id, job.id, "admin@outbox-backoff.test").update()

        assertThat(claim().map { it.id }).describedAs("first attempt: due at once").contains(id)

        lastAttemptMinutesAgo(id, 29)
        assertThat(claim().map { it.id }).describedAs("second attempt waits 30 minutes").doesNotContain(id)
        lastAttemptMinutesAgo(id, 31)
        assertThat(claim().map { it.id }).contains(id)

        lastAttemptMinutesAgo(id, 31)
        assertThat(claim().map { it.id }).describedAs("third attempt waits an hour").doesNotContain(id)
        lastAttemptMinutesAgo(id, 61)
        assertThat(claim().map { it.id }).contains(id)

        lastAttemptMinutesAgo(id, 61)
        assertThat(claim().map { it.id }).describedAs("fourth attempt waits two hours").doesNotContain(id)
        lastAttemptMinutesAgo(id, 121)
        assertThat(claim().map { it.id }).contains(id)
    }
}
