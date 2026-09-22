package com.licencereclaim.google

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.persistence.ScanJobRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalDate

class RecordingGoogleWorkspaceClientTest(
    @Autowired val evidence: EvidenceRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
) : PostgresTestBase() {

    @Test
    fun `every call is recorded with its parameters and response`() {
        val tenant = tenants.create("C-ev", "ev.test")
        val job = jobs.create(tenant.id, 90)
        val recording = RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id)

        recording.listUsers()
        recording.getUserUsageReport(FixtureDomain.SNAPSHOT_DATE, listOf("accounts:last_login_time"))

        val rows = evidence.all(tenant.id, job.id)
        assertThat(rows.map { it.api }).contains("directory", "reports")
        assertThat(rows.first { it.api == "reports" }.requestParams)
            .contains(FixtureDomain.SNAPSHOT_DATE.toString())
    }

    @Test
    fun `recording does not change what the caller sees`() {
        val tenant = tenants.create("C-passthru", "passthru.test")
        val job = jobs.create(tenant.id, 90)
        val recording = RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id)
        assertThat(recording.listUsers()).isEqualTo(FixtureDomain.client.listUsers())
    }

    @Test
    fun `pruning removes evidence past the retention window and nothing newer`() {
        val tenant = tenants.create("C-prune", "prune.test")
        val job = jobs.create(tenant.id, 90)
        evidence.record(tenant.id, job.id, "reports", "/x", "{}", "{}", 200)
        evidence.backdate(job.id, Instant.now().minusSeconds(31L * 24 * 3600))
        evidence.record(tenant.id, job.id, "reports", "/y", "{}", "{}", 200)

        val removed = evidence.prune(Instant.now().minusSeconds(30L * 24 * 3600))
        assertThat(removed).isEqualTo(1)
        assertThat(evidence.all(tenant.id, job.id)).hasSize(1)
    }
}
