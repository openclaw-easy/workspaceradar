package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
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
    @Autowired val objectMapper: ObjectMapper,
) : PostgresTestBase() {

    @Test
    fun `every call is recorded with its parameters and response`() {
        val tenant = tenants.create("C-ev", "ev.test")
        val job = jobs.create(tenant.id, 90)
        val recording = RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id, objectMapper)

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
        val recording = RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id, objectMapper)
        assertThat(recording.listUsers()).isEqualTo(FixtureDomain.client.listUsers())
    }

    @Test
    fun `evidence records dates as ISO-8601 strings a human can read`() {
        val tenant = tenants.create("C-iso", "iso.test")
        val job = jobs.create(tenant.id, 90)
        RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id, objectMapper)
            .getUserUsageReport(FixtureDomain.SNAPSHOT_DATE, listOf("accounts:last_login_time"))

        val body = evidence.all(tenant.id, job.id).single { it.api == "reports" }.responseBody
        assertThat(body).contains("\"${FixtureDomain.SNAPSHOT_DATE}\"")   // "2026-09-16"
        assertThat(body).doesNotContain("[2026,9,16]")
    }

    @Test
    fun `evidence records instants as ISO-8601 strings, not epoch numbers`() {
        val tenant = tenants.create("C-iso-user", "iso-user.test")
        val job = jobs.create(tenant.id, 90)
        RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id, objectMapper)
            .listUsers()

        val body = evidence.all(tenant.id, job.id).single { it.api == "directory" }.responseBody
        val expectedUser = FixtureDomain.client.listUsers().first { it.lastLoginTime != null }
        assertThat(body).contains("\"${expectedUser.lastLoginTime}\"")
        assertThat(body).contains("\"${expectedUser.creationTime}\"")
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
