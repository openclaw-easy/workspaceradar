package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.RetryableGoogleException
import com.licencereclaim.google.UsageAvailability
import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * `GET /api/v1/history` and `PUT /api/v1/tenant/monitoring` (docs/FEATURES.md, Batch 4 feature
 * 2), end to end against real scans of the fixture domain.
 */
class HistoryApiTest : ApiTestBase() {

    /** The fixture domain after an admin removed the licences from two dormant Standard seats
     *  (fixture price 13.80 EUR each). They stay in the directory; only the licence is gone. */
    private val afterTwoReleased = object : GoogleWorkspaceClient by FixtureDomain.client {
        override fun listLicenceAssignments(): List<LicenceAssignment> =
            FixtureDomain.client.listLicenceAssignments().filterNot { it.userId.substringBefore("@") in setOf("bs-dormant-0", "bs-dormant-1") }
    }

    /** Every sampled usage report fails, so the scan FAILS as NO_USAGE_DATA -- after the roster
     *  already read a licence list with those two seats missing. */
    private val failingAfterRelease = object : GoogleWorkspaceClient by afterTwoReleased {
        override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport =
            // The snapshot probe is usageAvailability, which still delegates, so the date resolves.
            throw RetryableGoogleException("simulated 5xx burst for $date")
    }

    /** bs-dormant-0 archived (its Workspace licence becomes an Archived User licence, which the
     *  scan does not fetch), bs-dormant-1 has its licence removed. */
    private val afterOneArchived = object : GoogleWorkspaceClient by afterTwoReleased {
        override fun listUsers() = FixtureDomain.client.listUsers().map {
            if (it.primaryEmail.startsWith("bs-dormant-0@")) it.copy(archived = true) else it
        }
    }

    /** [base], with Google flagging the snapshot date's usage report as only partly landed. */
    private fun partialSnapshot(base: GoogleWorkspaceClient) = object : GoogleWorkspaceClient by base {
        override fun usageAvailability(date: LocalDate, parameters: List<String>) =
            base.usageAvailability(date, parameters).let {
                if (date == FixtureDomain.SNAPSHOT_DATE && it != UsageAvailability.NONE) UsageAvailability.PARTIAL else it
            }
        override fun getUserUsageReport(date: LocalDate, parameters: List<String>) =
            base.getUserUsageReport(date, parameters).let { if (date == FixtureDomain.SNAPSHOT_DATE) it.copy(incomplete = true) else it }
    }

