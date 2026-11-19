package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.api.dto.ScanCreateRequestDto
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.RosterStage
import com.licencereclaim.scan.ScanOrchestrator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** `GET /api/v1/seats/{id}/signals`: the per-report-date signal trail, and the never-fetched vs fetched-but-silent distinction. Shared setup and helpers: [ApiTestBase]. */
class SignalsApiTest : ApiTestBase() {

    @Test
    fun `the signals endpoint returns this seat's own activity signals`() {
        val (tenantId, jobId) = runFixtureScan("signals")
        val dormantSeatId = seatIdByEmailPrefix(tenantId, "bs-dormant-")

        val result = mockMvc.get("/api/v1/seats/$dormantSeatId/signals") { signedIn(tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.jobId") { value(jobId.toString()) }
                jsonPath("$.state") { value("DORMANT") }
                jsonPath("$.sampledDates") { isNotEmpty() }
            }.andReturn()

        val sampledDates = objectMapper.readTree(result.response.contentAsString)["sampledDates"].toList()
        val fetchedDate = sampledDates.first { it["fetched"].asBoolean() }
        val fetchedSignals = fetchedDate["signals"].toList()
        assertThat(fetchedSignals).isNotEmpty()
        assertThat(fetchedSignals[0]["signalKey"].asText()).isNotBlank()
    }

    @Test
    fun `the signals endpoint's why names the app and carries the per-app detail`() {
        val (tenantId, _) = runFixtureScan("signals-why")
        val dormantSeatId = seatIdByEmailPrefix(tenantId, "bs-dormant-")

        val result = mockMvc.get("/api/v1/seats/$dormantSeatId/signals") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn()

        val why = objectMapper.readTree(result.response.contentAsString)["why"].asText()
        assertThat(why).matches("^(No activity since|No recorded activity).*")
        assertThat(why).contains("Last used: ")
    }

    /**
     * 2026-10-10 audit: a leaver's mailbox keeps receiving mail. That count is kept as evidence
     * (it is in the trail) but is not use: the seat stays DORMANT and the why does not say
     * "Gmail" was last used the day a newsletter arrived.
     */
    @Test
    fun `mail received by a dormant seat is in the trail but neither revives it nor reads as Gmail use`() {
        val dormantIds = FixtureDomain.client.listUsers().filter { it.primaryEmail.startsWith("bs-dormant-") }.mapTo(HashSet()) { it.id }
        val client = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): com.licencereclaim.google.UsageReport {
                val base = FixtureDomain.client.getUserUsageReport(date, parameters)
                return base.copy(rows = base.rows.map { row ->
                    if (row.userId in dormantIds) row.copy(parameters = row.parameters + ("gmail:num_emails_received" to "12")) else row
                })
            }
        }
        seedPrices()
        val tenant = tenants.create("C-signals-received", "signals-received.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        val seatId = seatIdByEmailPrefix(tenant.id, "bs-dormant-")

        val body = objectMapper.readTree(
            mockMvc.get("/api/v1/seats/$seatId/signals") { signedIn(tenant.id) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )

        assertThat(body["state"].asText()).isEqualTo("DORMANT")
        val received = body["sampledDates"].flatMap { it["signals"] }.filter { it["signalKey"].asText() == "gmail:num_emails_received" }
        assertThat(received).describedAs("kept as evidence").isNotEmpty()
        // The fixture's own (silent) Gmail signals still read "never"; received mail adds no date.
        assertThat(body["why"].asText()).contains("Gmail never")
        // Removing the licence would stop that mail arriving: the admin is told before deciding.
        assertThat(body["why"].asText()).contains("Mail still arrives at this address")
    }

    /** B4: the drawer must show the scan the table row came from, not whichever finished last. */
    @Test
    fun `signals and evidence pin to the job the caller names, even after a newer scan`() {
        val (tenantId, firstJob) = runFixtureScan("signals-pinned")
        val secondJob = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
        val seatId = seatIdByEmailPrefix(tenantId, "bs-dormant-")

        mockMvc.get("/api/v1/seats/$seatId/signals?jobId=$firstJob") { signedIn(tenantId) }
            .andExpect { status { isOk() }; jsonPath("$.jobId") { value(firstJob.toString()) } }
        mockMvc.get("/api/v1/seats/$seatId/evidence?jobId=$firstJob") { signedIn(tenantId) }
            .andExpect { status { isOk() }; jsonPath("$.jobId") { value(firstJob.toString()) } }
        // Without one, the latest job, as before.
        mockMvc.get("/api/v1/seats/$seatId/signals") { signedIn(tenantId) }
            .andExpect { jsonPath("$.jobId") { value(secondJob.toString()) } }
    }

    @Test
    fun `a named job from another tenant, or one that never judged the seat, is a 404`() {
        val (tenantId, _) = runFixtureScan("signals-pinned-a")
        val (_, otherJob) = runFixtureScan("signals-pinned-b")
        val seatId = seatIdByEmailPrefix(tenantId, "bs-dormant-")

        mockMvc.get("/api/v1/seats/$seatId/signals?jobId=$otherJob") { signedIn(tenantId) }
            .andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/seats/$seatId/evidence?jobId=$otherJob") { signedIn(tenantId) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `tenant B gets 404 for tenant A's seat signals`() {
        val (tenantId, _) = runFixtureScan("signals-cross-a")
        val seatId = seatIdByEmailPrefix(tenantId, "bs-dormant-")
        val tenantB = tenants.create("C-signals-cross-b", "signals-cross-b.test")

        mockMvc.get("/api/v1/seats/$seatId/signals") { signedIn(tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `signals for an unknown seat id is 404`() {
        val tenant = tenants.create("C-signals-unknown", "signals-unknown.test")
        mockMvc.get("/api/v1/seats/${UUID.randomUUID()}/signals") { signedIn(tenant.id) }
            .andExpect { status { isNotFound() } }
    }

    /**
     * The deliberate other half of the asymmetry above: [SeatController.signalsForSeat] 404s
     * outright for the identical "seat exists, never scanned" case, because
     * [com.licencereclaim.api.dto.SeatSignalsDto.jobId] is not nullable -- there is no verdict
     * to describe without a job, so there is no empty-but-valid body this endpoint could
     * return instead. Same seat-construction helper as the evidence test above; only the
     * expected status differs, which is the entire point of asserting both.
     */
    @Test
    fun `signals for a seat that exists but has never been scanned is 404, unlike the evidence endpoint`() {
        val tenant = tenants.create("C-signals-no-scan", "signals-no-scan.test")
        val seatId = seatWithNoScanHistory(tenant.id)

        mockMvc.get("/api/v1/seats/$seatId/signals") { signedIn(tenant.id) }
            .andExpect { status { isNotFound() } }
    }

    /**
     * The point of the whole endpoint: a date the pipeline sampled but never actually fetched
     * must never be mistaken for a fetched date that simply showed no interaction. The two
     * cases are different SHAPES on the wire (empty `signals` vs. a populated one), not
     * different values of one flag -- see [com.licencereclaim.api.dto.SampledDateDto]'s KDoc.
     * Built the same way [ScanOrchestratorTest][com.licencereclaim.scan.ScanOrchestratorTest]'s
     * and this file's own PARTIAL tests are -- a [FakeGoogleWorkspaceClient] whose
     * `availableDates` drops one sample date, so every seat's report for that date comes back
     * empty rather than missing outright.
     *
     * Targets a `bp-dormant-*` seat rather than `bs-dormant-*`: FixtureDomain gives Business
     * Plus dormant seats no `accounts:last_login_time` or `gmail:timestamp_last_interaction`
     * value at all (both null), so every *fetched* date for this seat is genuinely "report
     * covered the seat, showed nothing" -- the exact case that must stay visually distinct
     * from "never fetched". A `bs-dormant-*` seat's `accounts:last_login_time` carries a real
     * (if stale) timestamp on every fetched date, which would not exercise that distinction.
     *
     * Task 19 fix round 2: this test's assertions are unchanged, but what they now verify
     * changed underneath them -- `fetched` comes from `scan_job.fetched_dates`, persisted by
     * [ScanOrchestrator][com.licencereclaim.scan.ScanOrchestrator] from the same
     * [com.licencereclaim.scan.ReclamationResult] this PARTIAL run produces, not re-derived
     * from [com.licencereclaim.scan.ReclamationCalculator.sampleDates] or inferred from
     * `seat_activity` row presence.
     */
    @Test
    fun `a sampled-but-unfetched date carries an empty signals list, not a fetched date with no activity`() {
        seedPrices()
        val tenant = tenants.create("C-signals-partial", "signals-partial.test")

        val fullParameters = ActivitySignalMapper().parameterNames()
        val usageByDate = FixtureDomain.sampleDates.associateWith { date ->
            FixtureDomain.client.getUserUsageReport(date, fullParameters).rows
        }
        val missingDate = FixtureDomain.sampleDates[2]
        val available = FixtureDomain.sampleDates.toSet() - missingDate
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate, availableDates = available,
        )

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, degraded, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)

        val dormantSeatId = seatIdByEmailPrefix(tenant.id, "bp-dormant-")

        val result = mockMvc.get("/api/v1/seats/$dormantSeatId/signals") { signedIn(tenant.id) }
            .andExpect { status { isOk() } }
            .andReturn()

        val sampledDates = objectMapper.readTree(result.response.contentAsString)["sampledDates"].toList()

        // Oldest-to-newest ordering, asserted directly rather than assumed.
        val reportDates = sampledDates.map { LocalDate.parse(it["reportDate"].asText()) }
        assertThat(reportDates).isSorted()
        assertThat(reportDates).contains(missingDate)

        val unfetched = sampledDates.single { !it["fetched"].asBoolean() }
        assertThat(unfetched["reportDate"].asText()).isEqualTo(missingDate.toString())
        assertThat(unfetched["signals"].toList()).isEmpty()

        val fetchedNoActivity = sampledDates.first { it["fetched"].asBoolean() }
        val fetchedSignals = fetchedNoActivity["signals"].toList()
        assertThat(fetchedSignals).isNotEmpty()
        assertThat(fetchedSignals).allSatisfy { assertThat(it["lastActiveAt"].isNull).isTrue() }

        // Guards against a sentinel signalKey ever standing in for "nothing was fetched" --
        // every key anywhere in the response must be a real Reports API parameter name.
        val realSignalKeys = ActivitySignalMapper.DEFAULT_SIGNALS.map { it.key }
        val allSignalKeys = sampledDates.flatMap { it["signals"].toList() }.map { it["signalKey"].asText() }
        assertThat(allSignalKeys).isNotEmpty()
        assertThat(allSignalKeys).allMatch { it in realSignalKeys }
    }

    /** Live scan, 2026-10-13: a partly landed snapshot is shown as fetched-but-partial, and a
     *  seat that looked idle on it is explained as unjudged, not as dormant. */
    @Test
    fun `a partly landed date is fetched and marked partial, and the idle-looking seat on it is unknown`() {
        seedPrices()
        val tenant = tenants.create("C-signals-partly-landed", "signals-partly-landed.test")
        val fullParameters = ActivitySignalMapper().parameterNames()
        val partialSnapshot = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, fullParameters).rows },
            partialDates = setOf(FixtureDomain.SNAPSHOT_DATE),
        )

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, partialSnapshot, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)

        val body = objectMapper.readTree(
            mockMvc.get("/api/v1/seats/${seatIdByEmailPrefix(tenant.id, "bp-dormant-")}/signals") { signedIn(tenant.id) }
                .andExpect { status { isOk() } }
                .andReturn().response.contentAsString,
        )
        assertThat(body["state"].asText()).isEqualTo("UNKNOWN")
        assertThat(body["why"].asText()).contains("missing or incomplete").doesNotContain("No activity since")

        val byDate = body["sampledDates"].associateBy { LocalDate.parse(it["reportDate"].asText()) }
        assertThat(byDate.values).allSatisfy { assertThat(it["fetched"].asBoolean()).isTrue() }
        assertThat(byDate.getValue(FixtureDomain.SNAPSHOT_DATE)["partial"].asBoolean()).isTrue()
        assertThat(byDate.filterKeys { it != FixtureDomain.SNAPSHOT_DATE }.values)
            .allSatisfy { assertThat(it["partial"].asBoolean()).isFalse() }
    }

    /**
     * The other half of Task 19 fix round 2:a date the scan genuinely fetched, whose report
     * simply said nothing about THIS seat (absent from that report's rows entirely, not merely
     * showing null activity), must never be mistaken for a date the scan never fetched at all.
     * Before persisting `scan_job.fetched_dates`, `fetched` was inferred from
     * `seat_activity` row presence -- correct for a seat present-but-inactive, but wrong here:
     * a `bs-unknown-*` seat is absent from every fixture report
     * ([com.licencereclaim.google.FixtureDomain]'s `inReports = false`), so it has zero
     * `seat_activity` rows for any date despite the job -- COMPLETE, nothing dropped -- having
     * genuinely fetched all four. The old inference would have rendered every sampled date as
     * `fetched = false` for this seat: a false statement about what the scan actually did.
     */
    @Test
    fun `a seat absent from every report still renders fetched = true with an empty signals list`() {
        val (tenantId, _) = runFixtureScan("signals-absent-seat")
        val unknownSeatId = seatIdByEmailPrefix(tenantId, "bs-unknown-")

        val result = mockMvc.get("/api/v1/seats/$unknownSeatId/signals") { signedIn(tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.state") { value("UNKNOWN") }
            }.andReturn()

        val sampledDates = objectMapper.readTree(result.response.contentAsString)["sampledDates"].toList()
        assertThat(sampledDates).hasSize(FixtureDomain.sampleDates.size)
        assertThat(sampledDates).allSatisfy {
            assertThat(it["fetched"].asBoolean()).isTrue()
            assertThat(it["signals"].toList()).isEmpty()
        }
    }

    /** The evidence panel's "why" carries the sign-in sentence for exactly the seats the list
     *  flags lastLoginMisleading -- the same shared predicate, not a hard-coded false. */
    @Test
    fun `the signals why has the sign-in sentence for exactly the last-login-misleading seats`() {
        val (tenantId, jobId) = runFixtureScan("signals-why-misleading")
        val rows = allSeats(tenantId, jobId, "&state=ACTIVE")
        val misleading = rows.filter { it["lastLoginMisleading"].asBoolean() }
        val plain = rows.filterNot { it["lastLoginMisleading"].asBoolean() }.take(4)
        assertThat(misleading).describedAs("guard: the fixture has last-login-misleading seats").isNotEmpty()

        fun why(seatId: String): String = objectMapper.readTree(
            mockMvc.get("/api/v1/seats/$seatId/signals") {
                signedIn(tenantId)
                param("jobId", jobId.toString())
            }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )["why"].asText()

        val sentence = "a tool that only checks sign-ins would call this seat inactive"
        misleading.forEach { assertThat(why(it["seatId"].asText())).describedAs(it["primaryEmail"].asText()).contains(sentence) }
        plain.forEach { assertThat(why(it["seatId"].asText())).describedAs(it["primaryEmail"].asText()).doesNotContain(sentence) }
    }

    @Test
    fun `the signal trail says whether this scan could read mail-app use`() {
        seedPrices()
        val tenant = tenants.create("C-sig-mailapp", "sig-mailapp.test")
        val full = ActivitySignalMapper().parameterNames()
        val refusing = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            rejectedParameters = setOf("gmail:timestamp_last_imap"),
        )
        val dropped = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, refusing, FixtureDomain.TODAY)
        val seat = anySeatId(tenant.id)
        mockMvc.get("/api/v1/seats/$seat/signals?jobId=${dropped.id}") { signedIn(tenant.id) }
            .andExpect { status { isOk() }; jsonPath("$.mailAppSignalsRead") { value(false) } }

        val read = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        mockMvc.get("/api/v1/seats/$seat/signals?jobId=${read.id}") { signedIn(tenant.id) }
            .andExpect { status { isOk() }; jsonPath("$.mailAppSignalsRead") { value(true) } }
    }
}
