package com.licencereclaim.api

import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.GoogleWorkspaceClient
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.ScanOrchestrator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import java.time.LocalDate
import java.util.UUID

/**
 * `PUT /api/v1/tenant/plan` and `PUT /api/v1/tenant/prices/{skuId}` (Task 18). Same drive-it-
 * over-real-HTTP style as [ApiTest]: a real Postgres-backed fixture scan
 * ([ScanOrchestrator.runNow] against [FixtureDomain.client]), a session seeded directly with
 * `sessionAttr`, real [MockMvc] requests.
 */
@AutoConfigureMockMvc
class SettingsTest(
    @Autowired val mockMvc: MockMvc,
    @Autowired val objectMapper: ObjectMapper,
    @Autowired val tenants: TenantRepository,
    @Autowired val prices: SkuPriceRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val jdbc: JdbcClient,
    @Autowired val jobs: com.licencereclaim.persistence.ScanJobRepository,
    // By name: the actuator adds a second mapping (its own endpoints), and this test is about ours.
    @Autowired @Qualifier("requestMappingHandlerMapping") val handlerMapping: RequestMappingHandlerMapping,
) : PostgresTestBase() {

    /** Fix round finding 2's regression test forces a throw partway through the recompute --
     *  see [DormancyStageAtomicityTest][com.licencereclaim.scan.DormancyStageAtomicityTest] for
     *  the precedent this follows: a Mockito spy on the real, autowired bean is the only way to
     *  reach this deterministically from outside. */
    @SpyBean
    lateinit var results: ScanResultRepository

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
        val tenant = tenants.create("C-settings-$domainTag", "settings-$domainTag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun savings(tenantId: UUID, jobId: UUID): JsonNode {
        val result = mockMvc.get("/api/v1/scans/$jobId/savings") { signedIn(tenantId) }
            .andExpect { status { isOk() } }
            .andReturn()
        return objectMapper.readTree(result.response.contentAsString)
    }

    // ---- PUT /api/v1/tenant/plan ----

    @Test
    fun `updating the plan is visible immediately, with no rescan, because savings reads the tenant's current plan`() {
        val (tenantId, jobId) = runFixtureScan("plan")

        val before = savings(tenantId, jobId)
        // FixtureDomain's tenant starts on PlanType.UNKNOWN, which is neither
        // ANNUAL_COMMITMENT nor FLEXIBLE -- both money fields are populated (see
        // SavingsEngine.summarise), so the real assertion is what changes after the plan
        // update, not which field is null beforehand.
        assertThat(before["realisableNow"]["minorUnits"].asLong()).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        assertThat(before["planType"].asText()).isEqualTo("UNKNOWN")

        mockMvc.put("/api/v1/tenant/plan") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"planType":"ANNUAL_COMMITMENT","renewalDate":"2027-03-31"}"""
        }.andExpect { status { isNoContent() } }

        val after = savings(tenantId, jobId)
        // ANNUAL_COMMITMENT means the saving cannot be released this month -- realisableNow
        // must flip to null, never stay a number the admin cannot actually act on.
        assertThat(after["realisableNow"].isNull).isTrue()
        assertThat(after["realisableAtRenewal"]).isNotNull()
        assertThat(after["renewalDate"].asText()).isEqualTo("2027-03-31")
        assertThat(after["planType"].asText()).isEqualTo("ANNUAL_COMMITMENT")

        val tenant = tenants.find(tenantId)!!
        assertThat(tenant.planType).isEqualTo(PlanType.ANNUAL_COMMITMENT)
        assertThat(tenant.renewalDate).isEqualTo(LocalDate.of(2027, 3, 31))
    }

    @Test
    fun `updating the plan with no authenticated tenant is 401`() {
        mockMvc.put("/api/v1/tenant/plan") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"planType":"FLEXIBLE","renewalDate":null}"""
        }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `updating the plan with a stale session -- tenant no longer exists -- is 401`() {
        mockMvc.put("/api/v1/tenant/plan") {
            signedIn(UUID.randomUUID())
            contentType = MediaType.APPLICATION_JSON
            content = """{"planType":"FLEXIBLE","renewalDate":null}"""
        }.andExpect { status { isUnauthorized() } }
    }

    /**
     * A renewal date Postgres cannot store (its `date` ends in 5874897 AD) used to reach the
     * insert and fail as a 500. Anything before 2000 or more than ten years ahead is a typo, not
     * a contract; a date that has passed is allowed, since the renewal plan says so itself.
     */
    @Test
    fun `a renewal date outside a plausible range is a 400 and is not stored, a past one is accepted`() {
        val tenant = tenants.create("C-settings-renewal-range", "settings-renewal-range.test")
        fun putPlan(renewal: String) = mockMvc.put("/api/v1/tenant/plan") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = """{"planType":"ANNUAL_COMMITMENT","renewalDate":"$renewal"}"""
        }

        putPlan("+6000000-01-01").andExpect { status { isBadRequest() } }
        putPlan("1999-12-31").andExpect { status { isBadRequest() } }
        putPlan(LocalDate.now().plusYears(10).plusDays(2).toString()).andExpect { status { isBadRequest() } }
        assertThat(tenants.find(tenant.id)!!.renewalDate).isNull()

        putPlan("2020-01-31").andExpect { status { isNoContent() } }
        putPlan(LocalDate.now().plusYears(10).minusDays(1).toString()).andExpect { status { isNoContent() } }
    }

    /**
     * A field left out, or sent as null, used to be read as 0 (or false) for a Kotlin `Long`,
     * `Int` or `Boolean`: a 204 and a 0.00 ADMIN_DECLARED price, or 0 committed seats. A
     * fraction was truncated to a whole number. Every settings write now refuses them.
     */
    @Test
    fun `a missing, null or fractional number in a settings write is a 400, never read as 0`() {
        val (tenantId, _) = runFixtureScan("missing-fields")
        fun put(path: String, body: String) = mockMvc.put(path) {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

        for (body in listOf("""{"currency":"EUR"}""", """{"monthlyPriceMinor":null,"currency":"EUR"}""", """{"monthlyPriceMinor":12.9,"currency":"EUR"}""")) {
            put("/api/v1/tenant/prices/1010020027", body).andExpect { status { isBadRequest() } }
        }
        assertThat(prices.overrides(tenantId)).doesNotContainKey("1010020027")

        for (body in listOf("{}", """{"seats":null}""", """{"seats":3.5}""")) {
            put("/api/v1/tenant/commitments/1010020027", body).andExpect { status { isBadRequest() } }
        }
        assertThat(unassigned(tenantId)["lines"]).isEmpty()

        for (body in listOf("{}", """{"enabled":null}""")) {
            put("/api/v1/tenant/monitoring", body).andExpect { status { isBadRequest() } }
        }
        assertThat(tenants.find(tenantId)!!.monitoringEnabled).isTrue()
    }

    // ---- PUT /api/v1/tenant/currency ----

    private fun putCurrency(tenantId: UUID?, currency: String) = mockMvc.put("/api/v1/tenant/currency") {
        if (tenantId != null) signedIn(tenantId)
        contentType = MediaType.APPLICATION_JSON
        content = """{"currency":"$currency"}"""
    }

    /**
     * A US admin used to see Irish EUR list prices under an EUR header, with no way to say
     * otherwise. Declaring USD must reprice every kept scan -- History and older reports read
     * the same stored rows -- and a SKU with no USD list price must become unpriced, never an
     * EUR amount relabelled as dollars.
     */
    @Test
    fun `declaring a billing currency reprices every kept scan in it, and a missing price is unpriced, never converted`() {
        val (tenantId, firstJob) = runFixtureScan("currency")
        val secondJob = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":2000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        putCurrency(tenantId, "USD").andExpect { status { isNoContent() } }

        assertThat(tenants.find(tenantId)!!.currency.name).isEqualTo("USD")
        // A rate declared in EUR no longer applies to a USD invoice.
        assertThat(prices.overrides(tenantId)).isEmpty()
        listOf(firstJob, secondJob).forEach { jobId ->
            val job = jobs.find(tenantId, jobId)!!
            assertThat(job.committedMonthlyMinor).describedAs("nothing has a USD price").isNull()
            assertThat(job.unpricedSeatCount).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
            val lineCurrencies = jdbc.sql("select distinct currency from savings_line where scan_job_id = ?")
                .param(jobId).query(String::class.java).list()
            assertThat(lineCurrencies).containsExactly("USD")
            val after = savings(tenantId, jobId)
            assertThat(after["currency"].asText()).isEqualTo("USD")
            assertThat(after["realisableNow"].isNull).isTrue()
            assertThat(after["byProvenance"].has("LIST_PRICE_ESTIMATE")).isFalse()
        }

        // The way forward: a rate in the new currency prices that SKU again.
        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1600,"currency":"USD"}"""
        }.andExpect { status { isNoContent() } }
        val repriced = savings(tenantId, secondJob)
        assertThat(repriced["byProvenance"]["ADMIN_DECLARED"]["currency"].asText()).isEqualTo("USD")
        assertThat(jobs.find(tenantId, secondJob)!!.committedMonthlyMinor).isEqualTo(204 * 1600L)
    }

    @Test
    fun `declaring the currency back restores list prices`() {
        val (tenantId, jobId) = runFixtureScan("currency-back")
        putCurrency(tenantId, "GBP").andExpect { status { isNoContent() } }
        putCurrency(tenantId, "EUR").andExpect { status { isNoContent() } }

        assertThat(savings(tenantId, jobId)["realisableNow"]["minorUnits"].asLong())
            .isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }

    /** A running scan read the old currency when it started, and would write figures in it after. */
    @Test
    fun `the currency cannot change while a scan runs, and bad input or no session is refused`() {
        val (tenantId, _) = runFixtureScan("currency-busy")
        val running = jobs.create(tenantId, FixtureDomain.THRESHOLD_DAYS)

        putCurrency(tenantId, "USD").andExpect {
            status { isConflict() }
            jsonPath("$.jobId") { value(running.id.toString()) }
        }
        assertThat(tenants.find(tenantId)!!.currency.name).isEqualTo("EUR")

        putCurrency(tenantId, "JPY").andExpect { status { isBadRequest() } }
        putCurrency(null, "USD").andExpect { status { isUnauthorized() } }
    }

    // ---- the declared plan picks the list price (2026-10-10) ----

    /** A Flexible list price for every fixture SKU that has an annual one, 1.00 EUR dearer, so the two are told apart. */
    private fun seedFlexiblePrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from, plan)
                   values (?, ?, ?, 'fixture-flexible', ?, 'FLEXIBLE')""",
            ).params(price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits + 100, price.effectiveFrom).update()
        }
    }

    private fun putPlan(tenantId: UUID, plan: String, renewal: String? = null) = mockMvc.put("/api/v1/tenant/plan") {
        signedIn(tenantId)
        contentType = MediaType.APPLICATION_JSON
        content = """{"planType":"$plan","renewalDate":${renewal?.let { "\"$it\"" } ?: "null"}}"""
    }.andExpect { status { isNoContent() } }

    /** What every dormant seat's licence of [skuId] in [jobId] is costed at, and how. */
    private fun lines(jobId: UUID, skuId: String): Set<Pair<Long?, String>> =
        jdbc.sql("select monthly_amount_minor, price_provenance from savings_line where scan_job_id = ? and sku_id = ?")
            .params(jobId, skuId)
            .query { rs, _ -> (rs.getObject("monthly_amount_minor") as Number?)?.toLong() to rs.getString("price_provenance") }
            .set()

    private fun listPriceOf(tenantId: UUID, skuId: String): Long = objectMapper.readTree(
        mockMvc.get("/api/v1/tenant/prices") { signedIn(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )["skus"].single { it["skuId"].asText() == skuId }["listPrice"]["minorUnits"].asLong()

    /**
     * A Flexible tenant is priced at Google's Flexible list price; annual and undeclared tenants
     * at the annual one, the lower figure. Like a currency change, a plan change reprices every
     * kept scan -- stored amounts are frozen at scan time, and every screen describes them by
     * the tenant's current plan.
     */
    @Test
    fun `declaring the Flexible plan reprices every kept scan at the Flexible list price, and annual or unknown back at the annual one`() {
        val (tenantId, firstJob) = runFixtureScan("plan-flexible")
        seedFlexiblePrices()
        val secondJob = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
        val jobIds = listOf(firstJob, secondJob)
        // Undeclared: the annual rate, though Flexible rows now exist.
        jobIds.forEach { assertThat(lines(it, "1010020027")).containsExactly(1380L to "LIST_PRICE_ESTIMATE") }
        val annualCommitted = jobs.find(tenantId, secondJob)!!.committedMonthlyMinor!!

        putPlan(tenantId, "FLEXIBLE")

        // 40*1480 + 10*2300 + 3*2630 + 5*1480: FixtureDomain's dormant seats at the Flexible rows.
        val flexibleTotal = 97_490L
        jobIds.forEach { jobId ->
            assertThat(lines(jobId, "1010020027")).containsExactly(1480L to "LIST_PRICE_ESTIMATE")
            assertThat(savings(tenantId, jobId)["realisableNow"]["minorUnits"].asLong()).isEqualTo(flexibleTotal)
            assertThat(jobs.find(tenantId, jobId)!!.committedMonthlyMinor).isGreaterThan(annualCommitted)
        }
        assertThat(listPriceOf(tenantId, "1010020027")).describedAs("Settings' price table").isEqualTo(1480)

        putPlan(tenantId, "ANNUAL_COMMITMENT", "2027-03-31")
        jobIds.forEach { jobId ->
            assertThat(lines(jobId, "1010020027")).containsExactly(1380L to "LIST_PRICE_ESTIMATE")
            assertThat(savings(tenantId, jobId)["realisableAtRenewal"]["minorUnits"].asLong())
                .isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
            assertThat(jobs.find(tenantId, jobId)!!.committedMonthlyMinor).isEqualTo(annualCommitted)
        }
        assertThat(listPriceOf(tenantId, "1010020027")).isEqualTo(1380)

        putPlan(tenantId, "FLEXIBLE")
        putPlan(tenantId, "UNKNOWN")
        jobIds.forEach { jobId ->
            assertThat(lines(jobId, "1010020027")).describedAs("unknown is never priced at the higher rate")
                .containsExactly(1380L to "LIST_PRICE_ESTIMATE")
            assertThat(savings(tenantId, jobId)["realisableNow"]["minorUnits"].asLong())
                .isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        }
    }

    @Test
    fun `a declared price still wins over the Flexible list price`() {
        val (tenantId, jobId) = runFixtureScan("plan-override")
        seedFlexiblePrices()
        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        putPlan(tenantId, "FLEXIBLE")

        assertThat(lines(jobId, "1010020027")).containsExactly(1000L to "ADMIN_DECLARED")
        assertThat(lines(jobId, "1010020020")).containsExactly(2300L to "LIST_PRICE_ESTIMATE")
    }

    /** No fallback across plans: an annual figure is never shown to a Flexible tenant as theirs. */
    @Test
    fun `a Flexible tenant is unpriced on a SKU with no Flexible list price, never priced at the annual rate`() {
        val (tenantId, jobId) = runFixtureScan("plan-no-flexible-row")

        putPlan(tenantId, "FLEXIBLE")

        assertThat(lines(jobId, "1010020027")).containsExactly(null to "UNPRICED")
        assertThat(savings(tenantId, jobId)["byProvenance"].has("LIST_PRICE_ESTIMATE")).isFalse()
    }

    /**
     * Only a plan change reprices. A newer annual list price added since the scan is not pulled
     * into it by an unrelated edit of the renewal date: a scan keeps explaining its own figure.
     */
    @Test
    fun `changing only the renewal date reprices nothing and keeps the plan`() {
        val (tenantId, jobId) = runFixtureScan("plan-renewal-only")
        putPlan(tenantId, "ANNUAL_COMMITMENT", "2027-03-31")
        jdbc.sql(
            """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
               values ('1010020027', 'EUR', 9999, 'fixture-later', date '2026-01-01')""",
        ).update()

        putPlan(tenantId, "ANNUAL_COMMITMENT", "2027-06-30")

        assertThat(lines(jobId, "1010020027")).containsExactly(1380L to "LIST_PRICE_ESTIMATE")
        assertThat(tenants.find(tenantId)!!.renewalDate).isEqualTo(LocalDate.of(2027, 6, 30))
    }

    // ---- PUT /api/v1/tenant/prices/{skuId} ----

    /** B20: an override could be changed but never withdrawn. */
    // ---- GET /api/v1/tenant/prices ----

    @Test
    fun `the price list names every SKU the domain holds, with its seats, list price and declared rate`() {
        val (tenantId, _) = runFixtureScan("price-list")
        mockMvc.put("/api/v1/tenant/prices/1010020020") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1999,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        val body = objectMapper.readTree(
            mockMvc.get("/api/v1/tenant/prices") { signedIn(tenantId) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        assertThat(body["currency"].asText()).isEqualTo("EUR")
        val bySku = body["skus"].associateBy { it["skuId"].asText() }
        // Every licence on every seat is counted once, under the SKU it is.
        assertThat(bySku.values.sumOf { it["seatCount"].asInt() }).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        // Most-held first.
        assertThat(body["skus"].map { it["seatCount"].asInt() }).isSortedAccordingTo(compareByDescending { it })

        with(bySku.getValue("1010020027")) {
            assertThat(this["skuName"].asText()).isEqualTo("1010020027") // FixtureDomain names SKUs by id
            assertThat(this["listPrice"]["minorUnits"].asLong()).isEqualTo(1380)
            assertThat(this["declaredPrice"].isNull).isTrue()
        }
        assertThat(bySku.getValue("1010020020")["declaredPrice"]["minorUnits"].asLong()).isEqualTo(1999)
        // Frontline has no list price in the fixture: shown as unpriced, never as zero.
        with(bySku.getValue("1010020030")) {
            assertThat(this["listPrice"].isNull).isTrue()
            assertThat(this["declaredPrice"].isNull).isTrue()
        }
    }

    // ---- paid but unassigned seats (feature 13) ----

    private fun putSeats(tenantId: UUID?, sku: String, body: String) = mockMvc.put("/api/v1/tenant/commitments/$sku") {
        if (tenantId != null) signedIn(tenantId)
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    private fun unassigned(tenantId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/tenant/unassigned-seats") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    @Test
    fun `seats declared above what is assigned are paid but unassigned, costed on an annual plan`() {
        val (tenantId, _) = runFixtureScan("unassigned-annual")
        tenants.updatePlan(tenantId, com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT, java.time.LocalDate.of(2027, 3, 31))
        val prices = objectMapper.readTree(
            mockMvc.get("/api/v1/tenant/prices") { signedIn(tenantId) }.andReturn().response.contentAsString,
        )
        val assigned = prices["skus"].single { it["skuId"].asText() == "1010020027" }["seatCount"].asInt()

        putSeats(tenantId, "1010020027", """{"seats":${assigned + 4}}""").andExpect { status { isNoContent() } }

        val u = unassigned(tenantId)
        assertThat(u["realisation"].asText()).isEqualTo("AT_RENEWAL")
        assertThat(u["renewalDate"].asText()).isEqualTo("2027-03-31")
        assertThat(u["unassignedSeats"].asInt()).isEqualTo(4)
        assertThat(u["monthlyValue"]["minorUnits"].asLong()).isEqualTo(4 * 1380L)
        assertThat(u["byProvenance"]["LIST_PRICE_ESTIMATE"]["minorUnits"].asLong()).isEqualTo(4 * 1380L)
        with(u["lines"].single()) {
            assertThat(this["assigned"].asInt()).isEqualTo(assigned)
            assertThat(this["committed"].asInt()).isEqualTo(assigned + 4)
        }
        // The declared count travels with the price list, so Settings shows it beside the price.
        val again = objectMapper.readTree(
            mockMvc.get("/api/v1/tenant/prices") { signedIn(tenantId) }.andReturn().response.contentAsString,
        )
        assertThat(again["skus"].single { it["skuId"].asText() == "1010020027" }["committedSeats"].asInt()).isEqualTo(assigned + 4)
    }

    @Test
    fun `on a flexible plan unassigned seats are counted but no money is claimed`() {
        val (tenantId, _) = runFixtureScan("unassigned-flexible")
        tenants.updatePlan(tenantId, com.licencereclaim.savings.PlanType.FLEXIBLE, null)
        putSeats(tenantId, "1010020027", """{"seats":100000}""").andExpect { status { isNoContent() } }

        val u = unassigned(tenantId)
        assertThat(u["realisation"].asText()).isEqualTo("NOT_BILLED")
        assertThat(u["unassignedSeats"].asInt()).isGreaterThan(0)
        assertThat(u["monthlyValue"].isNull).describedAs("Google bills Flexible per user").isTrue()
    }

    @Test
    fun `a seat count is refused for an unknown SKU, below zero or absurdly high, and clearing it is idempotent`() {
        val (tenantId, _) = runFixtureScan("unassigned-validation")
        putSeats(tenantId, "999", """{"seats":3}""").andExpect { status { isBadRequest() } }
        putSeats(tenantId, "1010020027", """{"seats":-1}""").andExpect { status { isBadRequest() } }
        putSeats(tenantId, "1010020027", """{"seats":100001}""").andExpect { status { isBadRequest() } }
        putSeats(null, "1010020027", """{"seats":3}""").andExpect { status { isUnauthorized() } }

        putSeats(tenantId, "1010020027", """{"seats":3}""").andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/tenant/commitments/1010020027") { signedIn(tenantId) }.andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/tenant/commitments/1010020027") { signedIn(tenantId) }.andExpect { status { isNoContent() } }
        assertThat(unassigned(tenantId)["lines"]).isEmpty()
        mockMvc.get("/api/v1/tenant/unassigned-seats").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `the price list is empty before any scan, and needs a session`() {
        val tenant = tenants.create("C-settings-price-list-empty", "settings-price-list-empty.test")
        mockMvc.get("/api/v1/tenant/prices") { signedIn(tenant.id) }
            .andExpect { status { isOk() }; jsonPath("$.skus.length()") { value(0) } }
        mockMvc.get("/api/v1/tenant/prices").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `clearing a price override returns the figure to the list price and its provenance to an estimate`() {
        val (tenantId, jobId) = runFixtureScan("override-clear")
        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        mockMvc.delete("/api/v1/tenant/prices/1010020027") { signedIn(tenantId) }
            .andExpect { status { isNoContent() } }

        assertThat(prices.overrides(tenantId)).doesNotContainKey("1010020027")
        val after = savings(tenantId, jobId)
        assertThat(after["realisableNow"]["minorUnits"].asLong()).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        assertThat(after["byProvenance"].has("ADMIN_DECLARED")).isFalse()
    }

    @Test
    fun `clearing an override that does not exist is a 204, and without a session a 401`() {
        val (tenantId, _) = runFixtureScan("override-clear-none")
        mockMvc.delete("/api/v1/tenant/prices/1010020027") { signedIn(tenantId) }
            .andExpect { status { isNoContent() } }
        mockMvc.delete("/api/v1/tenant/prices/1010020027").andExpect { status { isUnauthorized() } }
    }

    /** B19: every accepted SKU id was a new row per tenant, without limit. */
    @Test
    fun `a price override for a SKU neither Google nor our price list has ever named is a 400`() {
        val (tenantId, _) = runFixtureScan("override-unknown-sku")

        mockMvc.put("/api/v1/tenant/prices/not-a-real-sku") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isBadRequest() } }
        assertThat(prices.overrides(tenantId)).doesNotContainKey("not-a-real-sku")
    }

    @Test
    fun `a SKU the tenant holds but no price list covers can still be priced -- that is what overrides are for`() {
        val (tenantId, _) = runFixtureScan("override-unlisted-sku")
        val unlisted = jdbc.sql(
            """select l.sku_id from seat_licence l where l.tenant_id = ?
               and not exists (select 1 from sku_price p where p.sku_id = l.sku_id) limit 1""",
        ).param(tenantId).query(String::class.java).single()

        mockMvc.put("/api/v1/tenant/prices/$unlisted") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }
    }

    /** B15 (Rule 9): an override is attributed to the admin who declared it. */
    @Test
    fun `a price override is attributed to the signed-in admin, not to whoever consented last`() {
        val (tenantId, _) = runFixtureScan("override-who")

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "declarer@api-override-who.test")
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        val declaredBy = jdbc.sql("select declared_by from tenant_sku_price_override where tenant_id = ? and sku_id = '1010020027'")
            .param(tenantId).query(String::class.java).single()
        assertThat(declaredBy).isEqualTo("declarer@api-override-who.test")
    }

    /** The point of this task: declaring a price override changes the already-scanned job's
     *  served figure and flips its provenance, with no rescan involved. */
    @Test
    fun `declaring a price override changes the figure and flips its provenance without a rescan`() {
        val (tenantId, jobId) = runFixtureScan("override")

        val before = savings(tenantId, jobId)
        assertThat(before["realisableNow"]["minorUnits"].asLong()).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        assertThat(before["byProvenance"].has("ADMIN_DECLARED")).isFalse()

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        val after = savings(tenantId, jobId)
        assertThat(after["realisableNow"]["minorUnits"].asLong()).isNotEqualTo(before["realisableNow"]["minorUnits"].asLong())
        // 45 Business Standard dormant seats (40 genuinely dormant + 5 suspended, which are
        // DORMANT by rule 1 and also carry the Standard SKU) move from LIST_PRICE_ESTIMATE
        // (1380) to ADMIN_DECLARED (1000): total drops by 45 * 380 = 17_100 minor.
        assertThat(after["realisableNow"]["minorUnits"].asLong())
            .isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR - 45 * 380)
        assertThat(after["byProvenance"].has("ADMIN_DECLARED")).isTrue()
        assertThat(after["byProvenance"]["ADMIN_DECLARED"]["minorUnits"].asLong()).isEqualTo(45_000L)
        assertThat(after["dormantSeatCount"].asInt()).isEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS)
        // The Frontline Starter seats stay UNPRICED -- the recompute only re-resolves price
        // for the SKU that changed, it does not touch or invent a price for an unrelated one.
        assertThat(after["unpricedDormantSeatCount"].asInt()).isEqualTo(FixtureDomain.EXPECTED_UNPRICED_DORMANT_SEATS)
    }

    /**
     * The committed figure sits next to the dormant figure on the same card. Repricing only
     * the dormant lines could show more money idle than the domain spends in total.
     */
    @Test
    fun `a price override reprices committed monthly spend too, not only the dormant lines`() {
        val (tenantId, jobId) = runFixtureScan("override-committed")

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":2000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        // 204 Business Standard at the declared 2000, the rest at list (see RosterStageTest).
        val job = jobs.find(tenantId, jobId)!!
        assertThat(job.committedMonthlyMinor).isEqualTo(204 * 2000L + 80 * 2200L + 30 * 2530L)
        assertThat(job.unpricedSeatCount).isEqualTo(2)
    }

    /**
     * A scan loads prices when it starts and takes a while. An override declared meanwhile
     * used to be applied to neither the running scan nor the previous one: a 204 for a price
     * that showed up nowhere until the next rescan.
     */
    @Test
    fun `a price override declared while a scan is running reaches that scan's figures`() {
        seedPrices()
        val tenant = tenants.create("C-api-override-midscan", "api-override-midscan.test")
        val declaringClient = object : GoogleWorkspaceClient by FixtureDomain.client {
            var declared = false
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
                if (!declared) {
                    declared = true
                    mockMvc.put("/api/v1/tenant/prices/1010020027") {
                        signedIn(tenant.id)
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
                    }.andExpect { status { isNoContent() } }
                }
                return FixtureDomain.client.getUserUsageReport(date, parameters)
            }
        }

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, declaringClient, FixtureDomain.TODAY)

        val figures = savings(tenant.id, job.id)
        assertThat(figures["byProvenance"]["ADMIN_DECLARED"]["minorUnits"].asLong()).isEqualTo(45_000L)
        assertThat(jobs.find(tenant.id, job.id)!!.committedMonthlyMinor).isEqualTo(204 * 1000L + 80 * 2200L + 30 * 2530L)
    }

    /**
     * Item 2 of the batch-2 fix wave: before this fix, a currency mismatch was accepted
     * (204), persisted, then silently dropped by [com.licencereclaim.pricing.PricingEngine]'s
     * own currency guard -- the admin saw success for an override that never took effect.
     * FixtureDomain's tenant is EUR (the migration default); declaring a USD override for it
     * must be rejected outright, not accepted and quietly ignored.
     */
    @Test
    fun `a price override in the wrong currency is rejected, not silently ignored`() {
        val (tenantId, _) = runFixtureScan("wrong-currency")

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"USD"}"""
        }.andExpect { status { isBadRequest() } }

        assertThat(prices.overrides(tenantId)).doesNotContainKey("1010020027")
    }

    @Test
    fun `a negative price override is rejected as 400, not a 500 from Money's own invariant`() {
        val (tenantId, _) = runFixtureScan("negative-price")

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":-100,"currency":"EUR"}"""
        }.andExpect { status { isBadRequest() } }

        assertThat(prices.overrides(tenantId)).doesNotContainKey("1010020027")
    }

    /**
     * No real Workspace seat costs anywhere near this. An unbounded value overflowed the
     * savings sum (`Math.addExact`) on the next read, so every savings and renewal-plan
     * request -- and every later scan -- failed until the override was changed.
     */
    @Test
    fun `an implausibly large price override is rejected as 400 and never stored`() {
        val (tenantId, jobId) = runFixtureScan("huge-price")

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":9000000000000000000,"currency":"EUR"}"""
        }.andExpect { status { isBadRequest() } }

        assertThat(prices.overrides(tenantId)).doesNotContainKey("1010020027")
        mockMvc.get("/api/v1/scans/$jobId/savings") { signedIn(tenantId) }
            .andExpect { status { isOk() } }
    }

    @Test
    fun `a price override declared before any scan has run is accepted and simply has nothing to recompute yet`() {
        seedPrices()
        val tenant = tenants.create("C-settings-no-scan", "settings-no-scan.test")

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }
    }

    /**
     * Fix round finding 2 (Important): the override write and its recompute must be one
     * transaction. Forces `saveSavingsLines` -- the last step of the recompute -- to throw,
     * and asserts the just-declared override was rolled back too, rather than left durably
     * stored while `savings_line` kept serving the stale figure it was supposed to replace.
     */
    @Test
    fun `a recompute failure rolls back the price override too, leaving nothing inconsistent`() {
        val (tenantId, jobId) = runFixtureScan("override-rollback")
        val before = savings(tenantId, jobId)

        doThrow(RuntimeException("boom -- forced failure during recompute"))
            .whenever(results).saveSavingsLines(any(), any(), any(), any())

        // Nothing in ApiExceptionHandler maps a bare RuntimeException, so it propagates out of
        // the whole MockMvc dispatch rather than resolving to a response -- the assertion that
        // matters is what happened to the data, not the exact transport-level shape of the
        // failure.
        assertThrows<Exception> {
            mockMvc.put("/api/v1/tenant/prices/1010020027") {
                signedIn(tenantId)
                contentType = MediaType.APPLICATION_JSON
                content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
            }
        }

        // The override itself must not be durably stored -- the whole write rolled back with
        // the recompute step that failed after it.
        assertThat(prices.overrides(tenantId)).doesNotContainKey("1010020027")

        // And the served figure is untouched, exactly as if the request had never happened.
        val after = savings(tenantId, jobId)
        assertThat(after["realisableNow"]["minorUnits"].asLong())
            .isEqualTo(before["realisableNow"]["minorUnits"].asLong())
        assertThat(after["byProvenance"].has("ADMIN_DECLARED")).isFalse()
    }

    @Test
    fun `updating a price with no authenticated tenant is 401`() {
        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `updating a price with a stale session -- tenant no longer exists -- is 401`() {
        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            signedIn(UUID.randomUUID())
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isUnauthorized() } }
    }

    // ---- Rule 8, made mechanical ----

    /**
     * Rule 8 (CLAUDE.md: nothing changes without the admin's explicit approval; today no Google
     * write exists), asserted for these settings against the live handler
     * mapping rather than a source grep -- this covers anything Spring actually routes, not
     * just what a text search happens to find.
     *
     * **One exception since 2026-09-24, and it is exact.** `DELETE /api/v1/tenant` on
     * [DisconnectController] deletes *this app's copy* of the customer's data -- which a customer
     * is entitled to ask for, and which no privacy policy could promise before it existed. It
     * makes no call to Directory, Licensing or Reports and cannot touch a user or licence in
     * their Workspace; Rule 8 is about the customer's Workspace. So the guard now allows exactly
     * that one mapping, identified by path AND controller, and nothing else: a second DELETE, the
     * same controller at another path, or another controller at this path all still fail.
     *
     * **A second, since 2026-09-27 (audit B20):** `DELETE /api/v1/tenant/prices/{skuId}` removes
     * a price the admin declared to us, returning that SKU to the list price. Also only this
     * app's data; named by path and controller in the same way.
     */
    @Test
    fun `the only destructive endpoint is disconnect, which deletes our data and never theirs`() {
        val deletes = handlerMapping.handlerMethods.entries
            .filter { (info, _) -> RequestMethod.DELETE in info.methodsCondition.methods }
            .map { (info, handler) -> handler.beanType.simpleName to info.patternValues }

        assertThat(deletes).containsExactlyInAnyOrder(
            "DisconnectController" to setOf("/api/v1/tenant"),
            // B20: withdraws a price the admin declared to us. Our own setting, like disconnect.
            "TenantSettingsController" to setOf("/api/v1/tenant/prices/{skuId}"),
            // Feature 13 (2026-10-05): withdraws a seat count the admin declared to us. Our own setting.
            "TenantSettingsController" to setOf("/api/v1/tenant/commitments/{skuId}"),
            // Agent step 1: forgets a preference the admin gave the agent. Our own setting.
            "AgentController" to setOf("/api/v1/agent/preferences/{id}"),
        )
    }

    /** Guards the other half of "no destructive endpoint": the settings writes on
     *  [TenantSettingsController] are the only `@PutMapping`s, named here by path so a new one
     *  is a deliberate edit. The third (monitoring, 2026-09-25) switches our own weekly rescan
     *  on or off; the fourth (currency, 2026-09-30) declares the tenant's billing currency (the
     *  change digest's switch was removed with the digest, 2026-10-28). Like the first two they
     *  write only this app's settings, never the Workspace. */
    @Test
    fun `exactly ten PUT handler methods exist, each one named here`() {
        val putHandlers = handlerMapping.handlerMethods.entries
            .filter { (info, _) -> RequestMethod.PUT in info.methodsCondition.methods }
            .map { (info, handler) -> handler.beanType.simpleName to info.patternValues.single() }
        assertThat(putHandlers).containsExactlyInAnyOrder(
            "TenantSettingsController" to "/api/v1/tenant/plan",
            "TenantSettingsController" to "/api/v1/tenant/prices/{skuId}",
            "TenantSettingsController" to "/api/v1/tenant/monitoring",
            "TenantSettingsController" to "/api/v1/tenant/currency",
            // Feature 13 (2026-10-05): the seats the admin's invoice says they pay for. Our own setting.
            "TenantSettingsController" to "/api/v1/tenant/commitments/{skuId}",
            // Agent step 1: a finding's snooze or ignore, a routine's switch, the agent's settings.
            // All the agent's own state; nothing reaches the Workspace.
            "AgentController" to "/api/v1/agent/findings/{id}/state",
            "AgentController" to "/api/v1/agent/routines/{kind}",
            "AgentController" to "/api/v1/agent/settings",
            // Agent step 3a: the admin answered "your domain as I see it". A timestamp of ours.
            "AgentController" to "/api/v1/agent/profile/answered",
            // Scheduled actions (2026-11-21): the date of an approval the admin already made, or `null` to run it now. It writes
            // only the proposal row; the change itself reaches Google only through ActionExecutor, as every approval does.
            "AgentController" to "/api/v1/agent/proposals/{id}/schedule",
        )
    }
}
