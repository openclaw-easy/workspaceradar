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

/** `POST /api/v1/scans` and `GET /api/v1/scans/{id}`: creating a scan, the reuse rule, and reading a job's status. Shared setup and helpers: [ApiTestBase]. */
class ScanApiTest : ApiTestBase() {

    @Test
    fun `creating a scan returns 202 with a jobId and persists a job row`() {
        val tenant = tenants.create("C-create-scan", "create-scan.test")

        val result = mockMvc.post("/api/v1/scans") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 90))
        }.andExpect { status { isAccepted() } }.andReturn()

        val jobId = UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText())
        assertThat(jobs.find(tenant.id, jobId)).isNotNull()
        awaitTerminal(tenant.id, jobId)
    }

    /** What a session reads when it may not start a scan (ruling 86): the newest with a result, else the newest at all, else none. */
    @Test
    fun `the latest scan is read without starting one, and only ever this tenant's`() {
        val tenant = tenants.create("C-latest-scan", "latest-scan.test")
        val other = tenants.create("C-latest-other", "latest-other.test")
        fun latest(t: UUID) = mockMvc.get("/api/v1/scans") { signedIn(t) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString.let { objectMapper.readTree(it)["jobId"] }
        fun job(t: UUID, status: String, ageMinutes: Long): UUID {
            val id = UUID.randomUUID()
            jdbc.sql("insert into scan_job (id, tenant_id, status, threshold_days, started_at) values (?, ?, ?, 90, now() - ? * interval '1 minute')")
                .params(id, t, status, ageMinutes).update()
            return id
        }

        assertThat(latest(tenant.id).isNull).isTrue()

        val failed = job(tenant.id, "FAILED", 30)
        assertThat(latest(tenant.id).asText()).isEqualTo(failed.toString())

        val finished = job(tenant.id, "COMPLETE", 60)
        assertThat(latest(tenant.id).asText()).describedAs("the older scan has a result to show").isEqualTo(finished.toString())

        assertThat(latest(other.id).isNull).isTrue()
        assertThat(jobs.latest(other.id)).describedAs("reading starts nothing").isNull()
        mockMvc.get("/api/v1/scans").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `creating a scan with no body defaults the threshold`() {
        val tenant = tenants.create("C-create-scan-default", "create-scan-default.test")
        val result = mockMvc.post("/api/v1/scans") { signedIn(tenant.id) }
            .andExpect { status { isAccepted() } }.andReturn()
        val jobId = UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText())
        awaitTerminal(tenant.id, jobId)
    }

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

        val result = mockMvc.post("/api/v1/scans") { signedIn(tenant.id) }
            .andExpect { status { isAccepted() } }
            .andExpect { jsonPath("$.reused") { value(true) } }
            .andReturn()
        val returnedId = UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText())

        assertThat(returnedId).isEqualTo(inFlight.id)
        assertThat(jobCount(tenant.id))
            .describedAs("the reload must not have burned another full domain scan")
            .isEqualTo(1)
    }

    /** Audit 2026-10-10, finding 1: a weekly rescan still waiting behind others in the monitoring
     *  queue used to be handed to the admin (reuse) or block their force (409) until it ran. */
    @Test
    fun `an admin's POST takes the place of a scheduled scan still waiting in the queue`() {
        val tenant = tenants.create("C-scan-supersede", "scan-supersede.test")
        val waiting = jobs.createIfIdle(tenant.id, DormancyEngine.DEFAULT_THRESHOLD_DAYS, com.licencereclaim.persistence.ScanTrigger.SCHEDULED)!!

        val result = mockMvc.post("/api/v1/scans") { signedIn(tenant.id) }
            .andExpect { status { isAccepted() } }
            .andExpect { jsonPath("$.reused") { value(false) } }
            .andReturn()
        val startedId = UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText())

        assertThat(startedId).isNotEqualTo(waiting.id)
        assertThat(jobs.find(tenant.id, waiting.id)!!.status).isEqualTo(ScanStatus.FAILED)
        awaitTerminal(tenant.id, startedId)
    }

    @Test
    fun `the first POST for a tenant with no reusable job starts one and says so`() {
        val tenant = tenants.create("C-scan-first", "scan-first.test")

        val result = mockMvc.post("/api/v1/scans") { signedIn(tenant.id) }
            .andExpect { status { isAccepted() } }
            .andExpect { jsonPath("$.reused") { value(false) } }
            .andReturn()

        assertThat(jobCount(tenant.id)).isEqualTo(1)
        awaitTerminal(tenant.id, UUID.fromString(objectMapper.readTree(result.response.contentAsString)["jobId"].asText()))
    }

    /** D2 (2026-09-27): one scan at a time per tenant. A double-click or a force during the
     *  weekly rescan used to start a second full scan, burning Google quota twice. */
    @Test
    fun `force while a scan is running is a 409 naming the running job, and starts nothing`() {
        val tenant = tenants.create("C-scan-busy-force", "scan-busy-force.test")
        val inFlight = jobs.create(tenant.id, DormancyEngine.DEFAULT_THRESHOLD_DAYS)

        mockMvc.post("/api/v1/scans") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(force = true))
        }.andExpect {
            status { isConflict() }
            jsonPath("$.errorCode") { value("SCAN_IN_PROGRESS") }
            jsonPath("$.jobId") { value(inFlight.id.toString()) }
        }
        assertThat(jobCount(tenant.id)).isEqualTo(1)
    }

    @Test
    fun `a different threshold while a scan is running is a 409 too, not a second scan`() {
        val tenant = tenants.create("C-scan-busy-threshold", "scan-busy-threshold.test")
        val inFlight = jobs.create(tenant.id, 180)

        mockMvc.post("/api/v1/scans") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 30))
        }.andExpect {
            status { isConflict() }
            jsonPath("$.jobId") { value(inFlight.id.toString()) }
        }
        assertThat(jobCount(tenant.id)).isEqualTo(1)
    }

    @Test
    fun `force starts a new scan even when a reusable one exists`() {
        val tenant = tenants.create("C-scan-force", "scan-force.test")

        val first = mockMvc.post("/api/v1/scans") { signedIn(tenant.id) }
            .andExpect { status { isAccepted() } }.andReturn()
        val firstId = UUID.fromString(objectMapper.readTree(first.response.contentAsString)["jobId"].asText())
        // Finished first: forcing while it still ran would be a 409 (D2, next test). Aged past
        // the force cooldown, which is the next thing a force right after a start would hit.
        awaitTerminal(tenant.id, firstId)
        jobs.backdateStartedAt(firstId, Instant.now().minus(java.time.Duration.ofMinutes(11)))

        val forced = mockMvc.post("/api/v1/scans") {
            signedIn(tenant.id)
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
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 90))
        }.andExpect { status { isAccepted() } }.andReturn()
        val firstId = UUID.fromString(objectMapper.readTree(first.response.contentAsString)["jobId"].asText())
        // Once it has finished: while it runs, a different threshold is a 409 (D2).
        awaitTerminal(tenant.id, firstId)

        val second = mockMvc.post("/api/v1/scans") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 30))
        }.andExpect { status { isAccepted() } }
            .andExpect { jsonPath("$.reused") { value(false) } }
            .andReturn()
        val secondId = UUID.fromString(objectMapper.readTree(second.response.contentAsString)["jobId"].asText())

        assertThat(secondId).isNotEqualTo(firstId)
        assertThat(jobCount(tenant.id)).isEqualTo(2)
        awaitTerminal(tenant.id, secondId)
    }

    @Test
    fun `an invalid threshold is still a 400 even when a reusable job exists`() {
        val tenant = tenants.create("C-scan-reuse-bad", "scan-reuse-bad.test")
        val first = mockMvc.post("/api/v1/scans") { signedIn(tenant.id) }
            .andExpect { status { isAccepted() } }.andReturn()
        val firstId = UUID.fromString(objectMapper.readTree(first.response.contentAsString)["jobId"].asText())

        mockMvc.post("/api/v1/scans") {
            signedIn(tenant.id)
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
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 10))
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `creating a scan with no authenticated tenant is 401`() {
        mockMvc.post("/api/v1/scans").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `a completed scan reports status, snapshot date and committed spend`() {
        val (tenantId, jobId) = runFixtureScan("status")

        mockMvc.get("/api/v1/scans/$jobId") { signedIn(tenantId) }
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
    fun `tenant B gets 404 for tenant A's scan`() {
        val (_, jobId) = runFixtureScan("cross-a")
        val tenantB = tenants.create("C-cross-b", "cross-b.test")

        mockMvc.get("/api/v1/scans/$jobId") { signedIn(tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `an unknown scan id is 404`() {
        val tenant = tenants.create("C-unknown-scan", "unknown-scan.test")
        mockMvc.get("/api/v1/scans/${UUID.randomUUID()}") { signedIn(tenant.id) }
            .andExpect { status { isNotFound() } }
    }

    // ---- per-tenant rate limit: Admin SDK quota is shared by every tenant ----

    private fun insertManualJobs(tenantId: UUID, count: Int, startedAt: Instant) {
        repeat(count) {
            jdbc.sql(
                """insert into scan_job (id, tenant_id, status, threshold_days, trigger, started_at)
                   values (?, ?, 'COMPLETE', 60, 'MANUAL', ?)""",
            ).params(UUID.randomUUID(), tenantId, java.sql.Timestamp.from(startedAt)).update()
        }
    }

    @Test
    fun `force within the cooldown of the last manual scan is a 429 with Retry-After, and starts nothing`() {
        val tenant = tenants.create("C-scan-cooldown", "scan-cooldown.test")
        insertManualJobs(tenant.id, 1, Instant.now().minus(java.time.Duration.ofMinutes(2)))

        val response = mockMvc.post("/api/v1/scans") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(force = true))
        }.andExpect { status { isTooManyRequests() } }
            .andExpect { jsonPath("$.error") { value(ApiExceptionHandler.SCAN_RATE_LIMITED) } }
            .andReturn().response

        // Eight minutes left of ten, give or take the test's own runtime.
        assertThat(response.getHeader("Retry-After")!!.toLong()).isBetween(400L, 480L)
        assertThat(jobCount(tenant.id)).isEqualTo(1)
    }

    @Test
    fun `the daily cap on manual scans holds even without force, and scheduled scans do not count`() {
        val tenant = tenants.create("C-scan-daily-cap", "scan-daily-cap.test")
        insertManualJobs(tenant.id, 50, Instant.now().minus(java.time.Duration.ofHours(2)))

        // A threshold none of those jobs used, so reuse cannot answer it.
        mockMvc.post("/api/v1/scans") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(ScanCreateRequestDto(thresholdDays = 90))
        }.andExpect { status { isTooManyRequests() } }
        assertThat(jobCount(tenant.id)).isEqualTo(50)

        // Older than 24 hours: no longer counted.
        val other = tenants.create("C-scan-daily-old", "scan-daily-old.test")
        insertManualJobs(other.id, 50, Instant.now().minus(java.time.Duration.ofHours(25)))
        jdbc.sql("update scan_job set trigger = 'SCHEDULED' where tenant_id = ?").param(other.id).update()
        val started = mockMvc.post("/api/v1/scans") { signedIn(other.id) }
            .andExpect { status { isAccepted() } }.andReturn()
        awaitTerminal(other.id, UUID.fromString(objectMapper.readTree(started.response.contentAsString)["jobId"].asText()))
    }
}
