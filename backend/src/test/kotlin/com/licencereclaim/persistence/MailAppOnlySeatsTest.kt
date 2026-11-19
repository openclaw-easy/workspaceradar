package com.licencereclaim.persistence

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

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
}
