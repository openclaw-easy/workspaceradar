package com.licencereclaim.persistence

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** [ScanResultRepository.mailAppOnlyActiveSeats] over a real scan (spec 2026-11-19 §1). Its own class, over [ApiTestBase]
 *  for its orchestrator and prices: `ScanResultRepositoryTest` takes the same names by constructor (T4 ruling). */
class MailAppOnlySeatsTest : ApiTestBase() {

    @Test
    fun `a seat active only through a mail app is found, one with any other use in the window is not`() {
        seedPrices()
        val tenant = tenants.create("C-mailapp-only", "mailapp-only.test")
        val users = listOf(
            GoogleUser("u-imap", "imap@mailapp-only.test", false, false, "/", java.time.Instant.parse("2020-01-01T00:00:00Z"), null),
            GoogleUser("u-both", "both@mailapp-only.test", false, false, "/", java.time.Instant.parse("2020-01-01T00:00:00Z"), null),
        )
        val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, "Business Standard") }
        val snapshot = FixtureDomain.SNAPSHOT_DATE
        val usage = FixtureDomain.sampleDates.associateWith { date ->
            if (date != snapshot) users.map { UsageReportRow(it.id, mapOf("accounts:last_login_time" to null)) }
            else listOf(
                UsageReportRow("u-imap", mapOf("gmail:timestamp_last_imap" to "2026-09-10T08:00:00Z")),
                UsageReportRow("u-both", mapOf("gmail:timestamp_last_imap" to "2026-09-10T08:00:00Z", "drive:timestamp_last_active_usage" to "2026-09-11T08:00:00Z")),
            )
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)
        assertThat(results.mailAppOnlyActiveSeats(tenant.id, job.id)).containsExactly(ReclamationCalculator.seatIdFor(tenant.id, "u-imap"))
    }

    // ---- Fix round: the two exclusions the query's KDoc promises, and the passive signal ----

    private val longAgo = Instant.parse("2020-01-01T00:00:00Z")

    /** One scan of [users], each with [snapshotRow]'s parameters on the snapshot date and an empty row on every other sampled date. */
    private fun scanOf(tag: String, users: List<GoogleUser>, snapshotRow: (GoogleUser) -> Map<String, String?>): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-mailapp-$tag", "mailapp-$tag.test")
        val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, "Business Standard") }
        val usage = FixtureDomain.sampleDates.associateWith { date ->
            users.map { u ->
                if (date == FixtureDomain.SNAPSHOT_DATE) UsageReportRow(u.id, snapshotRow(u))
                else UsageReportRow(u.id, mapOf("accounts:last_login_time" to null))
            }
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun stateOf(tenantId: UUID, jobId: UUID, googleId: String): Pair<String, String?> =
        jdbc.sql("select state, determining_signal from dormancy_verdict where tenant_id = ? and scan_job_id = ? and seat_id = ?")
            .params(tenantId, jobId, ReclamationCalculator.seatIdFor(tenantId, googleId))
            .query { rs, _ -> rs.getString("state") to rs.getString("determining_signal") }.single()

    @Test
    fun `a seat ACTIVE because it is newer than the window is not one, even with a mail-app signal`() {
        val users = listOf(
            // Created ten days before the snapshot: inside the 90-day window, so its age decides it.
            GoogleUser("u-new", "new@mailapp-new.test", false, false, "/", FixtureDomain.SNAPSHOT_DATE.minusDays(10).atStartOfDay(java.time.ZoneOffset.UTC).toInstant(), null),
            GoogleUser("u-old", "old@mailapp-new.test", false, false, "/", longAgo, null),
        )
        val (tenant, job) = scanOf("new", users) { mapOf("gmail:timestamp_last_imap" to "2026-09-10T08:00:00Z") }
        assertThat(stateOf(tenant, job, "u-new")).describedAs("guard: judged by its age").isEqualTo("ACTIVE" to "accounts:creation_time")
        assertThat(results.mailAppOnlyActiveSeats(tenant, job)).containsExactly(ReclamationCalculator.seatIdFor(tenant, "u-old"))
    }

    @Test
    fun `mail arriving is not other use, and alone it is not use at all`() {
        val users = listOf(
            GoogleUser("u-imap-received", "imap-received@mailapp-passive.test", false, false, "/", longAgo, null),
            GoogleUser("u-received", "received@mailapp-passive.test", false, false, "/", longAgo, null),
        )
        val (tenant, job) = scanOf("passive", users) { u ->
            if (u.id == "u-imap-received") mapOf("gmail:timestamp_last_imap" to "2026-09-10T08:00:00Z", "gmail:num_emails_received" to "12")
            else mapOf("gmail:num_emails_received" to "12")
        }
        assertThat(stateOf(tenant, job, "u-received").first).describedAs("guard: received mail alone is not use").isEqualTo(DormancyState.DORMANT.name)
        val activity = jdbc.sql("select count(*) from seat_activity where scan_job_id = ? and signal_key = 'gmail:num_emails_received' and last_active_at is not null")
            .param(job).query(Int::class.java).single()
        assertThat(activity).describedAs("guard: the passive signal is stored inside the window").isEqualTo(2)
        assertThat(results.mailAppOnlyActiveSeats(tenant, job)).containsExactly(ReclamationCalculator.seatIdFor(tenant, "u-imap-received"))
    }
}
