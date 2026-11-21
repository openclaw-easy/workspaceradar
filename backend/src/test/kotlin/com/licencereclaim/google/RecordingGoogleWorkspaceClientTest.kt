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

    @Test
    fun `a one-user report is recorded under that user, holding that user's row and nobody else's`() {
        val tenant = tenants.create("C-rec-one", "rec-one.test")
        val job = jobs.create(tenant.id, 90)
        val date = LocalDate.of(2026, 9, 16)
        val quota = listOf("accounts:used_quota_in_mb")
        // A client that answers wrongly: the record and the caller still get only the one asked about.
        val talkative = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getSingleUserUsageReport(date: LocalDate, parameters: List<String>, userId: String) = UsageReport(
                date, listOf(UsageReportRow("one", mapOf("accounts:used_quota_in_mb" to "2048")), UsageReportRow("other", mapOf("accounts:used_quota_in_mb" to "7777"))),
            )

            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport = error("the all-users report must not be asked")
        }
        var beats = 0
        val recording = RecordingGoogleWorkspaceClient(talkative, evidence, tenant.id, job.id, objectMapper) { beats++ }

        val report = recording.getSingleUserUsageReport(date, quota, "one")

        assertThat(report.rows.map { it.userId }).containsExactly("one")
        val row = evidence.all(tenant.id, job.id).single()
        assertThat(row.requestParams).contains("\"userId\"").contains("one").contains("accounts:used_quota_in_mb")
        assertThat(row.responseBody).contains("2048").doesNotContain("7777").doesNotContain("other")
        assertThat(beats).describedAs("the heartbeat runs, so a reaped job stops here").isEqualTo(1)
    }

    @Test
    fun `the admin log read is delegated, not answered by the interface default, and recorded once`() {
        val at = java.time.Instant.parse("2026-11-01T09:30:00Z")
        val event = AdminLogEvent("$at|q|SUSPEND_USER|0", "SUSPEND_USER", AdminLogGroup.ACCOUNTS, at, "admin@x.test", "USER", "a@x.test", null, null)
        val fake = FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap(), adminLog = AdminLogListing.allRead(listOf(event)))
        val since = AdminLogGroup.entries.associateWith { at.minus(it.window) }
        val tenant = tenants.create("C-ev-adminlog", "ev-adminlog.test")
        val job = jobs.create(tenant.id, 90)
        val recording = RecordingGoogleWorkspaceClient(fake, evidence, tenant.id, job.id, objectMapper)

        val listing = recording.getAdminLogEvents(since)

        assertThat(listing.events).containsExactly(event)
        assertThat(evidence.all(tenant.id, job.id).filter { it.endpoint == "activities.list admin" }).hasSize(1)
    }

    @Test
    fun `the Drive read is recorded as codes and counts, never an event's addresses, file or owner`() {
        val tenant = tenants.create("C-ev-drive", "ev-drive.test")
        val job = jobs.create(tenant.id, 90)
        val event = DriveEvent(
            "k", DriveLogEvents.USER_ACCESS, Instant.parse("2026-11-20T10:00:00Z"), "bob@ev-drive.test", "USER", "f1", "document",
            "bob@ev-drive.test", false, mapOf("target_user" to "secret.person@partner.example"),
        )
        val fake = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getDriveSharingEvents(start: Instant, budget: java.time.Duration, probeEmails: (Set<String>) -> List<String>, ownDomains: Set<String>) =
                DriveSharingListing(listOf(event), DriveLogEvents.NAMES.associateWith { DriveNameRead.READ }, emptyMap(), null,
                    mapOf("probe.person@ev-drive.test" to ProbeResult(true, true, null)))
        }
        val listing = RecordingGoogleWorkspaceClient(fake, evidence, tenant.id, job.id, objectMapper)
            .getDriveSharingEvents(Instant.parse("2026-10-21T00:00:00Z"), DriveSharingRead.BUDGET, { emptyList() }, setOf("ev-drive.test"))
        assertThat(listing.events).containsExactly(event)
        val row = evidence.all(tenant.id, job.id).single()
        assertThat(row.endpoint).isEqualTo("activities.list drive")
        assertThat(row.responseBody).contains("change_user_access").doesNotContain("secret.person", "partner.example", "bob@", "probe.person", "f1")
    }
}
