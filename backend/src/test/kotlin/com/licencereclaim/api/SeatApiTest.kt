package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.api.dto.ScanCreateRequestDto
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.ReclamationCalculator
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

/** `GET /api/v1/scans/{id}/seats`: filtering, pagination, plan context, and the last-login drill-down that must match the dashboard's count. Shared setup and helpers: [ApiTestBase]. */
class SeatApiTest : ApiTestBase() {
    @Autowired lateinit var prices: com.licencereclaim.persistence.SkuPriceRepository

    /**
     * B6: releasing an Archived User licence deletes the retained mailbox and Drive, so an
     * archived user is never a dormancy candidate. They were shown as DORMANT at 0 EUR.
     */
    @Test
    fun `an archived user gets no dormancy verdict, and the page says how many were skipped`() {
        seedPrices()
        val archiving = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun listUsers(): List<GoogleUser> = FixtureDomain.client.listUsers().map {
                if (it.primaryEmail.startsWith("bs-dormant-0@")) it.copy(archived = true) else it
            }
        }
        val tenant = tenants.create("C-api-archived", "api-archived.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, archiving, FixtureDomain.TODAY)

        val body = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/${job.id}/seats?size=500") { signedIn(tenant.id) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        assertThat(body["archivedSkippedCount"].asInt()).isEqualTo(1)
        val verdictRows = jdbc.sql(
            """select count(*) from dormancy_verdict v join seat s on s.id = v.seat_id
               where v.scan_job_id = ? and s.primary_email = 'bs-dormant-0@fixture.example'""",
        ).param(job.id).query(Int::class.java).single()
        assertThat(verdictRows).isZero()
    }

