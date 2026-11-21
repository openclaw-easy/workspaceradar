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
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Alert center spec §5.2, rulings 910, 911: what the briefing counts, from two real scans with the gate on. */
@TestPropertySource(properties = ["licencereclaim.alert-center.enabled=true"])
class AlertCenterBriefingReaderTest : ApiTestBase() {
    @Autowired lateinit var reader: AlertCenterBriefingReader
    @Autowired lateinit var credentials: CredentialRepository

    private class Alerts(var listing: AlertListing) : GoogleWorkspaceClient by FixtureDomain.client {
        override fun getAlerts(start: Instant, budget: Duration): AlertListing = listing
    }

    private fun alert(id: String, at: Instant, source: String = "Mobile device management", severity: String? = "HIGH") =
        GoogleAlert(id, "Type of $source", source, at, null, null, null, "NOT_STARTED", severity)

    @Test
    fun `a first read counts the 30 days, the next only what came after it, leaving out what another part says`() {
        seedPrices()
        val t = tenants.create("C-acb", "acb.test")
        credentials.save(t.id, "admin@acb.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.ALERTS_READ)
        val before = Instant.now().minus(3, ChronoUnit.DAYS)
        val client = Alerts(AlertListing(AlertRead.READ, null, listOf(
            alert("a1", before), alert("a2", before, severity = "LOW"),
            alert("w1", before, source = "Google identity"), alert("u1", before, source = "User Changes"),
        )))
        val first = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        val f1 = reader.facts(tenants.find(t.id)!!, first)
        assertThat(f1).isEqualTo(BriefingAlerts(alerts = 2, types = 1, high = 1, firstLook = true))

        Thread.sleep(1100)
        val fresh = Instant.now().plusSeconds(1)
        client.listing = AlertListing(AlertRead.PARTIAL, AlertCenterRead.PAGE_CAP, client.listing.alerts + alert("a3", fresh, source = "Apps outage", severity = null), pages = 5)
        val second = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        val f2 = reader.facts(tenants.find(t.id)!!, second)
        assertThat(f2.alerts to f2.high).describedAs("only a3 is new").isEqualTo(1 to 0)
        assertThat(f2.firstLook).isFalse()
        assertThat(f2.since).isNotNull()
        assertThat(f2.partial).isTrue()

        client.listing = AlertListing.unavailable(AlertCenterRead.TRANSIENT_ERROR)
        val third = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        assertThat(reader.facts(tenants.find(t.id)!!, third)).isEqualTo(BriefingAlerts(unreadWhole = true))
        val fourth = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        assertThat(reader.facts(tenants.find(t.id)!!, fourth)).describedAs("said once, not every week").isEqualTo(BriefingAlerts.NONE)
    }
}