    private fun history(tenantId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/history") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    private fun scan(tenantId: UUID, client: GoogleWorkspaceClient) =
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    @Test
    fun `a licence taken off a dormant seat between two complete scans is released, with its value`() {
        seedPrices()
        val tenant = tenants.create("C-hist-release", "hist-release.test")
        val first = scan(tenant.id, FixtureDomain.client)
        val second = scan(tenant.id, afterTwoReleased)
        assertThat(first.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(second.status).isEqualTo(ScanStatus.COMPLETE)

        val body = history(tenant.id)
        assertThat(body["finishedScanCount"].asInt()).isEqualTo(2)

        val released = body["released"]
        assertThat(released["count"].asInt()).isEqualTo(2)
        assertThat(released["monthlyValue"]["minorUnits"].asLong()).isEqualTo(2 * 1380)
        assertThat(released["monthlyValue"]["currency"].asText()).isEqualTo("EUR")
        assertThat(released["unpricedCount"].asInt()).isZero()
        // B5: the total is broken down by where each price came from, as savings are (Rule 3).
        assertThat(released["byProvenance"]["LIST_PRICE_ESTIMATE"]["minorUnits"].asLong()).isEqualTo(2 * 1380)
        assertThat(released["byProvenance"].has("ADMIN_DECLARED")).isFalse()
        assertThat(Instant.parse(released["since"].asText())).isEqualTo(first.startedAt)
        assertThat(released["items"].map { it["primaryEmail"].asText() })
            .containsExactlyInAnyOrder("bs-dormant-0@fixture.example", "bs-dormant-1@fixture.example")
        released["items"].forEach {
            assertThat(it["provenance"].asText()).isEqualTo("LIST_PRICE_ESTIMATE")
            assertThat(Instant.parse(it["releasedBy"].asText())).isEqualTo(second.startedAt)
            // Google's product name travels with the SKU id (FixtureDomain names each SKU by its id).
            assertThat(it["skuName"].asText()).isEqualTo(it["skuId"].asText())
        }

        val change = body["latestChange"]
        assertThat(change["fromJobId"].asText()).isEqualTo(first.id.toString())
        assertThat(change["toJobId"].asText()).isEqualTo(second.id.toString())
        assertThat(change["released"]).hasSize(2)
        assertThat(change["thresholdChanged"].asBoolean()).isFalse()
        // Same domain, same day: nobody's activity moved.
        assertThat(change["becameDormant"]).isEmpty()
        assertThat(change["returnedToActivity"]).isEmpty()
    }

    @Test
    fun `a dormant seat archived between two scans is not booked as released`() {
        seedPrices()
        val tenant = tenants.create("C-hist-archived", "hist-archived.test")
        scan(tenant.id, FixtureDomain.client)
        assertThat(scan(tenant.id, afterOneArchived).status).isEqualTo(ScanStatus.COMPLETE)

        val released = history(tenant.id)["released"]
        assertThat(released["items"].map { it["primaryEmail"].asText() }).containsExactly("bs-dormant-1@fixture.example")
        assertThat(released["monthlyValue"]["minorUnits"].asLong()).isEqualTo(1380)
    }

    /** "Savings banked": the releases as money saved, qualified by the declared plan. */
    @Test
    fun `released licences are banked from today on a flexible plan`() {
        seedPrices(alsoFlexible = true)
        val tenant = tenants.create("C-hist-banked-flex", "hist-banked-flex.test")
        tenants.updatePlan(tenant.id, com.licencereclaim.savings.PlanType.FLEXIBLE, null)
        scan(tenant.id, FixtureDomain.client)
        val second = scan(tenant.id, afterTwoReleased)

        val banked = history(tenant.id)["released"]["banked"]
        assertThat(banked["realisation"].asText()).isEqualTo("NOW")
        assertThat(banked["monthlyValue"]["minorUnits"].asLong()).isEqualTo(2 * 1380)
        // Released today, so nothing has accrued yet -- a real zero, not "unknown".
        assertThat(banked["accruedToDate"]["minorUnits"].asLong()).isZero()
        assertThat(LocalDate.parse(banked["countingFrom"].asText()))
            .isEqualTo(second.startedAt!!.atZone(java.time.ZoneId.of("Europe/Berlin")).toLocalDate())
        assertThat(banked["nextEffectiveOn"].isNull).isTrue()
    }

    @Test
    fun `on an annual plan released licences wait for the renewal and claim nothing before it`() {
        seedPrices()
        val tenant = tenants.create("C-hist-banked-annual", "hist-banked-annual.test")
        val renewal = LocalDate.now().plusMonths(5)
        tenants.updatePlan(tenant.id, com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT, renewal)
        scan(tenant.id, FixtureDomain.client)
        scan(tenant.id, afterTwoReleased)

        val banked = history(tenant.id)["released"]["banked"]
        assertThat(banked["realisation"].asText()).isEqualTo("AT_RENEWAL")
        assertThat(banked["monthlyValue"]["minorUnits"].asLong()).isEqualTo(2 * 1380)
        assertThat(banked["accruedToDate"]["minorUnits"].asLong()).isZero()
        assertThat(banked["countingFrom"].isNull).isTrue()
        assertThat(LocalDate.parse(banked["nextEffectiveOn"].asText())).isEqualTo(renewal)
    }

    @Test
    fun `with no plan declared the monthly value shows but no amount is claimed as banked`() {
        seedPrices()
        val tenant = tenants.create("C-hist-banked-unknown", "hist-banked-unknown.test")
        scan(tenant.id, FixtureDomain.client)
        scan(tenant.id, afterTwoReleased)

        val banked = history(tenant.id)["released"]["banked"]
        assertThat(banked["realisation"].asText()).isEqualTo("DEPENDS_ON_PLAN")
        assertThat(banked["monthlyValue"]["minorUnits"].asLong()).isEqualTo(2 * 1380)
        assertThat(banked["accruedToDate"].isNull).describedAs("no figure, not zero").isTrue()
    }

    @Test
    fun `a failed scan never produces a change, even when its roster already saw the licences go`() {
        seedPrices()
        val tenant = tenants.create("C-hist-failed", "hist-failed.test")
        scan(tenant.id, FixtureDomain.client)
        val failed = scan(tenant.id, failingAfterRelease)
        // Guard the guard: the second scan really failed, and really got as far as the roster.
        assertThat(failed.status).isEqualTo(ScanStatus.FAILED)

        val body = history(tenant.id)
        assertThat(body["finishedScanCount"].asInt()).isEqualTo(1)
        assertThat(body["latestChange"].isNull).isTrue()
        assertThat(body["released"]["count"].asInt()).isZero()
        assertThat(body["released"]["monthlyValue"].isNull).describedAs("no figure, not zero").isTrue()
        // The failure is still listed, honestly, in the scan history.
        assertThat(body["scans"].map { it["status"].asText() }).containsExactly("FAILED", "COMPLETE")
    }

    @Test
    fun `a complete scan after a failed one is compared with the last complete scan, not the failure`() {
        seedPrices()
        val tenant = tenants.create("C-hist-skip", "hist-skip.test")
        val first = scan(tenant.id, FixtureDomain.client)
        scan(tenant.id, failingAfterRelease)
        val third = scan(tenant.id, afterTwoReleased)

        val body = history(tenant.id)
        assertThat(body["latestChange"]["fromJobId"].asText()).isEqualTo(first.id.toString())
        assertThat(body["latestChange"]["toJobId"].asText()).isEqualTo(third.id.toString())
        assertThat(body["released"]["count"].asInt()).isEqualTo(2)
    }

    @Test
    fun `the latest change is between the two newest scans, while releases accumulate from the first`() {
        seedPrices()
        val tenant = tenants.create("C-hist-three", "hist-three.test")
        scan(tenant.id, FixtureDomain.client)
        val second = scan(tenant.id, afterTwoReleased)
        val third = scan(tenant.id, afterTwoReleased)

        val body = history(tenant.id)
        assertThat(body["finishedScanCount"].asInt()).isEqualTo(3)
        assertThat(body["latestChange"]["fromJobId"].asText()).isEqualTo(second.id.toString())
        assertThat(body["latestChange"]["toJobId"].asText()).isEqualTo(third.id.toString())
        // Nothing changed between the last two scans...
        assertThat(body["latestChange"]["released"]).isEmpty()
        // ...but the two releases before them still count, once each.
        assertThat(body["released"]["count"].asInt()).isEqualTo(2)
    }

    /** The count describes the newest COMPLETE scan: not the first scan, which had no licence
     *  old enough yet, and not a later failed one, whose results were deleted. */
    @Test
    fun `the never-used count comes from the latest complete scan, across several scans`() {
        val tenant = tenants.create("C-hist-never-used", "hist-never-used.test")
        val first = scan(tenant.id, FixtureDomain.client)
        jobs.backdateStartedAt(first.id, Instant.now().minus(Duration.ofDays(31)))
        val second = scan(tenant.id, FixtureDomain.client)
        assertThat(results.neverUsedSeatIds(tenant.id, first.id)).describedAs("guard: the first scan flags none").isEmpty()
        assertThat(results.neverUsedSeatIds(tenant.id, second.id)).describedAs("guard: the second flags the new hires").hasSize(3)
        assertThat(history(tenant.id)["neverUsedLicenceCount"].asInt()).isEqualTo(3)

        val failed = scan(tenant.id, failingAfterRelease)
        assertThat(failed.status).describedAs("guard").isEqualTo(ScanStatus.FAILED)
        val body = history(tenant.id)
        assertThat(body["scans"].first()["jobId"].asText()).describedAs("guard: the failure is the newest scan").isEqualTo(failed.id.toString())
        assertThat(body["neverUsedLicenceCount"].asInt()).isEqualTo(3)
    }

    /**
     * 2026-10-13: a domain whose Gmail data stayed partial would never have had a history. A
     * PARTIAL scan is now compared: its releases count (the licence list is complete either way),
     * and no seat it judged on incomplete evidence makes a dormancy transition.
     */
    @Test
    fun `a partial scan is compared, its releases count, and its incomplete verdicts make no transition`() {
        seedPrices()
        val tenant = tenants.create("C-hist-partial", "hist-partial.test")
        val first = scan(tenant.id, FixtureDomain.client)
        val second = scan(tenant.id, partialSnapshot(afterTwoReleased))
        assertThat(second.status).describedAs("guard").isEqualTo(ScanStatus.PARTIAL)

        val body = history(tenant.id)
        assertThat(body["finishedScanCount"].asInt()).isEqualTo(2)
        assertThat(body["latestChange"]["fromJobId"].asText()).isEqualTo(first.id.toString())
        assertThat(body["latestChange"]["toJobId"].asText()).isEqualTo(second.id.toString())
        assertThat(body["latestChange"]["released"]).hasSize(2)
        assertThat(body["released"]["monthlyValue"]["minorUnits"].asLong()).isEqualTo(2 * 1380)
        // Every seat active at the partial scan was judged on incomplete evidence (DEGRADED), and every
        // idle-looking one is UNKNOWN there: neither side of a transition.
        assertThat(body["latestChange"]["becameDormant"]).isEmpty()
        assertThat(body["latestChange"]["returnedToActivity"]).isEmpty()
    }

    /** A licence with no activity at all on a partly landed report may be activity not yet published. */
    @Test
    fun `a partial scan flags no never-used licence, and the next complete one does`() {
        val tenant = tenants.create("C-hist-never-used-partial", "hist-never-used-partial.test")
        val first = scan(tenant.id, FixtureDomain.client)
        jobs.backdateStartedAt(first.id, Instant.now().minus(Duration.ofDays(31)))
        val partial = scan(tenant.id, partialSnapshot(FixtureDomain.client))
        assertThat(partial.status).describedAs("guard").isEqualTo(ScanStatus.PARTIAL)
        assertThat(results.neverUsedSeatIds(tenant.id, partial.id)).isEmpty()
        assertThat(history(tenant.id)["neverUsedLicenceCount"].asInt()).isZero()

        val complete = scan(tenant.id, FixtureDomain.client)
        assertThat(results.neverUsedSeatIds(tenant.id, complete.id)).hasSize(3)
        assertThat(history(tenant.id)["neverUsedLicenceCount"].asInt()).isEqualTo(3)
    }

    @Test
    fun `with one scan there is no change set and nothing released yet`() {
        val (tenantId, jobId) = runFixtureScan("hist-single")
        val body = history(tenantId)
        assertThat(body["finishedScanCount"].asInt()).isEqualTo(1)
        assertThat(body["latestChange"].isNull).isTrue()
        assertThat(body["released"]["count"].asInt()).isZero()
        assertThat(body["scans"].single()["jobId"].asText()).isEqualTo(jobId.toString())
        assertThat(body["scans"].single()["trigger"].asText()).isEqualTo("MANUAL")
        assertThat(body["neverUsedLicenceCount"].asInt()).isZero()
    }

    @Test
    fun `monitoring is on by default, names the next rescan, and the admin can turn it off`() {
        val (tenantId, jobId) = runFixtureScan("hist-toggle")
        val started = jobs.find(tenantId, jobId)!!.startedAt!!

        val on = history(tenantId)
        assertThat(on["monitoringEnabled"].asBoolean()).isTrue()
        assertThat(on["intervalDays"].asLong()).isEqualTo(7)
        assertThat(Instant.parse(on["nextScanDueAfter"].asText())).isEqualTo(started.plus(Duration.ofDays(7)))

        mockMvc.put("/api/v1/tenant/monitoring") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": false}"""
        }.andExpect { status { isNoContent() } }

        val off = history(tenantId)
        assertThat(off["monitoringEnabled"].asBoolean()).isFalse()
        assertThat(off["nextScanDueAfter"].isNull).isTrue()
        assertThat(tenants.find(tenantId)!!.monitoringEnabled).isFalse()
    }

    @Test
    fun `history is tenant-scoped, and both endpoints need a session`() {
        seedPrices()
        val tenant = tenants.create("C-hist-a", "hist-a.test")
        scan(tenant.id, FixtureDomain.client)
        scan(tenant.id, afterTwoReleased)
        val other = tenants.create("C-hist-b", "hist-b.test")

        val body = history(other.id)
        assertThat(body["scans"]).isEmpty()
        assertThat(body["released"]["count"].asInt()).isZero()

        mockMvc.get("/api/v1/history").andExpect { status { isUnauthorized() } }
        mockMvc.put("/api/v1/tenant/monitoring") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": false}"""
        }.andExpect { status { isUnauthorized() } }
        assertThat(tenants.find(tenant.id)!!.monitoringEnabled).isTrue()
    }

