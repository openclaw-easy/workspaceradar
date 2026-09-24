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

/**
 * HTTP-layer coverage for the whole REST API (Task 17, spec section 10). Deliberately drives
 * everything through real [MockMvc] requests against a real Postgres-backed scan (seeded via
 * [ScanOrchestrator.runNow] against [FixtureDomain.client], exactly as
 * [com.licencereclaim.scan.ScanOrchestratorTest] does), not by calling controller methods
 * directly -- the guarantees this task exists to protect (cross-tenant 404, the exception
 * advice, JSON money shape) only hold if they survive Spring's actual request pipeline.
 *
 * The session is seeded directly with `sessionAttr(OAuthController.TENANT_ATTRIBUTE, ...)`
 * rather than by going through the OAuth dance -- Task 16 already covers that dance; this task
 * only needs an authenticated session to exist.
 */
@AutoConfigureMockMvc
class ApiTest(
    @Autowired val mockMvc: MockMvc,
    @Autowired val objectMapper: ObjectMapper,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val rosterStage: RosterStage,
    @Autowired val jdbc: JdbcClient,
    @Autowired val seats: SeatRepository,
    @Autowired val results: ScanResultRepository,
) : PostgresTestBase() {

    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(
                price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits,
                price.source, price.effectiveFrom,
            ).update()
        }
    }

    private fun runFixtureScan(domainTag: String): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-api-$domainTag", "api-$domainTag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun anySeatId(tenantId: UUID): UUID =
        jdbc.sql("select id from seat where tenant_id = ? limit 1").param(tenantId).query(UUID::class.java).single()

    private fun seatIdByEmailPrefix(tenantId: UUID, prefix: String): UUID =
        jdbc.sql("select id from seat where tenant_id = ? and primary_email like ? limit 1")
            .params(tenantId, "$prefix%").query(UUID::class.java).single()

    /** A seat that exists but has never been through [ScanOrchestrator.runNow]/`.start` at
     *  all -- no job has ever judged it. [SeatRepository.upsertAll] is the same write the
     *  roster stage of a real scan performs, called here directly with no scan around it. */
    private fun seatWithNoScanHistory(tenantId: UUID): UUID {
        val user = GoogleUser(
            id = "no-scan-user-1", primaryEmail = "no-scan@example.com", suspended = false, archived = false,
            orgUnitPath = "/", creationTime = Instant.parse("2020-01-01T00:00:00Z"), lastLoginTime = null,
        )
        return seats.upsertAll(tenantId, listOf(user)).getValue(user.id)
    }

    /**
     * The two `POST /api/v1/scans` tests below exercise the real async path
     * ([ScanOrchestrator.start]), which keeps running on [com.licencereclaim.config.AsyncConfig]'s
     * shared executor after the request has already returned 202. With no stored credential for
     * the test tenant, that background run fails fast (no refresh token) -- but if the test
     * method returns before it does, [PostgresTestBase]'s `@AfterEach` truncate can race a
     * still-running background write to the very rows it is about to wipe. Waiting for a
     * terminal status here keeps each test's background work fully finished before the next
     * test's fixture starts, exactly as [com.licencereclaim.scan.ScanOrchestratorTest]'s own
     * `start` test already does.
     */
    private fun awaitTerminal(tenantId: UUID, jobId: UUID) {
        val terminal = setOf(ScanStatus.COMPLETE, ScanStatus.PARTIAL, ScanStatus.FAILED)
        val deadline = System.currentTimeMillis() + 10_000
        var job = jobs.find(tenantId, jobId)
        while (job?.status !in terminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            job = jobs.find(tenantId, jobId)
        }
    }

    // ---- session ----

    @Test
    fun `session reports the current admin, tenant and plan`() {
        val tenant = tenants.create("C-session", "session.test")
        jdbc.sql(
            """insert into oauth_credential (tenant_id, admin_email, refresh_token_encrypted, granted_scopes)
               values (?, 'admin@session.test', ?, ARRAY['scope']::text[])""",
        ).params(tenant.id, ByteArray(16)).update()

        mockMvc.get("/api/v1/session") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.tenantId") { value(tenant.id.toString()) }
                jsonPath("$.adminEmail") { value("admin@session.test") }
                jsonPath("$.primaryDomain") { value("session.test") }
                jsonPath("$.currency") { value("EUR") }
                jsonPath("$.planType") { value("UNKNOWN") }
            }
    }

    @Test
    fun `session is 401 with no authenticated tenant`() {
        mockMvc.get("/api/v1/session").andExpect { status { isUnauthorized() } }
    }

    // ---- POST scans ----

    @Test
    fun `creating a scan returns 202 with a jobId and persists a job row`() {
        val tenant = tenants.create("C-create-scan", "create-scan.test")

        val result = mockMvc.post("/api/v1/scans") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 90))
        }.andExpect { status { isAccepted() } }.andReturn()

        val jobId = UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText())
        assertThat(jobs.find(tenant.id, jobId)).isNotNull()
        awaitTerminal(tenant.id, jobId)
    }

    @Test
    fun `creating a scan with no body defaults the threshold`() {
        val tenant = tenants.create("C-create-scan-default", "create-scan-default.test")
        val result = mockMvc.post("/api/v1/scans") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isAccepted() } }.andReturn()
        val jobId = UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText())
        awaitTerminal(tenant.id, jobId)
    }

    /** Scan rows this tenant has, however they were created -- the number a duplicate POST
     *  must not move. Counting rows is the falsifiable part: asserting only that the same
     *  jobId comes back would still pass if the controller started a second scan and simply
     *  reported the first one's id. */
    private fun jobCount(tenantId: UUID): Int =
        jdbc.sql("select count(*) from scan_job where tenant_id = ?")
            .param(tenantId).query(Int::class.java).single()

    @Test
    fun `a second POST reuses the in-flight scan instead of starting another`() {
        val tenant = tenants.create("C-scan-reuse", "scan-reuse.test")
        // The in-flight job is created directly, with no pipeline behind it, so it stays QUEUED
        // for as long as the test needs. The first version of this test POSTed twice and relied
        // on the second request beating the first job's async pipeline: with no stored
        // credentials that pipeline fails within milliseconds, and a FAILED job is -- correctly
        // -- never reused, so the test passed only while the race went its way.
        val inFlight = jobs.create(tenant.id, DormancyEngine.DEFAULT_THRESHOLD_DAYS)
        assertThat(jobCount(tenant.id)).isEqualTo(1)

        val result = mockMvc.post("/api/v1/scans") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isAccepted() } }
            .andExpect { jsonPath("$.reused") { value(true) } }
            .andReturn()
        val returnedId = UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText())

        assertThat(returnedId).isEqualTo(inFlight.id)
        assertThat(jobCount(tenant.id))
            .describedAs("the reload must not have burned another full domain scan")
            .isEqualTo(1)
    }

    @Test
    fun `the first POST for a tenant with no reusable job starts one and says so`() {
        val tenant = tenants.create("C-scan-first", "scan-first.test")

        val result = mockMvc.post("/api/v1/scans") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isAccepted() } }
            .andExpect { jsonPath("$.reused") { value(false) } }
            .andReturn()

        assertThat(jobCount(tenant.id)).isEqualTo(1)
        awaitTerminal(tenant.id, UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText()))
    }

    @Test
    fun `force starts a new scan even when a reusable one exists`() {
        val tenant = tenants.create("C-scan-force", "scan-force.test")

        val first = mockMvc.post("/api/v1/scans") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isAccepted() } }.andReturn()
        val firstId = UUID.fromString(objectMapper.readTree(first.response.contentAsString)["jobId"].asText())

        val forced = mockMvc.post("/api/v1/scans") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(force = true))
        }.andExpect { status { isAccepted() } }
            .andExpect { jsonPath("$.reused") { value(false) } }
            .andReturn()
        val forcedId = UUID.fromString(objectMapper.readTree(forced.response.contentAsString)["jobId"].asText())

        assertThat(forcedId).isNotEqualTo(firstId)
        assertThat(jobCount(tenant.id)).isEqualTo(2)
        awaitTerminal(tenant.id, firstId)
        awaitTerminal(tenant.id, forcedId)
    }

    @Test
    fun `a different threshold is a different question and starts its own scan`() {
        val tenant = tenants.create("C-scan-threshold", "scan-threshold.test")

        val first = mockMvc.post("/api/v1/scans") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 90))
        }.andExpect { status { isAccepted() } }.andReturn()
        val firstId = UUID.fromString(objectMapper.readTree(first.response.contentAsString)["jobId"].asText())

        val second = mockMvc.post("/api/v1/scans") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 30))
        }.andExpect { status { isAccepted() } }
            .andExpect { jsonPath("$.reused") { value(false) } }
            .andReturn()
        val secondId = UUID.fromString(objectMapper.readTree(second.response.contentAsString)["jobId"].asText())

        assertThat(secondId).isNotEqualTo(firstId)
        assertThat(jobCount(tenant.id)).isEqualTo(2)
        awaitTerminal(tenant.id, firstId)
        awaitTerminal(tenant.id, secondId)
    }

    @Test
    fun `an invalid threshold is still a 400 even when a reusable job exists`() {
        val tenant = tenants.create("C-scan-reuse-bad", "scan-reuse-bad.test")
        val first = mockMvc.post("/api/v1/scans") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isAccepted() } }.andReturn()
        val firstId = UUID.fromString(objectMapper.readTree(first.response.contentAsString)["jobId"].asText())

        mockMvc.post("/api/v1/scans") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 10))
        }.andExpect {
            status { isBadRequest() }
        }
        awaitTerminal(tenant.id, firstId)
    }

    @Test
    fun `creating a scan with an out-of-range threshold is a 400, not a 404`() {
        val tenant = tenants.create("C-create-scan-bad", "create-scan-bad.test")
        mockMvc.post("/api/v1/scans") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 10))
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `creating a scan with no authenticated tenant is 401`() {
        mockMvc.post("/api/v1/scans").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `the savings response counts the seats a last-login tool would get wrong`() {
        val (tenantId, jobId) = runFixtureScan("lastlogin-divergence")

        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }
            // The fixture plants exactly four ACTIVE seats whose entire evidence of use is a
            // non-accounts signal and which carry NO accounts:last_login_time at all -- the
            // three gmail-only seats and the one emails-sent-only seat (see FixtureDomain's
            // KDoc). A last-login tool sees nothing for any of them and calls all four dormant.
            // That is the product's whole differentiator, asserted as a number.
            .andExpect { jsonPath("$.lastLoginMisleadingCount") { value(4) } }
            // Not the same thing as the UNKNOWN seats, and the two must never be conflated:
            // UNKNOWN is absence of data, this is evidence of use that last-login misses.
            .andExpect { jsonPath("$.unknownSeatCount") { value(4) } }
    }

    @Test
    fun `an unknown seat is never counted as one a last-login tool would get wrong`() {
        val (tenantId, jobId) = runFixtureScan("lastlogin-unknown-excluded")
        val verdictStates = jdbc.sql(
            "select state, count(*) from dormancy_verdict where tenant_id = ? and scan_job_id = ? group by state",
        ).params(tenantId, jobId).query { rs, _ -> rs.getString("state") to rs.getInt("count") }.list().toMap()

        // Guard the guard: if the fixture ever stopped producing UNKNOWN verdicts, the
        // assertion below would pass for the wrong reason.
        assertThat(verdictStates["UNKNOWN"]).describedAs("fixture must still plant UNKNOWN seats").isNotNull()

        val misleading = results.lastLoginMisleadingCount(tenantId, jobId)
        assertThat(misleading)
            .describedAs("claiming a rival is wrong about a seat we cannot judge is the same dishonesty in reverse")
            .isLessThan(verdictStates.values.sum())
        assertThat(misleading).isEqualTo(4)
    }

    @Test
    fun `a job that has not reached dormancy claims no divergence at all`() {
        val tenant = tenants.create("C-lastlogin-early", "lastlogin-early.test")
        val job = jobs.create(tenant.id, 90)

        assertThat(results.lastLoginMisleadingCount(tenant.id, job.id))
            .describedAs("no snapshot date means no verdicts to compare -- say nothing, not zero divergence")
            .isZero()
    }

    /** Every seat on every page of `GET /scans/{id}/seats`, following the server's own paging,
     *  so no assertion here depends on the fixture fitting inside one page. */
    private fun allSeats(tenantId: UUID, jobId: UUID, query: String = ""): List<com.fasterxml.jackson.databind.JsonNode> {
        val out = mutableListOf<com.fasterxml.jackson.databind.JsonNode>()
        var page = 0
        while (true) {
            val body = mockMvc.get("/api/v1/scans/$jobId/seats?size=200&page=$page$query") {
                sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
            }.andExpect { status { isOk() } }.andReturn().response.contentAsString
            val node = objectMapper.readTree(body)
            node["seats"].forEach { out.add(it) }
            if ((page + 1) * node["size"].asInt() >= node["totalCount"].asInt()) return out
            page++
        }
    }

    @Test
    fun `the dashboard count and the filtered seat list are exactly the same seats`() {
        val (tenantId, jobId) = runFixtureScan("lastlogin-drilldown")

        val count = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )["lastLoginMisleadingCount"].asInt()
        assertThat(count).describedAs("fixture must plant divergent seats, or this proves nothing").isEqualTo(4)

        val filtered = allSeats(tenantId, jobId, "&lastLoginMisleading=true")
        val filteredTotal = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/$jobId/seats?lastLoginMisleading=true") {
                sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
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
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
        }.andExpect {
            status { isOk() }
            // A divergent seat is ACTIVE by definition, so the intersection is empty. If the
            // second filter silently replaced the first, this would return dormant seats.
            jsonPath("$.totalCount") { value(0) }
        }
    }

    // ---- GET scans-{id} ----

    @Test
    fun `a completed scan reports status, snapshot date and committed spend`() {
        val (tenantId, jobId) = runFixtureScan("status")

        mockMvc.get("/api/v1/scans/$jobId") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("COMPLETE") }
                jsonPath("$.snapshotDate") { value(FixtureDomain.SNAPSHOT_DATE.toString()) }
                jsonPath("$.seatCount") { value(FixtureDomain.EXPECTED_TOTAL_SEATS) }
                jsonPath("$.committedMonthly.minorUnits") { value(533_420) }
                jsonPath("$.committedMonthly.currency") { value("EUR") }
                jsonPath("$.unpricedSeatCount") { value(2) }
                jsonPath("$.degradedVerdictCount") { value(0) }
            }
    }

    @Test
    fun `a ROSTER_READY job exposes committed spend before dormancy has run, and no savings`() {
        seedPrices()
        val tenant = tenants.create("C-roster-ready", "roster-ready.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        rosterStage.run(tenants.find(tenant.id)!!, job, FixtureDomain.client, FixtureDomain.TODAY)

        mockMvc.get("/api/v1/scans/${job.id}") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("ROSTER_READY") }
                jsonPath("$.committedMonthly.minorUnits") { value(533_420) }
                jsonPath("$.snapshotDate") { doesNotExist() }
            }

        mockMvc.get("/api/v1/scans/${job.id}/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("ROSTER_READY") }
                jsonPath("$.realisableNow") { doesNotExist() }
                jsonPath("$.realisableAtRenewal") { doesNotExist() }
            }
    }

    @Test
    fun `tenant B gets 404 for tenant A's scan`() {
        val (_, jobId) = runFixtureScan("cross-a")
        val tenantB = tenants.create("C-cross-b", "cross-b.test")

        mockMvc.get("/api/v1/scans/$jobId") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `an unknown scan id is 404`() {
        val tenant = tenants.create("C-unknown-scan", "unknown-scan.test")
        mockMvc.get("/api/v1/scans/${UUID.randomUUID()}") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isNotFound() } }
    }

    // ---- GET scans/{id}/savings ----

    @Test
    fun `the fixture domain's savings figure is served over HTTP as 916_90 EUR`() {
        val (tenantId, jobId) = runFixtureScan("savings")

        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("COMPLETE") }
                jsonPath("$.realisableNow.minorUnits") { value(FixtureDomain.EXPECTED_REALISABLE_MINOR.toInt()) }
                jsonPath("$.realisableNow.currency") { value("EUR") }
                jsonPath("$.dormantSeatCount") { value(FixtureDomain.EXPECTED_DORMANT_SEATS) }
                jsonPath("$.degradedVerdictCount") { value(0) }
                jsonPath("$.byProvenance.LIST_PRICE_ESTIMATE.minorUnits") { value(FixtureDomain.EXPECTED_REALISABLE_MINOR.toInt()) }
            }
    }

    @Test
    fun `a PARTIAL job's savings response carries the degraded signal, not a confident COMPLETE figure`() {
        seedPrices()
        val tenant = tenants.create("C-partial", "partial.test")

        val fullParameters = ActivitySignalMapper().parameterNames()
        val usageByDate = FixtureDomain.sampleDates.associateWith { date ->
            FixtureDomain.client.getUserUsageReport(date, fullParameters).rows
        }
        val missingDate = FixtureDomain.SNAPSHOT_DATE.minusDays(60)
        val available = FixtureDomain.sampleDates.toSet() - missingDate
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate, availableDates = available,
        )

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, degraded, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)

        mockMvc.get("/api/v1/scans/${job.id}/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("PARTIAL") }
            }
            .andReturn().let { result ->
                val body = objectMapper.readTree(result.response.contentAsString)
                assertThat(body["degradedVerdictCount"].asInt()).isGreaterThan(0)
                // A real figure is still present -- PARTIAL does not mean empty, it means the
                // client must render status/degradedVerdictCount alongside it.
                assertThat(body.has("realisableNow")).isTrue()
            }
    }

    @Test
    fun `a FAILED job's savings request returns the failure, not a zero-looking figure`() {
        seedPrices()
        val tenant = tenants.create("C-failed", "failed.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )
        val job = orchestrator.runNow(tenant.id, 90, empty, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)

        val result = mockMvc.get("/api/v1/scans/${job.id}/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isEqualTo(409) } }
            .andReturn()

        val body = objectMapper.readTree(result.response.contentAsString)
        assertThat(body["status"].asText()).isEqualTo("FAILED")
        assertThat(body["errorCode"].asText()).isEqualTo("NO_USAGE_DATA")
        // The response has no money field at all -- there is no way to mistake this for a
        // real, if unlucky, zero-euro answer.
        assertThat(body.has("realisableNow")).isFalse()
    }

    @Test
    fun `tenant B gets 404 for tenant A's savings`() {
        val (_, jobId) = runFixtureScan("savings-cross-a")
        val tenantB = tenants.create("C-savings-cross-b", "savings-cross-b.test")

        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    // ---- GET scans/{id}/seats ----

    @Test
    fun `the seat list is filterable by state, its total count matches the fixture, and it carries job and plan context`() {
        val (tenantId, jobId) = runFixtureScan("seats")

        mockMvc.get("/api/v1/scans/$jobId/seats") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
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

        mockMvc.get("/api/v1/scans/$jobId/seats") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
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
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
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
        val missingDate = FixtureDomain.SNAPSHOT_DATE.minusDays(60)
        val available = FixtureDomain.sampleDates.toSet() - missingDate
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate, availableDates = available,
        )

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, degraded, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)

        val result = mockMvc.get("/api/v1/scans/${job.id}/seats") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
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

        mockMvc.get("/api/v1/scans/${job.id}/seats") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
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

        val result = mockMvc.get("/api/v1/scans/${job.id}/seats") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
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
                sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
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
    fun `tenant B gets 404 for tenant A's seat list`() {
        val (_, jobId) = runFixtureScan("seats-cross-a")
        val tenantB = tenants.create("C-seats-cross-b", "seats-cross-b.test")

        mockMvc.get("/api/v1/scans/$jobId/seats") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    // ---- GET seats/{id}/evidence ----

    /**
     * Fix round 2, finding 2: strengthened beyond `rows.length() > 0` -- asserts the bundle
     * actually contains every API kind a scan calls (directory, licensing, reports) and that
     * paging through it with a small page size neither repeats nor drops a row, so the bundle
     * and the pagination are each verified rather than merely "non-empty".
     */
    @Test
    fun `evidence with scope=job returns the whole scan's paginated bundle, covering every API kind`() {
        val (tenantId, _) = runFixtureScan("evidence")
        val seatId = anySeatId(tenantId)
        val pageSize = 2
        val seenIds = mutableSetOf<String>()
        val seenApis = mutableListOf<String>()
        var page = 0
        var totalCount = -1

        while (true) {
            val result = mockMvc.get("/api/v1/seats/$seatId/evidence") {
                sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
                param("page", page.toString())
                param("size", pageSize.toString())
                param("scope", "job")
            }.andExpect { status { isOk() } }.andReturn()

            val body = objectMapper.readTree(result.response.contentAsString)
            assertThat(body["seatId"].asText()).isEqualTo(seatId.toString())
            assertThat(body["scopedToSeat"].asBoolean()).isFalse()
            totalCount = body["totalCount"].asInt()
            val rows = body["rows"].toList()
            if (rows.isEmpty()) break
            assertThat(rows.size).isLessThanOrEqualTo(pageSize)
            val ids = rows.map { it["id"].asText() }
            assertThat(seenIds).doesNotContainAnyElementsOf(ids)
            seenIds += ids
            rows.forEach { seenApis += it["api"].asText() }
            page++
        }

        // "directory" and "licensing" are each a single, unpaginated call in the fake client;
        // "reports" appears at least once per sampled date -- SnapshotDateResolver's own probe
        // calls (also recorded, also "reports") mean it can legitimately be more than that, so
        // this asserts a floor, not an exact count.
        assertThat(seenApis.toSet()).containsExactlyInAnyOrder("directory", "licensing", "reports")
        assertThat(seenApis.count { it == "directory" }).isEqualTo(1)
        assertThat(seenApis.count { it == "licensing" }).isEqualTo(1)
        assertThat(seenApis.count { it == "reports" }).isGreaterThanOrEqualTo(FixtureDomain.sampleDates.size)
        assertThat(seenIds).hasSize(totalCount)
    }

    /** Every evidence row for [seatId], following paging, at the given scope. */
    private fun evidenceRows(tenantId: UUID, seatId: UUID, scope: String): List<com.fasterxml.jackson.databind.JsonNode> {
        val out = mutableListOf<com.fasterxml.jackson.databind.JsonNode>()
        var page = 0
        while (true) {
            val body = objectMapper.readTree(
                mockMvc.get("/api/v1/seats/$seatId/evidence") {
                    sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
                    param("page", page.toString())
                    param("size", "200")
                    param("scope", scope)
                }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
            )
            val rows = body["rows"].toList()
            if (rows.isEmpty()) return out
            out.addAll(rows)
            page++
        }
    }

    private fun emailOf(tenantId: UUID, seatId: UUID): String =
        jdbc.sql("select primary_email from seat where tenant_id = ? and id = ?")
            .params(tenantId, seatId).query(String::class.java).single()

    private fun googleIdOf(tenantId: UUID, seatId: UUID): String =
        jdbc.sql("select google_user_id from seat where tenant_id = ? and id = ?")
            .params(tenantId, seatId).query(String::class.java).single()

    /** The oracle: does this evidence row name the seat, by either identifier? Deliberately
     *  written in Kotlin against the JSON the API returned, not in SQL -- a filter checked only
     *  against its own query can only ever agree with itself. */
    private fun names(row: com.fasterxml.jackson.databind.JsonNode, email: String, googleId: String): Boolean {
        // responseBody is @JsonRawValue, so it arrives as real nested JSON and addresses appear
        // as plain "quoted" strings -- not backslash-escaped. An oracle searching for the
        // escaped form would match nothing, and an empty expected set is exactly the vacuous
        // pass this project keeps finding.
        val text = row.toString().lowercase()
        return text.contains("\"${email.lowercase()}\"") || text.contains("\"${googleId.lowercase()}\"")
    }

    @Test
    fun `an unknown seat's evidence has no usage report in it -- the literal record of Google never reporting on it`() {
        val (tenantId, _) = runFixtureScan("evidence-unknown")
        val seatId = seatIdByEmailPrefix(tenantId, "bs-unknown-")

        val mine = evidenceRows(tenantId, seatId, "seat")
        val whole = evidenceRows(tenantId, seatId, "job")

        // It is on the roster and holds a licence, so those two responses name it...
        assertThat(mine.map { it["api"].asText() }).containsExactlyInAnyOrder("directory", "licensing")
        // ...and not one usage report does. This is the difference that matters: under the old
        // whole-job view an admin saw dozens of report rows here and could not tell that none of
        // them mentioned this person.
        assertThat(mine.none { it["api"].asText() == "reports" }).isTrue()
        assertThat(whole.count { it["api"].asText() == "reports" }).isGreaterThan(0)
        assertThat(mine.size).isLessThan(whole.size)
    }

    @Test
    fun `an active seat's evidence is exactly the responses that name it, and every one of them does`() {
        val (tenantId, _) = runFixtureScan("evidence-active")
        val seatId = seatIdByEmailPrefix(tenantId, "bp-active-")
        val email = emailOf(tenantId, seatId)

        val mine = evidenceRows(tenantId, seatId, "seat")
        val whole = evidenceRows(tenantId, seatId, "job")

        assertThat(mine.map { it["api"].asText() }.toSet()).containsExactlyInAnyOrder("directory", "licensing", "reports")
        // Exactly the subset of the whole bundle that mentions this address -- computed here
        // independently of the SQL, so the filter is checked against an oracle rather than
        // against itself.
        val googleId = googleIdOf(tenantId, seatId)
        val expected = whole.filter { names(it, email, googleId) }.map { it["id"].asText() }.toSet()
        // Guard the oracle: it must actually find rows, or "equals expected" passes vacuously.
        assertThat(expected).describedAs("oracle matched nothing -- it is broken, not the filter").isNotEmpty()
        assertThat(expected.size).describedAs("oracle must be selective, not match every row").isLessThan(whole.size)
        assertThat(mine.map { it["id"].asText() }.toSet()).isEqualTo(expected)
    }

    @Test
    fun `one seat's identifiers never match inside another's`() {
        // The first version of this test ran only against the fixture's bulk responses -- and
        // every one of those names BOTH bp-active-1 and bp-active-10, so a substring false
        // positive changed nothing and the test passed with the quoting removed entirely. It
        // could not fail when the thing it was named for broke.
        //
        // So this plants a response that names ONLY bp-active-10. The collision it guards is the
        // id, not the address: "bp-active-1@" is not a substring of "bp-active-10@", but the id
        // "bp-active-1" is a substring of "bp-active-10" -- exactly as a real numeric Google id
        // 1234 sits inside 12345.
        val (tenantId, jobId) = runFixtureScan("evidence-substring")
        val one = seatIdByEmailPrefix(tenantId, "bp-active-1@")
        val ten = seatIdByEmailPrefix(tenantId, "bp-active-10@")
        val onlyTen = UUID.randomUUID()
        jdbc.sql(
            """insert into scan_evidence (id, tenant_id, scan_job_id, api, endpoint, request_params, response_body, http_status)
               values (?, ?, ?, 'directory', 'users.get', '{}'::jsonb, cast(? as jsonb), 200)""",
        ).params(
            onlyTen, tenantId, jobId,
            """{"id": "${googleIdOf(tenantId, ten)}", "primaryEmail": "${emailOf(tenantId, ten)}"}""",
        ).update()

        val idsOne = evidenceRows(tenantId, one, "seat").map { it["id"].asText() }
        val idsTen = evidenceRows(tenantId, ten, "seat").map { it["id"].asText() }

        assertThat(idsTen).describedAs("the planted row names bp-active-10, so it must be there").contains(onlyTen.toString())
        assertThat(idsOne).describedAs("bp-active-1 must not match inside bp-active-10").doesNotContain(onlyTen.toString())
    }

    @Test
    fun `an unrecognised scope is a 400, not a silent fallback to the whole job`() {
        val (tenantId, _) = runFixtureScan("evidence-badscope")
        mockMvc.get("/api/v1/seats/${anySeatId(tenantId)}/evidence") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
            param("scope", "everything")
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `tenant B gets 404 for tenant A's seat evidence`() {
        val (tenantId, _) = runFixtureScan("evidence-cross-a")
        val seatId = anySeatId(tenantId)
        val tenantB = tenants.create("C-evidence-cross-b", "evidence-cross-b.test")

        mockMvc.get("/api/v1/seats/$seatId/evidence") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `evidence for an unknown seat id is 404`() {
        val tenant = tenants.create("C-evidence-unknown", "evidence-unknown.test")
        mockMvc.get("/api/v1/seats/${UUID.randomUUID()}/evidence") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isNotFound() } }
    }

    /**
     * Distinct from the case above: the seat id itself is real (it exists, under this
     * tenant), but no scan has ever judged it -- [ScanResultRepository.latestJobIdForSeat]
     * resolves to nothing. [SeatController.evidenceForSeat]'s own KDoc says this returns 200
     * with an empty bundle rather than 404, because there is nothing wrong with the request --
     * a domain freshly connected but not yet scanned looks exactly like this.
     */
    @Test
    fun `evidence for a seat that exists but has never been scanned is 200 with an empty bundle, not 404`() {
        val tenant = tenants.create("C-evidence-no-scan", "evidence-no-scan.test")
        val seatId = seatWithNoScanHistory(tenant.id)

        mockMvc.get("/api/v1/seats/$seatId/evidence") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.seatId") { value(seatId.toString()) }
                jsonPath("$.jobId") { value(null) }
                jsonPath("$.totalCount") { value(0) }
                jsonPath("$.rows") { isEmpty() }
            }
    }

    // ---- GET seats/{id}/signals (Task 19) ----

    @Test
    fun `the signals endpoint returns this seat's own activity signals`() {
        val (tenantId, jobId) = runFixtureScan("signals")
        val dormantSeatId = seatIdByEmailPrefix(tenantId, "bs-dormant-")

        val result = mockMvc.get("/api/v1/seats/$dormantSeatId/signals") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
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
    fun `tenant B gets 404 for tenant A's seat signals`() {
        val (tenantId, _) = runFixtureScan("signals-cross-a")
        val seatId = seatIdByEmailPrefix(tenantId, "bs-dormant-")
        val tenantB = tenants.create("C-signals-cross-b", "signals-cross-b.test")

        mockMvc.get("/api/v1/seats/$seatId/signals") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `signals for an unknown seat id is 404`() {
        val tenant = tenants.create("C-signals-unknown", "signals-unknown.test")
        mockMvc.get("/api/v1/seats/${UUID.randomUUID()}/signals") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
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

        mockMvc.get("/api/v1/seats/$seatId/signals") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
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
        val missingDate = FixtureDomain.SNAPSHOT_DATE.minusDays(60)
        val available = FixtureDomain.sampleDates.toSet() - missingDate
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate, availableDates = available,
        )

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, degraded, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)

        val dormantSeatId = seatIdByEmailPrefix(tenant.id, "bp-dormant-")

        val result = mockMvc.get("/api/v1/seats/$dormantSeatId/signals") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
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

    /**
     * The other half of Task 19 fix round 2: a date the scan genuinely fetched, whose report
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

        val result = mockMvc.get("/api/v1/seats/$unknownSeatId/signals") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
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

    // ---- GET scans/{id}/savings pricedAt (Task 19) ----

    @Test
    fun `the savings response carries when it was priced`() {
        val (tenantId, jobId) = runFixtureScan("priced-at")

        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.pricedAt") { exists() }
            }
    }

    @Test
    fun `a price override moves pricedAt forward`() {
        val (tenantId, jobId) = runFixtureScan("priced-at-override")

        val before = mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }.andReturn()
        val beforePricedAt = Instant.parse(objectMapper.readTree(before.response.contentAsString)["pricedAt"].asText())

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        val after = mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }.andReturn()
        val afterPricedAt = Instant.parse(objectMapper.readTree(after.response.contentAsString)["pricedAt"].asText())

        assertThat(afterPricedAt).isAfter(beforePricedAt)
    }

    // ---- stale session (finding 4) ----

    /**
     * Fix round 2, finding 4: before this fix, a session whose tenant no longer exists in the
     * database got 401 from `/session` but 404 from every one of these three -- the identical
     * condition, reported two different ways. All four now agree: 401, the honest "your session
     * is stale" answer, never 404 (which would at least suggest the resource might exist under
     * a valid session).
     *
     * Task 18 tidy-up: `evidenceForSeat` was the one holdout still returning 404 for a stale
     * session -- see [SeatController.evidenceForSeat], now brought in line with the other
     * three by checking `tenants.find` before `seats.find`.
     */
    @Test
    fun `a stale session -- tenant no longer exists -- gets 401 consistently across scan, savings, seat-list and evidence reads`() {
        val ghostTenantId = UUID.randomUUID()
        val randomJobId = UUID.randomUUID()
        val randomSeatId = UUID.randomUUID()

        mockMvc.get("/api/v1/scans/$randomJobId") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/scans/$randomJobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/scans/$randomJobId/seats") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/seats/$randomSeatId/evidence") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/seats/$randomSeatId/signals") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
    }
}
