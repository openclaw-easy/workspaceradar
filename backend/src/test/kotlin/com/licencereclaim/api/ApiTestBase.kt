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

/**
 * Shared setup for the HTTP-layer API tests. They drive everything through real [MockMvc]
 * requests against a real Postgres-backed scan, seeded via [ScanOrchestrator.runNow] against
 * [FixtureDomain.client], rather than by calling controller methods directly. The guarantees
 * these tests protect (cross-tenant 404, the exception advice, JSON money shape) only hold if
 * they survive Spring's actual request pipeline.
 *
 * The session is seeded directly with `signedIn(...)`
 * rather than by going through the OAuth dance, which `OAuthControllerTest` already covers.
 *
 * **Why this is a base class.** Until 2026-09-25 all 49 of these tests lived in one 1,167-line
 * `ApiTest.kt`, and its section comments no longer matched their contents. The tests are now
 * split one file per endpoint, assigned by the endpoint each one calls rather than by where it
 * happened to sit. Every subclass has identical Spring configuration, so they share one cached
 * application context and the split costs no extra startup.
 */
@AutoConfigureMockMvc
abstract class ApiTestBase : PostgresTestBase() {

    @Autowired protected lateinit var mockMvc: MockMvc
    @Autowired protected lateinit var objectMapper: ObjectMapper
    @Autowired protected lateinit var tenants: TenantRepository
    @Autowired protected lateinit var jobs: ScanJobRepository
    @Autowired protected lateinit var orchestrator: ScanOrchestrator
    @Autowired protected lateinit var rosterStage: RosterStage
    @Autowired protected lateinit var jdbc: JdbcClient
    @Autowired protected lateinit var seats: SeatRepository
    @Autowired protected lateinit var results: ScanResultRepository

    /**
     * FixtureDomain's list prices, as annual rows. [alsoFlexible] adds the same amounts as
     * Flexible rows, for a test about a Flexible tenant that is not about the plan's rate: a
     * Flexible tenant is priced only at Flexible rows (SkuPriceRepository.listPrices).
     */
    protected fun seedPrices(alsoFlexible: Boolean = false) {
        val plans = if (alsoFlexible) listOf("ANNUAL", "FLEXIBLE") else listOf("ANNUAL")
        plans.forEach { plan ->
            FixtureDomain.listPrices.forEach { price ->
                jdbc.sql(
                    """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from, plan)
                       values (?, ?, ?, ?, ?, ?)
                       on conflict (sku_id, currency, effective_from, source) do nothing""",
                ).params(
                    price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits,
                    if (plan == "ANNUAL") price.source else "${price.source}-flexible", price.effectiveFrom, plan,
                ).update()
            }
        }
    }

    protected fun runFixtureScan(domainTag: String): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-api-$domainTag", "api-$domainTag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    protected fun anySeatId(tenantId: UUID): UUID =
        jdbc.sql("select id from seat where tenant_id = ? limit 1").param(tenantId).query(UUID::class.java).single()

    protected fun seatIdByEmailPrefix(tenantId: UUID, prefix: String): UUID =
        jdbc.sql("select id from seat where tenant_id = ? and primary_email like ? limit 1")
            .params(tenantId, "$prefix%").query(UUID::class.java).single()

    /** A seat that exists but has never been through [ScanOrchestrator.runNow]/`.start` at
     *  all -- no job has ever judged it. [SeatRepository.upsertAll] is the same write the
     *  roster stage of a real scan performs, called here directly with no scan around it. */
    protected fun seatWithNoScanHistory(tenantId: UUID): UUID {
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
    protected fun awaitTerminal(tenantId: UUID, jobId: UUID) {
        val terminal = setOf(ScanStatus.COMPLETE, ScanStatus.PARTIAL, ScanStatus.FAILED)
        val deadline = System.currentTimeMillis() + 10_000
        var job = jobs.find(tenantId, jobId)
        while (job?.status !in terminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            job = jobs.find(tenantId, jobId)
        }
    }

    /** Scan rows this tenant has, however they were created -- the number a duplicate POST
     *  must not move. Counting rows is the falsifiable part: asserting only that the same
     *  jobId comes back would still pass if the controller started a second scan and simply
     *  reported the first one's id. */
    protected fun jobCount(tenantId: UUID): Int =
        jdbc.sql("select count(*) from scan_job where tenant_id = ?")
            .param(tenantId).query(Int::class.java).single()

    /** Every seat on every page of `GET /scans/{id}/seats`, following the server's own paging,
     *  so no assertion here depends on the fixture fitting inside one page. */
    protected fun allSeats(tenantId: UUID, jobId: UUID, query: String = ""): List<com.fasterxml.jackson.databind.JsonNode> {
        val out = mutableListOf<com.fasterxml.jackson.databind.JsonNode>()
        var page = 0
        while (true) {
            val body = mockMvc.get("/api/v1/scans/$jobId/seats?size=200&page=$page$query") {
                signedIn(tenantId)
            }.andExpect { status { isOk() } }.andReturn().response.contentAsString
            val node = objectMapper.readTree(body)
            node["seats"].forEach { out.add(it) }
            if ((page + 1) * node["size"].asInt() >= node["totalCount"].asInt()) return out
            page++
        }
    }

    /** Every evidence row for [seatId], following paging, at the given scope. */
    protected fun evidenceRows(tenantId: UUID, seatId: UUID, scope: String): List<com.fasterxml.jackson.databind.JsonNode> {
        val out = mutableListOf<com.fasterxml.jackson.databind.JsonNode>()
        var page = 0
        while (true) {
            val body = objectMapper.readTree(
                mockMvc.get("/api/v1/seats/$seatId/evidence") {
                    signedIn(tenantId)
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

    protected fun emailOf(tenantId: UUID, seatId: UUID): String =
        jdbc.sql("select primary_email from seat where tenant_id = ? and id = ?")
            .params(tenantId, seatId).query(String::class.java).single()

    protected fun googleIdOf(tenantId: UUID, seatId: UUID): String =
        jdbc.sql("select google_user_id from seat where tenant_id = ? and id = ?")
            .params(tenantId, seatId).query(String::class.java).single()

    /** The oracle: does this evidence row name the seat, by either identifier? Deliberately
     *  written in Kotlin against the JSON the API returned, not in SQL -- a filter checked only
     *  against its own query can only ever agree with itself. */
    protected fun names(row: com.fasterxml.jackson.databind.JsonNode, email: String, googleId: String): Boolean {
        // responseBody is @JsonRawValue, so it arrives as real nested JSON and addresses appear
        // as plain "quoted" strings -- not backslash-escaped. An oracle searching for the
        // escaped form would match nothing, and an empty expected set is exactly the vacuous
        // pass this project keeps finding.
        val text = row.toString().lowercase()
        return text.contains("\"${email.lowercase()}\"") || text.contains("\"${googleId.lowercase()}\"")
    }
}
