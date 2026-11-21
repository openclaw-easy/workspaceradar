package com.licencereclaim.agent

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.AlertCenterRead
import com.licencereclaim.google.AlertListing
import com.licencereclaim.google.AlertRead
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleAlert
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanJob
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Alert center spec §5.2, rulings 923, 925, 926: what the briefing counts, from real scans with the gate on. */
@TestPropertySource(properties = ["licencereclaim.alert-center.enabled=true"])
class AlertCenterBriefingReaderTest : ApiTestBase() {
    @Autowired lateinit var reader: AlertCenterBriefingReader
    @Autowired lateinit var credentials: CredentialRepository

    private class Alerts(var listing: AlertListing) : GoogleWorkspaceClient by FixtureDomain.client {
        override fun getAlerts(start: Instant, budget: Duration): AlertListing = listing
    }

    private val earlier = Instant.now().minus(3, ChronoUnit.DAYS)

    private fun alert(id: String, at: Instant = earlier, type: String = "Suspicious activity", source: String = "Mobile device management", severity: String? = "HIGH") =
        GoogleAlert(id, type, source, at, "NOT_STARTED", severity)

    private fun tenant(tag: String): UUID {
        seedPrices()
        val t = tenants.create("C-acb-$tag", "acb-$tag.test")
        credentials.save(t.id, "admin@acb.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.ALERTS_READ)
        return t.id
    }

    private fun scan(t: UUID, client: Alerts): ScanJob = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    private fun facts(t: UUID, job: ScanJob) = reader.facts(tenants.find(t)!!, job)

    /** What this scan's audit-log read read (ruling 923), as the admin log stage leaves it. */
    private fun adminLogRead(t: UUID, j: UUID, names: Set<String>) {
        jdbc.sql("delete from admin_log_scan where scan_job_id = ?").param(j).update()
        jdbc.sql("insert into admin_log_scan (scan_job_id, tenant_id, fetched, window_end, read_events) values (?, ?, true, now(), ?::text[])")
            .params(j, t, names.toTypedArray()).update()
    }

    @Test
    fun `a first read counts the 30 days, and only what another part says on this scan is left out`() {
        val t = tenant("first")
        val client = Alerts(AlertListing(AlertRead.READ, null, listOf(
            alert("a1"), alert("a2", severity = "LOW"),
            alert("w1", type = "Leaked password", source = "Google identity"),
            alert("u1", type = "Users password changed", source = "User Changes"),
        )))
        val job = scan(t, client)
        // The fixture's admin log read none of the mapped names: nothing is left out.
        adminLogRead(t, job.id, emptySet())
        assertThat(facts(t, job)).isEqualTo(BriefingAlerts(alerts = 4, types = 3, high = 3, firstLook = true))
        adminLogRead(t, job.id, setOf("account_disabled_password_leak"))
        assertThat(facts(t, job)).describedAs("the leaked password is said under FLAGGED; the password change by no other part")
            .isEqualTo(BriefingAlerts(alerts = 3, types = 2, high = 2, firstLook = true))
    }

    @Test
    fun `ruling 925 - new is an id the previous read did not see, whatever its time, and a later quiet read says nothing`() {
        val t = tenant("ids")
        val client = Alerts(AlertListing(AlertRead.READ, null, listOf(alert("a1"))))
        scan(t, client)
        Thread.sleep(1100)
        // Created before the previous read ended, listed only now (Google's lag): still new.
        client.listing = AlertListing(AlertRead.READ, null, listOf(alert("a1"), alert("late", at = earlier.minusSeconds(3600), severity = null)))
        val second = scan(t, client)
        val f = facts(t, second)
        assertThat(f.alerts to f.high).isEqualTo(1 to 0)
        assertThat(f.firstLook).isFalse()
        assertThat(f.since).isNotNull()
        Thread.sleep(1100)
        val third = scan(t, client)
        assertThat(facts(t, third).empty).describedAs("seen before: not new again").isTrue()
    }

    @Test
    fun `after a read cut short, an unseen alert older than what it saw is not called new`() {
        val t = tenant("cut")
        val client = Alerts(AlertListing(AlertRead.PARTIAL, AlertCenterRead.PAGE_CAP, listOf(alert("n1", at = earlier)), pages = 5))
        scan(t, client)
        Thread.sleep(1100)
        client.listing = AlertListing(AlertRead.READ, null, listOf(alert("n1"), alert("older", at = earlier.minusSeconds(86_400)), alert("fresh", at = Instant.now())))
        val f = facts(t, scan(t, client))
        assertThat(f.alerts).describedAs("only 'fresh'").isEqualTo(1)
    }

    @Test
    fun `ruling 934 - after a read cut short that kept no alert, the next is a first look`() {
        val t = tenant("cut-empty")
        val client = Alerts(AlertListing(AlertRead.PARTIAL, AlertCenterRead.TRANSIENT_ERROR, emptyList(), pages = 1))
        scan(t, client)
        Thread.sleep(1100)
        client.listing = AlertListing(AlertRead.READ, null, listOf(alert("a1"), alert("a2")))
        val f = facts(t, scan(t, client))
        assertThat(f.firstLook).isTrue()
        assertThat(f.since).isNull()
        assertThat(f.alerts).isEqualTo(2)
    }

    @Test
    fun `ruling 926 - a previous read that ended before this window began is a first look, never since an old date`() {
        val t = tenant("gap")
        val client = Alerts(AlertListing(AlertRead.READ, null, listOf(alert("a1"))))
        val first = scan(t, client)
        jdbc.sql("update alert_center_scan set window_end = ?, window_start = ? where scan_job_id = ?")
            .params(Timestamp.from(Instant.now().minus(40, ChronoUnit.DAYS)), Timestamp.from(Instant.now().minus(70, ChronoUnit.DAYS)), first.id).update()
        Thread.sleep(1100)
        client.listing = AlertListing(AlertRead.READ, null, listOf(alert("a1"), alert("a2")))
        val f = facts(t, scan(t, client))
        assertThat(f.firstLook).isTrue()
        assertThat(f.since).isNull()
        assertThat(f.alerts).isEqualTo(2)
    }

    @Test
    fun `a read not available is said once, after a scan that read the alerts`() {
        val t = tenant("unread")
        val client = Alerts(AlertListing(AlertRead.READ, null, listOf(alert("a1"))))
        scan(t, client)
        client.listing = AlertListing.unavailable(AlertCenterRead.TRANSIENT_ERROR)
        Thread.sleep(1100)
        assertThat(facts(t, scan(t, client))).isEqualTo(BriefingAlerts(unreadWhole = true))
        Thread.sleep(1100)
        assertThat(facts(t, scan(t, client))).describedAs("said once, not every week").isEqualTo(BriefingAlerts.NONE)
    }
}
