package com.licencereclaim.scan

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put

/** Spec 2026-11-19 §3: the add-on read is stored per scan, priced only by the admin, and can never fail a scan or move its figure. */
class AddOnStageTest : ApiTestBase() {
    @Autowired lateinit var addOns: AddOnRepository
    @Autowired lateinit var prices: SkuPriceRepository
    @Autowired lateinit var recompute: SavingsRecomputeService
    @Autowired lateinit var evidenceRepo: com.licencereclaim.persistence.EvidenceRepository

    private val users = FixtureDomain.client.listUsers()
    private val appSheetSku = "1010380002"
    private val voiceSku = "1010330003"

    private fun domain(listing: AddOnListing): FakeGoogleWorkspaceClient {
        val full = ActivitySignalMapper().parameterNames()
        return FakeGoogleWorkspaceClient(
            users, FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = listing,
        )
    }

    private fun listing(unread: Set<String> = emptySet()) = AddOnListing(
        listOf(
            LicenceAssignment(users[0].primaryEmail.uppercase(), "101038", appSheetSku, "AppSheet Enterprise Standard"),
            LicenceAssignment(users[1].primaryEmail, "101033", voiceSku, "Google Voice Starter"),
            LicenceAssignment("gone@nowhere.test", "101038", appSheetSku, "AppSheet Enterprise Standard"),
        ),
        AddOnProducts.IDS.associateWith { if (it in unread) AddOnRead.UNREAD else AddOnRead.READ },
    )

