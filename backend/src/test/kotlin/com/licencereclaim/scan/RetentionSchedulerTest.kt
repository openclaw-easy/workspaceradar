package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant

/**
 * Item 3 of the batch-2 fix wave: [EvidenceRepository.prune] existed with no caller anywhere
 * in `src/main`, and [com.licencereclaim.LicenceReclaimApplication] had no
 * `@EnableScheduling` -- so spec section 13's 30-day retention never actually ran against a
 * real deploy, however correct [EvidenceRepository.prune] itself was in isolation (see
 * [com.licencereclaim.google.RecordingGoogleWorkspaceClientTest]'s own pruning test, which
 * only ever called it directly). This test invokes [RetentionScheduler.pruneExpiredEvidence]
 * -- the method Spring's scheduler actually calls -- rather than [EvidenceRepository.prune]
 * itself, so it fails if the wiring (the retention window, the repository call) regresses,
 * not just the underlying SQL.
 */
class RetentionSchedulerTest(
    @Autowired val scheduler: RetentionScheduler,
    @Autowired val evidence: EvidenceRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
) : PostgresTestBase() {

    @Test
    fun `pruneExpiredEvidence removes rows past 30 days and leaves newer rows untouched`() {
        val tenant = tenants.create("C-retention", "retention.test")
        val job = jobs.create(tenant.id, 90)

        evidence.record(tenant.id, job.id, "reports", "/old", "{}", "{}", 200)
        evidence.backdate(job.id, Instant.now().minus(RetentionScheduler.RETENTION.plusDays(1)))
        evidence.record(tenant.id, job.id, "reports", "/new", "{}", "{}", 200)

        scheduler.pruneExpiredEvidence()

        val remaining = evidence.all(tenant.id, job.id)
        assertThat(remaining).hasSize(1)
        assertThat(remaining.single().endpoint).isEqualTo("/new")
    }

    @Test
    fun `pruneExpiredEvidence is a no-op when nothing is old enough`() {
        val tenant = tenants.create("C-retention-fresh", "retention-fresh.test")
        val job = jobs.create(tenant.id, 90)
        evidence.record(tenant.id, job.id, "reports", "/fresh", "{}", "{}", 200)

        scheduler.pruneExpiredEvidence()

        assertThat(evidence.all(tenant.id, job.id)).hasSize(1)
    }
}