    // ---- Spec 2026-11-19 §1: a verdict moved by the measure, end to end through HistoryService ----

    /** Two seats with Standard licences. `u-imap` reads mail only in a mail app (its last web interaction is long gone);
     *  `u-back` uses Drive, long ago when [backInUse] is false, last week when it is true. [refuseMailApps]: Google
     *  refuses the mail-app parameter names, so the scan drops them (spec §1). */
    private fun mailAppDomain(refuseMailApps: Boolean, backInUse: Boolean): FakeGoogleWorkspaceClient {
        val since = Instant.parse("2020-01-01T00:00:00Z")
        val users = listOf(
            GoogleUser("u-imap", "imap@hist-mailapp.test", false, false, "/", since, null),
            GoogleUser("u-back", "back@hist-mailapp.test", false, false, "/", since, null),
        )
        val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, "Business Standard") }
        val rows = listOf(
            UsageReportRow("u-imap", mapOf("gmail:timestamp_last_interaction" to "2026-04-01T08:00:00Z", "gmail:timestamp_last_imap" to "2026-09-10T08:00:00Z")),
            UsageReportRow("u-back", mapOf("drive:timestamp_last_active_usage" to if (backInUse) "2026-09-11T08:00:00Z" else "2026-04-01T08:00:00Z")),
        )
        return FakeGoogleWorkspaceClient(
            users, licences, FixtureDomain.sampleDates.associateWith { rows },
            rejectedParameters = if (refuseMailApps) ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS.toSet() else emptySet(),
        )
    }

    private fun emails(change: JsonNode, field: String) = change[field].map { it["primaryEmail"].asText() }

    @Test
    fun `a seat counted as active once mail apps are read is said apart, once, and losing them again is not it going idle`() {
        seedPrices()
        val tenant = tenants.create("C-hist-mailapp", "hist-mailapp.test")

        val refused = scan(tenant.id, mailAppDomain(refuseMailApps = true, backInUse = false))
        assertThat(jobs.find(tenant.id, refused.id)!!.optionalSignalsDropped).describedAs("guard: the keys were dropped").isTrue()
        val read = scan(tenant.id, mailAppDomain(refuseMailApps = false, backInUse = true))
        assertThat(jobs.find(tenant.id, read.id)!!.let { it.optionalSignalsDropped to it.signalSetChanged })
            .describedAs("guard: the second scan read them, a change of signal set").isEqualTo(false to true)

        // u-imap moved only because the scan now reads IMAP; u-back came back to Drive.
        val gained = history(tenant.id)["latestChange"]
        assertThat(gained["toJobId"].asText()).isEqualTo(read.id.toString())
        assertThat(emails(gained, "nowCountedActive")).containsExactly("imap@hist-mailapp.test")
        assertThat(emails(gained, "returnedToActivity")).containsExactly("back@hist-mailapp.test")
        assertThat(emails(gained, "becameDormant")).isEmpty()

        // The next scan reads the same set: nothing to say about either seat.
        scan(tenant.id, mailAppDomain(refuseMailApps = false, backInUse = true))
        val steady = history(tenant.id)["latestChange"]
        assertThat(emails(steady, "nowCountedActive")).isEmpty()
        assertThat(emails(steady, "returnedToActivity")).isEmpty()

        // Google refuses the names again and u-back leaves Drive: only u-back went idle. This reads the earlier scan's
        // mail-app-only set, so HistoryService must load it for the second-to-last scan, not only the last.
        scan(tenant.id, mailAppDomain(refuseMailApps = true, backInUse = false))
        val lost = history(tenant.id)["latestChange"]
        assertThat(emails(lost, "becameDormant")).containsExactly("back@hist-mailapp.test")
        assertThat(emails(lost, "nowCountedActive")).isEmpty()
    }

    @Test
    fun `a scan from before the mail-app signals counts as not having read them`() {
        seedPrices()
        val tenant = tenants.create("C-hist-mailapp-old", "hist-mailapp-old.test")
        val old = scan(tenant.id, mailAppDomain(refuseMailApps = true, backInUse = false))
        // As V40 left every earlier scan: no record of the set it read (ruling 165).
        jdbc.sql("update scan_job set optional_signals_dropped = null where id = ?").param(old.id).update()
        scan(tenant.id, mailAppDomain(refuseMailApps = false, backInUse = true))

        val change = history(tenant.id)["latestChange"]
        assertThat(emails(change, "nowCountedActive")).containsExactly("imap@hist-mailapp.test")
        assertThat(emails(change, "returnedToActivity")).containsExactly("back@hist-mailapp.test")
    }
}