    @Test
    fun `the dashboard count and the filtered seat list are exactly the same seats`() {
        val (tenantId, jobId) = runFixtureScan("lastlogin-drilldown")

        val count = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/$jobId/savings") { signedIn(tenantId) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )["lastLoginMisleadingCount"].asInt()
        assertThat(count).describedAs("fixture must plant divergent seats, or this proves nothing").isEqualTo(4)

        val filtered = allSeats(tenantId, jobId, "&lastLoginMisleading=true")
        val filteredTotal = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/$jobId/seats?lastLoginMisleading=true") {
                signedIn(tenantId)
            }.andReturn().response.contentAsString,
        )["totalCount"].asInt()

        // The whole point of the shared predicate: "4 seats" on the dashboard must open onto
        // exactly 4 rows. A mismatch is the cross-screen drift this project has hit twice.
        assertThat(filteredTotal).isEqualTo(count)
        assertThat(filtered).hasSize(count)
        assertThat(filtered).allSatisfy {
            assertThat(it["lastLoginMisleading"].asBoolean()).isTrue()
            assertThat(it["state"].asText()).isEqualTo("ACTIVE")
        }
        // The planted cohorts, by name -- so a wrong-but-same-sized set cannot pass.
        assertThat(filtered.map { it["primaryEmail"].asText().substringBefore("-active") }.toSet())
            .containsExactlyInAnyOrder("bs-gmail", "bs-count")
    }

    @Test
    fun `the unfiltered list flags exactly the seats the count counts`() {
        val (tenantId, jobId) = runFixtureScan("lastlogin-flag")

        val all = allSeats(tenantId, jobId)
        val flagged = all.filter { it["lastLoginMisleading"].asBoolean() }

        assertThat(all.size).describedAs("sanity: the fixture has hundreds of seats").isGreaterThan(200)
        assertThat(flagged).hasSize(results.lastLoginMisleadingCount(tenantId, jobId))
        // The two exclusions, checked from the admin's side of the API: a too-new seat and an
        // UNKNOWN seat must never carry the flag.
        assertThat(all.filter { it["primaryEmail"].asText().startsWith("ent-new-") })
            .isNotEmpty.noneSatisfy { assertThat(it["lastLoginMisleading"].asBoolean()).isTrue() }
        assertThat(all.filter { it["state"].asText() == "UNKNOWN" })
            .isNotEmpty.noneSatisfy { assertThat(it["lastLoginMisleading"].asBoolean()).isTrue() }
    }

    @Test
    fun `the filter composes with the state filter rather than overriding it`() {
        val (tenantId, jobId) = runFixtureScan("lastlogin-compose")

        mockMvc.get("/api/v1/scans/$jobId/seats?lastLoginMisleading=true&state=DORMANT") {
            signedIn(tenantId)
        }.andExpect {
            status { isOk() }
            // A divergent seat is ACTIVE by definition, so the intersection is empty. If the
            // second filter silently replaced the first, this would return dormant seats.
            jsonPath("$.totalCount") { value(0) }
        }
    }

    /** So the UI can show "Business Standard" instead of a SKU id: names for exactly the page's SKUs. */
    @Test
    fun `the seat page names every SKU on it, and only those`() {
        val (tenantId, jobId) = runFixtureScan("seats-sku-names")

        val body = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/$jobId/seats") {
                signedIn(tenantId)
                param("size", "3")
            }.andReturn().response.contentAsString,
        )
        val onPage = body["seats"].flatMap { s -> s["skuIds"].map { it.asText() } }.toSet()
        val named = body["skuNames"].fieldNames().asSequence().toSet()
        assertThat(named).isEqualTo(onPage)
        // FixtureDomain records each SKU's id as its name.
        named.forEach { assertThat(body["skuNames"][it].asText()).isEqualTo(it) }
    }

    @Test
    fun `the seat list is filterable by state, its total count matches the fixture, and it carries job and plan context`() {
        val (tenantId, jobId) = runFixtureScan("seats")

        mockMvc.get("/api/v1/scans/$jobId/seats") {
            signedIn(tenantId)
            param("state", "DORMANT")
            param("size", "200")
        }.andExpect {
            status { isOk() }
            jsonPath("$.status") { value("COMPLETE") }
            jsonPath("$.snapshotDate") { value(FixtureDomain.SNAPSHOT_DATE.toString()) }
            jsonPath("$.degradedVerdictCount") { value(0) }
            jsonPath("$.planType") { value("UNKNOWN") }
            jsonPath("$.totalCount") { value(FixtureDomain.EXPECTED_DORMANT_SEATS) }
            jsonPath("$.seats.length()") { value(FixtureDomain.EXPECTED_DORMANT_SEATS) }
            jsonPath("$.seats[0].monthlyLicenceCost") { exists() }
            jsonPath("$.seats[0].unpricedSkuCount") { exists() }
        }

        mockMvc.get("/api/v1/scans/$jobId/seats") { signedIn(tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.totalCount") { value(FixtureDomain.EXPECTED_TOTAL_SEATS) }
            }
    }

    /**
     * Item 10 of the batch-2 fix wave: `unpricedSkuCount` on the wire. FixtureDomain's
     * Frontline Starter dormant seats carry one licence with no `sku_price` row at all --
     * fully unpriced, `monthlyLicenceCost` null -- while a Business Standard dormant seat's
     * one licence is fully priced. Neither exercises a seat with BOTH a priced and an
     * unpriced licence on it (FixtureDomain assigns exactly one SKU per seat -- see its own
     * KDoc); [com.licencereclaim.persistence.ScanResultRepositoryTest]'s
     * `a seat with one priced and one unpriced licence...` test covers that mixed case
     * directly at the repository layer this endpoint reads from.
     */
    @Test
    fun `unpricedSkuCount on the wire matches whether the seat's licence actually priced`() {
        val (tenantId, jobId) = runFixtureScan("unpriced-count")

        val result = mockMvc.get("/api/v1/scans/$jobId/seats") {
            signedIn(tenantId)
            param("state", "DORMANT")
            param("size", "200")
        }.andExpect { status { isOk() } }.andReturn()

        val seats = objectMapper.readTree(result.response.contentAsString)["seats"]
        val frontlineSeat = seats.first { it["primaryEmail"].asText().startsWith("fl-dormant-") }
        assertThat(frontlineSeat["monthlyLicenceCost"].isNull).isTrue()
        assertThat(frontlineSeat["unpricedSkuCount"].asInt()).isEqualTo(1)

        val pricedSeat = seats.first { it["primaryEmail"].asText().startsWith("bs-dormant-") }
        assertThat(pricedSeat["monthlyLicenceCost"]).isNotNull()
        assertThat(pricedSeat["unpricedSkuCount"].asInt()).isZero()
    }

    /**
     * Fix round 2, finding 1(a): before this test existed, a `PARTIAL` seat page was
     * byte-identical in shape to a `COMPLETE` one -- only a per-row `confidence` field hinted
     * at degradation, with no job-level signal a client summing the licence-cost column would
     * ever see.
     */
    @Test
    fun `a PARTIAL job's seat page carries the degraded signal too, not just per-row confidence`() {
        seedPrices()
        val tenant = tenants.create("C-seats-partial", "seats-partial.test")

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

        val result = mockMvc.get("/api/v1/scans/${job.id}/seats") { signedIn(tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("PARTIAL") }
            }.andReturn()

        val body = objectMapper.readTree(result.response.contentAsString)
        assertThat(body["degradedVerdictCount"].asInt()).isGreaterThan(0)
    }

    /**
     * Fix round 2, finding 1(b): CLAUDE.md risk 1 verbatim -- the UI must never promise savings
     * the customer's plan cannot realise this month. Every row's `monthlyLicenceCost` on an
     * `ANNUAL_COMMITMENT` tenant is a real licence cost the admin cannot release now; the
     * envelope must say so.
     */
    @Test
    fun `an ANNUAL_COMMITMENT tenant's seat page carries plan context, so licence cost cannot be read as realisable now`() {
        seedPrices()
        val tenant = tenants.create("C-seats-annual", "seats-annual.test")
        tenants.updatePlan(tenant.id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        mockMvc.get("/api/v1/scans/${job.id}/seats") { signedIn(tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.planType") { value("ANNUAL_COMMITMENT") }
                jsonPath("$.renewalDate") { value("2027-03-01") }
            }
    }

    /** Finding 5: the same treatment `savings` gets -- Task 15 deletes a FAILED job's result
     *  rows, so a bare `200 {totalCount: 0, seats: []}` would be indistinguishable from "this
     *  domain genuinely has no seats". */
    @Test
    fun `a FAILED job's seat list request returns the failure, not an empty-looking page`() {
        seedPrices()
        val tenant = tenants.create("C-seats-failed", "seats-failed.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )
        val job = orchestrator.runNow(tenant.id, 90, empty, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)

        val result = mockMvc.get("/api/v1/scans/${job.id}/seats") { signedIn(tenant.id) }
            .andExpect { status { isEqualTo(409) } }
            .andReturn()

        val body = objectMapper.readTree(result.response.contentAsString)
        assertThat(body["status"].asText()).isEqualTo("FAILED")
        assertThat(body.has("totalCount")).isFalse()
    }

    @Test
    fun `seat pagination is stable -- every seat appears exactly once across all pages`() {
        val (tenantId, jobId) = runFixtureScan("seats-page")
        val pageSize = 50
        val seenIds = mutableSetOf<String>()
        var page = 0
        var totalCount = -1

        while (true) {
            val result = mockMvc.get("/api/v1/scans/$jobId/seats") {
                signedIn(tenantId)
                param("page", page.toString())
                param("size", pageSize.toString())
            }.andExpect { status { isOk() } }.andReturn()

            val body = objectMapper.readTree(result.response.contentAsString)
            totalCount = body["totalCount"].asInt()
            val ids = body["seats"].map { it["seatId"].asText() }
            if (ids.isEmpty()) break
            assertThat(seenIds).doesNotContainAnyElementsOf(ids)
            seenIds += ids
            page++
        }

        assertThat(totalCount).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(seenIds).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `every seat row carries a plain-language why`() {
        val (tenantId, jobId) = runFixtureScan("why")
        val rows = allSeats(tenantId, jobId)
        assertThat(rows).isNotEmpty
        rows.forEach { assertThat(it["why"].asText()).isNotBlank() }
        val suspended = rows.first { it["suspended"].asBoolean() }
        assertThat(suspended["why"].asText()).isEqualTo("Suspended in Google Workspace, and still holding a licence.")
        // The per-app clause needs the per-signal trail, which only the evidence panel loads.
        assertThat(rows.map { it["why"].asText() }).noneMatch { it.contains("Last used:") }
    }

    @Test
    fun `tenant B gets 404 for tenant A's seat list`() {
        val (_, jobId) = runFixtureScan("seats-cross-a")
        val tenantB = tenants.create("C-seats-cross-b", "seats-cross-b.test")

        mockMvc.get("/api/v1/scans/$jobId/seats") { signedIn(tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    /** Makes three confident ACTIVE seats last active 45 days before the snapshot, so the test
     *  never depends on the fixture happening to contain one. */
    private fun makeAtRisk(tenantId: UUID, jobId: UUID): List<UUID> {
        val ids = jdbc.sql(
            """select seat_id from dormancy_verdict where tenant_id = ? and scan_job_id = ?
               and state = 'ACTIVE' and confidence = 'HIGH' and last_activity_at is not null order by seat_id limit 3""",
        ).params(tenantId, jobId).query(UUID::class.java).list()
        // One statement per seat: this codebase deliberately avoids binding array parameters.
        ids.forEach { seatId ->
            // "at time zone 'UTC'" pins this to midnight UTC regardless of the session's
            // TimeZone GUC -- a bare `::timestamp` cast picked up the session's zone (pgjdbc
            // sets it from the JVM's default, e.g. Europe/Berlin) and silently landed on the
            // wrong calendar day once converted back through `AtRiskProjector`'s own UTC read.
            jdbc.sql(
                """update dormancy_verdict dv
                   set last_activity_at = ((j.usage_snapshot_date - 45)::timestamp at time zone 'UTC')
                   from scan_job j where j.id = dv.scan_job_id and dv.scan_job_id = ? and dv.seat_id = ?""",
            ).params(jobId, seatId).update()
        }
        return ids
    }

    @Test
    fun `the at-risk filter returns exactly the seats whose row carries an at-risk projection`() {
        val (tenantId, jobId) = runFixtureScan("at-risk")
        val made = makeAtRisk(tenantId, jobId)
        val flagged = allSeats(tenantId, jobId).filter { !it["atRisk"].isNull }.map { UUID.fromString(it["seatId"].asText()) }
        val filtered = allSeats(tenantId, jobId, "&atRisk=true").map { UUID.fromString(it["seatId"].asText()) }

        assertThat(flagged).describedAs("guard: the test only means something if some seats are at risk").containsAll(made)
        assertThat(filtered).containsExactlyInAnyOrderElementsOf(flagged)
    }

    @Test
    fun `an at-risk row shows the projected date`() {
        val (tenantId, jobId) = runFixtureScan("at-risk-date")
        val seatId = makeAtRisk(tenantId, jobId).first()
        val row = allSeats(tenantId, jobId).first { it["seatId"].asText() == seatId.toString() }
        val snapshot = jobs.find(tenantId, jobId)!!.usageSnapshotDate!!
        assertThat(row["atRisk"]["projectedDormantOn"].asText())
            .isEqualTo(snapshot.minusDays(45).plusDays(FixtureDomain.THRESHOLD_DAYS.toLong()).toString())
    }

    @Test
    fun `the never-used filter and row flag agree`() {
        val (tenantId, _) = runFixtureScan("never-used-api")
        jobs.backdateStartedAt(jobs.latest(tenantId)!!.id, java.time.Instant.now().minus(java.time.Duration.ofDays(31)))
        val latest = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
        val flagged = allSeats(tenantId, latest).filter { it["neverUsed"].asBoolean() }.map { it["seatId"].asText() }
        val filtered = allSeats(tenantId, latest, "&neverUsed=true").map { it["seatId"].asText() }
        assertThat(flagged).hasSize(3)
        assertThat(filtered).containsExactlyInAnyOrderElementsOf(flagged)
    }

    /** Points [jobId]'s snapshot at [snapshot] and makes [seatId] last active [daysBefore] it. */
    private fun lastActive(jobId: UUID, seatId: UUID, snapshot: LocalDate, daysBefore: Long) {
        jdbc.sql("update scan_job set usage_snapshot_date = ? where id = ?").params(snapshot, jobId).update()
        jdbc.sql(
            """update dormancy_verdict set last_activity_at = ((cast(? as date))::timestamp at time zone 'UTC')
               where scan_job_id = ? and seat_id = ?""",
        ).params(snapshot.minusDays(daysBefore), jobId, seatId).update()
    }

    @Test
    fun `the before-renewal filter returns exactly the rows whose at-risk projection is before renewal`() {
        val (tenantId, jobId) = runFixtureScan("at-risk-by-renewal")
        // Relative to the real business date, so the renewal is always still ahead: seat A is
        // projected dormant 45 days out, seat B 59 days out, and renewal falls between them.
        val today = LocalDate.now(java.time.ZoneId.of("Europe/Berlin"))
        val (a, b) = jdbc.sql(
            """select seat_id from dormancy_verdict where scan_job_id = ? and state = 'ACTIVE'
               and confidence = 'HIGH' and last_activity_at is not null order by seat_id limit 2""",
        ).param(jobId).query(UUID::class.java).list()
        lastActive(jobId, a, today, 45)
        lastActive(jobId, b, today, 31)
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, today.plusDays(50))

        val rows = allSeats(tenantId, jobId)
        val flagged = rows.filter { !it["atRisk"].isNull && it["atRisk"]["beforeRenewal"].asBoolean() }.map { UUID.fromString(it["seatId"].asText()) }
        val filtered = allSeats(tenantId, jobId, "&beforeRenewal=true").map { UUID.fromString(it["seatId"].asText()) }
        val atRiskOnly = rows.filter { !it["atRisk"].isNull }.map { UUID.fromString(it["seatId"].asText()) }

        assertThat(flagged).describedAs("guard: seat A is before renewal").contains(a).doesNotContain(b)
        assertThat(atRiskOnly).describedAs("guard: seat B is at risk, just after renewal").contains(b)
        assertThat(filtered).containsExactlyInAnyOrderElementsOf(flagged)

        // With no renewal date still ahead, nothing is "before renewal", as in AtRiskProjector.
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, today.minusDays(1))
        assertThat(allSeats(tenantId, jobId, "&beforeRenewal=true")).isEmpty()
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, null)
        assertThat(allSeats(tenantId, jobId, "&beforeRenewal=true")).isEmpty()
    }

    @Test
    fun `the suspended filter splits dormant seats into suspended and enabled accounts`() {
        val (tenantId, jobId) = runFixtureScan("dormant-split")
        val dormant = allSeats(tenantId, jobId, "&state=DORMANT")
        val suspended = allSeats(tenantId, jobId, "&state=DORMANT&suspended=true")
        val enabled = allSeats(tenantId, jobId, "&state=DORMANT&suspended=false")

        assertThat(suspended).hasSize(5).allMatch { it["suspended"].asBoolean() }
        assertThat(enabled).noneMatch { it["suspended"].asBoolean() }
        assertThat(suspended.size + enabled.size).isEqualTo(dormant.size)
    }

    /** `page * size` in Int arithmetic used to overflow to a negative OFFSET and a 500. */
    @Test
    fun `an absurd page number is an empty page, never a 500`() {
        val (tenantId, jobId) = runFixtureScan("seat-huge-page")
        listOf(
            "/api/v1/scans/$jobId/seats?page=10737419&size=200",
            "/api/v1/scans/$jobId/seats?page=${Int.MAX_VALUE}",
            "/api/v1/seats/${anySeatId(tenantId)}/evidence?page=${Int.MAX_VALUE}&size=200",
        ).forEach { url ->
            mockMvc.get(url) { signedIn(tenantId) }.andExpect { status { isOk() } }
        }
    }

    @Test
    fun `People tags and filters the licensed, unsuspended seats nobody ever signed in to, and a seat with use is never tagged never signed in`() {
        seedPrices()
        val tenant = tenants.create("C-seats-unclaimed", "seats-unclaimed.test")
        fun user(id: String, agreed: Boolean?, suspended: Boolean = false, created: String = "2020-01-01T00:00:00Z") =
            GoogleUser(id, "$id@unclaimed.test", suspended, false, "/", Instant.parse(created), null, agreedToTerms = agreed)
        val users = listOf(
            user("u-ghost", false), user("u-hire", false, created = "2026-09-10T00:00:00Z"), user("u-used", false),
            user("u-suspended", false, suspended = true), user("u-unlicensed", false), user("u-normal", true),
        )
        val licences = users.filter { it.id != "u-unlicensed" }.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, "BS") }
        val usage = FixtureDomain.sampleDates.associateWith { date ->
            users.map { u -> UsageReportRow(u.id, if (u.id == "u-used" && date == FixtureDomain.SNAPSHOT_DATE) mapOf("drive:timestamp_last_active_usage" to "2026-09-12T08:00:00Z") else mapOf("gmail:num_emails_received" to "3")) }
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FakeGoogleWorkspaceClient(users, licences, usage), FixtureDomain.TODAY)

        val filtered = objectMapper.readTree(mockMvc.get("/api/v1/scans/${job.id}/seats?neverSignedIn=true") { signedIn(tenant.id) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(filtered["seats"].map { it["primaryEmail"].asText() }).containsExactlyInAnyOrder("u-ghost@unclaimed.test", "u-hire@unclaimed.test")
        assertThat(filtered["totalCount"].asInt()).isEqualTo(2)
        val all = allSeats(tenant.id, job.id)
        assertThat(all.filter { it["neverSignedIn"].asBoolean() }.map { it["primaryEmail"].asText() })
            .containsExactlyInAnyOrder("u-ghost@unclaimed.test", "u-hire@unclaimed.test")
    }

    @Test
    fun `the seat page carries each seat's add-ons, the products it could not read, and the archived inventory`() {
        seedPrices()
        val tenant = tenants.create("C-seats-addons", "seats-addons.test")
        val users = FixtureDomain.client.listUsers()
        val archived = GoogleUser("u-archived", "archived@seats-addons.test", false, true, "/", Instant.parse("2020-01-01T00:00:00Z"), null)
        val full = ActivitySignalMapper().parameterNames()
        val client = FakeGoogleWorkspaceClient(
            users + archived, FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                listOf(
                    LicenceAssignment(users[0].primaryEmail, "101038", "1010380002", "AppSheet Enterprise Standard"),
                    LicenceAssignment(archived.primaryEmail, "101034", "1010340002", "Business Standard - Archived User"),
                ),
                AddOnProducts.IDS.associateWith { when (it) { "101036" -> AddOnRead.UNREAD; "101005" -> AddOnRead.NOT_READABLE; else -> AddOnRead.READ } },
            ),
        )
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        // 200 is the real MAX_PAGE_SIZE (ruling T13a): a larger size is silently capped.
        val body = objectMapper.readTree(mockMvc.get("/api/v1/scans/${job.id}/seats?size=200") { signedIn(tenant.id) }.andReturn().response.contentAsString)

        val seat0 = ReclamationCalculator.seatIdFor(tenant.id, users[0].id).toString()
        assertThat(body["seats"].map { it["seatId"].asText() }).describedAs("seat0 must be on this page").contains(seat0)
        assertThat(body["addOns"][seat0].map { it["skuName"].asText() }).containsExactly("AppSheet Enterprise Standard")
        assertThat(body["addOns"][seat0][0]["provenance"].asText()).isEqualTo("UNPRICED")
        assertThat(body["addOnsRead"].asBoolean()).isTrue()
        assertThat(body["addOnsUnread"].map { it.asText() }).describedAs("unread is named; not readable is not").containsExactly("Google Meet Global Dialing")
        assertThat(body["archivedAccounts"].map { it["email"].asText() to it["skuName"].asText() })
            .containsExactly("archived@seats-addons.test" to "Business Standard - Archived User")
    }

    @Test
    fun `each add-on chip carries its treatment, and a priced one its declared cost (final review I4)`() {
        seedPrices()
        val tenant = tenants.create("C-seats-chip-treat", "seats-chip-treat.test")
        val users = FixtureDomain.client.listUsers()
        val full = ActivitySignalMapper().parameterNames()
        val client = FakeGoogleWorkspaceClient(
            users, FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                listOf(
                    LicenceAssignment(users[0].primaryEmail, "101038", "1010380002", "AppSheet Enterprise Standard"),
                    LicenceAssignment(users[0].primaryEmail, "101038", AddOnProducts.APPSHEET_CORE_SKU, "AppSheet Core"),
                    LicenceAssignment(users[0].primaryEmail, AddOnProducts.VOICE, "1010330003", "Google Voice Starter"),
                ),
                AddOnProducts.IDS.associateWith { AddOnRead.READ },
            ),
        )
        prices.upsertOverride(tenant.id, "1010380002", com.licencereclaim.money.Money(900, com.licencereclaim.money.Currency.EUR), "admin@seats-chip-treat.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        val body = objectMapper.readTree(mockMvc.get("/api/v1/scans/${job.id}/seats?size=200") { signedIn(tenant.id) }.andReturn().response.contentAsString)

        val seat0 = ReclamationCalculator.seatIdFor(tenant.id, users[0].id).toString()
        val chips = body["addOns"][seat0].associateBy { it["skuId"].asText() }
        assertThat(chips.getValue("1010380002")["treatment"].asText()).isEqualTo("RELEASABLE")
        assertThat(chips.getValue(AddOnProducts.APPSHEET_CORE_SKU)["treatment"].asText()).isEqualTo("INVENTORY")
        assertThat(chips.getValue("1010330003")["treatment"].asText()).isEqualTo("REVIEW")
        with(chips.getValue("1010380002")) {
            assertThat(this["monthlyCost"]["minorUnits"].asLong()).isEqualTo(900L)
            assertThat(this["provenance"].asText()).isEqualTo("ADMIN_DECLARED")
        }
    }

    @Test
    fun `an archived seat holding two Archived User lines is listed once`() {
        seedPrices()
        val tenant = tenants.create("C-seats-archived-twice", "seats-archived-twice.test")
        val users = FixtureDomain.client.listUsers()
        val archived = GoogleUser("u-arch2", "arch2@seats-archived-twice.test", false, true, "/", Instant.parse("2020-01-01T00:00:00Z"), null)
        val full = ActivitySignalMapper().parameterNames()
        val client = FakeGoogleWorkspaceClient(
            users + archived, FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                listOf(
                    LicenceAssignment(archived.primaryEmail, "101034", "1010340002", "Business Standard - Archived User"),
                    LicenceAssignment(archived.primaryEmail, "101034", "1010340003", "Business Plus - Archived User"),
                ),
                AddOnProducts.IDS.associateWith { AddOnRead.READ },
            ),
        )
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        val body = objectMapper.readTree(mockMvc.get("/api/v1/scans/${job.id}/seats?size=200") { signedIn(tenant.id) }.andReturn().response.contentAsString)
        assertThat(body["archivedAccounts"].map { it["email"].asText() }).containsExactly("arch2@seats-archived-twice.test")
    }
}