    @Test
    fun `a scan stores each add-on a seat holds, priced only by the admin's override, and its figure does not move`() {
        seedPrices()
        val tenant = tenants.create("C-addon-store", "addon-store.test")
        prices.upsertOverride(tenant.id, appSheetSku, Money(900, Currency.EUR), "admin@addon-store.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(listing()), FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        val scan = addOns.scan(tenant.id, job.id)!!
        assertThat(scan.fetched).isTrue()
        assertThat(scan.unmatchedAssignments).isEqualTo(1)
        // Ruling 188: recorded where UNMATCHED_SKU_IN_SCAN reads the roster's, in a row of its own.
        val unmatched = evidenceRepo.all(tenant.id, job.id).filter { it.endpoint == RosterStage.UNMATCHED_EVIDENCE_ENDPOINT && it.responseBody.contains("gone@nowhere.test") }
        assertThat(unmatched).singleElement().satisfies({
            assertThat(it.api).isEqualTo("licensing")
            assertThat(it.responseBody).contains("\"skuId\": \"$appSheetSku\"").contains("\"excludedCount\": 1")
        })
        val lines = addOns.licences(tenant.id, job.id).associateBy { it.skuId }
        assertThat(lines.getValue(appSheetSku).seatId).isEqualTo(ReclamationCalculator.seatIdFor(tenant.id, users[0].id))
        assertThat(lines.getValue(appSheetSku).monthlyAmountMinor).isEqualTo(900L)
        assertThat(lines.getValue(appSheetSku).provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
        assertThat(lines.getValue(voiceSku).provenance).describedAs("no list price is seeded").isEqualTo(PriceProvenance.UNPRICED)
        assertThat(results.savingsLines(tenant.id, job.id).sumOf { it.monthlyAmount?.minorUnits ?: 0 }).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }

    @Test
    fun `a failing add-on read is recorded as could not check, and the scan and its figure are untouched`() {
        seedPrices()
        val tenant = tenants.create("C-addon-fail", "addon-fail.test")
        val failing = object : GoogleWorkspaceClient by domain(listing()) {
            override fun listAddOnAssignments(): AddOnListing = throw IllegalStateException("boom")
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, failing, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(addOns.scan(tenant.id, job.id)!!.fetched).isFalse()
        assertThat(addOns.scan(tenant.id, job.id)!!.unavailableReason).isEqualTo("ADDON_STAGE_ERROR")
        assertThat(addOns.licences(tenant.id, job.id)).isEmpty()
        assertThat(results.savingsLines(tenant.id, job.id).sumOf { it.monthlyAmount?.minorUnits ?: 0 }).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }

    @Test
    fun `an unread product is recorded as unread, and its assignments are not stored`() {
        seedPrices()
        val tenant = tenants.create("C-addon-unread", "addon-unread.test")
        val partial = AddOnListing(listing().assignments.filter { it.productId != "101038" }, listing(unread = setOf("101038")).readByProduct)
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(partial), FixtureDomain.TODAY)
        assertThat(addOns.scan(tenant.id, job.id)!!.unreadProducts).containsExactly("101038")
        assertThat(addOns.licences(tenant.id, job.id).map { it.productId }).containsExactly("101033")
    }

    @Test
    fun `an override declared after the scan reprices its add-on lines`() {
        seedPrices()
        val tenant = tenants.create("C-addon-reprice", "addon-reprice.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(listing()), FixtureDomain.TODAY)
        recompute.applyPriceOverride(tenant.id, voiceSku, Money(1000, Currency.EUR), "admin@addon-reprice.test")
        val voice = addOns.licences(tenant.id, job.id).single { it.skuId == voiceSku }
        assertThat(voice.monthlyAmountMinor).isEqualTo(1000L)
        assertThat(voice.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
    }

    @Test
    fun `Settings lists every add-on SKU found and accepts a price for one`() {
        seedPrices()
        val tenant = tenants.create("C-addon-settings", "addon-settings.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(listing()), FixtureDomain.TODAY)
        val body = objectMapper.readTree(mockMvc.get("/api/v1/tenant/prices") { signedIn(tenant.id) }.andReturn().response.contentAsString)
        assertThat(body["skus"].map { it["skuId"].asText() }).contains(appSheetSku, voiceSku)
        mockMvc.put("/api/v1/tenant/prices/$voiceSku") {
            signedIn(tenant.id); contentType = org.springframework.http.MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":700,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }
    }

    @Test
    fun `a seat count for an add-on SKU is refused, and Settings does not offer one (final review I2)`() {
        seedPrices()
        val tenant = tenants.create("C-addon-commit", "addon-commit.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(listing()), FixtureDomain.TODAY)

        val refused = mockMvc.put("/api/v1/tenant/commitments/$appSheetSku") {
            signedIn(tenant.id); contentType = org.springframework.http.MediaType.APPLICATION_JSON
            content = """{"seats":5}"""
        }.andExpect { status { isBadRequest() } }.andReturn().response.contentAsString
        assertThat(objectMapper.readTree(refused)["error"].asText()).contains("add-on").contains(appSheetSku)
        assertThat(prices.commitments(tenant.id)).doesNotContainKey(appSheetSku)

        val body = objectMapper.readTree(mockMvc.get("/api/v1/tenant/prices") { signedIn(tenant.id) }.andReturn().response.contentAsString)
        val bySku = body["skus"].associateBy { it["skuId"].asText() }
        assertThat(bySku.getValue(appSheetSku)["seatsDeclarable"].asBoolean()).isFalse()
        assertThat(bySku.getValue(voiceSku)["seatsDeclarable"].asBoolean()).isFalse()
        assertThat(bySku.getValue("1010020027")["seatsDeclarable"].asBoolean()).isTrue()
    }

    @Test
    fun `a seat count already stored for an add-on SKU makes no unassigned claim, whatever a later scan read`() {
        seedPrices()
        val tenant = tenants.create("C-addon-unassigned", "addon-unassigned.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(listing()), FixtureDomain.TODAY)
        prices.upsertOverride(tenant.id, appSheetSku, Money(900, Currency.EUR), "admin@addon-unassigned.test")
        // Stored behind the endpoint's back: the guard in the computation must not depend on the PUT's.
        prices.upsertCommitment(tenant.id, appSheetSku, 5)
        // AppSheet unread on the next scan, Voice read: the newest add-on scan has no AppSheet row.
        val partial = AddOnListing(listing().assignments.filter { it.productId != "101038" }, listing(unread = setOf("101038")).readByProduct)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, domain(partial), FixtureDomain.TODAY)

        val u = objectMapper.readTree(mockMvc.get("/api/v1/tenant/unassigned-seats") { signedIn(tenant.id) }.andReturn().response.contentAsString)
        assertThat(u["lines"].map { it["skuId"].asText() }).doesNotContain(appSheetSku)
        assertThat(u["unassignedSeats"].asInt()).isZero()
    }
}
