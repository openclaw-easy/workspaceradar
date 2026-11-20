package com.licencereclaim.scan

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.util.UUID

/** Ruling 274: a SKU with a declared rate or an open add-on finding stays in Settings while the latest scan does not show it. */
class DomainLicenceServiceTest : AgentTestBase() {
    @Autowired lateinit var licences: DomainLicenceService
    @Autowired lateinit var prices: SkuPriceRepository

    private val sku = "1010380002"
    private val holder = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-dormant-0@") }

    private fun client(held: Boolean = true, unread: Boolean = false): FakeGoogleWorkspaceClient {
        val full = ActivitySignalMapper().parameterNames()
        return FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                if (held && !unread) listOf(LicenceAssignment(holder.primaryEmail, "101038", sku, "AppSheet Enterprise Standard")) else emptyList(),
                AddOnProducts.IDS.associateWith { if (unread && it == "101038") AddOnRead.UNREAD else AddOnRead.READ },
            ),
        )
    }

    private fun tenant(tag: String, declared: Long?): UUID {
        seedPrices()
        val t = tenants.create("C-dls-$tag", "dls-$tag.test")
        declared?.let { prices.upsertOverride(t.id, sku, Money(it, Currency.EUR), "admin@dls-$tag.test") }
        return t.id
    }

    private fun scan(t: UUID, c: FakeGoogleWorkspaceClient) = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, c, FixtureDomain.TODAY)

    @Test
    fun `a declared add-on rate whose product is unread stays listed, not seen, with its reason`() {
        val t = tenant("rate-unread", declared = 900)
        scan(t, client())
        scan(t, client(unread = true))
        val row = licences.licences(tenants.find(t)!!).single { it.skuId == sku }
        assertThat(row.seenOnLatestScan).isFalse()
        assertThat(row.notSeen).isEqualTo(NotSeenReason.PRODUCT_UNREAD)
        assertThat(row.declaredPrice).isEqualTo(Money(900, Currency.EUR))
        assertThat(row.committedSeats).isNull()
        assertThat(row.productId).isEqualTo("101038")
        assertThat(licences.unassigned(tenants.find(t)!!).lines.map { it.skuId }).describedAs("never in the unassigned figure").doesNotContain(sku)

        val body = objectMapper.readTree(mockMvc.get("/api/v1/tenant/prices") { signedIn(t) }.andReturn().response.contentAsString)
        val dto = body["skus"].single { it["skuId"].asText() == sku }
        assertThat(dto["seenOnLatestScan"].asBoolean()).isFalse()
        assertThat(dto["notSeen"].asText()).isEqualTo("PRODUCT_UNREAD")
        assertThat(dto["productName"].asText()).isEqualTo("AppSheet")
        assertThat(dto["seatsDeclarable"].asBoolean()).isFalse()
        assertThat(dto["seatCount"].asInt()).isZero()
    }

    @Test
    fun `an open add-on finding's unpriced SKU stays listed while its product is unread`() {
        val t = tenant("finding-unread", declared = null)
        scan(t, client())
        scan(t, client(unread = true))
        val row = licences.licences(tenants.find(t)!!).single { it.skuId == sku }
        assertThat(row.notSeen).isEqualTo(NotSeenReason.PRODUCT_UNREAD)
        assertThat(row.declaredPrice).isNull()
    }

    @Test
    fun `a declared rate for an add-on the domain no longer holds is listed as not held`() {
        val t = tenant("rate-gone", declared = 900)
        scan(t, client())
        scan(t, client(held = false))
        val row = licences.licences(tenants.find(t)!!).single { it.skuId == sku }
        assertThat(row.notSeen).isEqualTo(NotSeenReason.NOT_HELD)
        assertThat(row.seenOnLatestScan).isFalse()
    }

    @Test
    fun `a read add-on is listed as seen, with no reason`() {
        val t = tenant("seen", declared = 900)
        scan(t, client())
        val row = licences.licences(tenants.find(t)!!).single { it.skuId == sku }
        assertThat(row.seenOnLatestScan).isTrue()
        assertThat(row.notSeen).isNull()
        assertThat(row.assigned).isEqualTo(1)
    }

    /** The fixture with every Workspace seat on Business Standard: Business Plus, and its Archived User SKU, are not held. */
    private val standardOnly = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
        override fun listLicenceAssignments(): List<LicenceAssignment> =
            FixtureDomain.client.listLicenceAssignments().map { it.copy(skuId = "1010020028", skuName = "Google Workspace Business Standard") }
    }

    @Test
    fun `a declared rate for a Workspace edition no longer held stays listed as not held, with its rate (Task 2)`() {
        val t = tenant("ws-gone", declared = null)
        prices.upsertOverride(t, "1010020025", Money(2500, Currency.EUR), "admin@dls-ws-gone.test")
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, standardOnly, FixtureDomain.TODAY)
        val row = licences.licences(tenants.find(t)!!).single { it.skuId == "1010020025" }
        assertThat(row.seenOnLatestScan).isFalse()
        assertThat(row.notSeen).isEqualTo(NotSeenReason.NOT_HELD)
        assertThat(row.declaredPrice).describedAs("the rate stays visible").isEqualTo(Money(2500, Currency.EUR))
        assertThat(row.archivedUserOption).isFalse()
    }

    @Test
    fun `a declared Archived User rate whose edition is no longer held sits with the Archived User rows (Task 2)`() {
        val t = tenant("au-stale", declared = null)
        // Business Plus's Archived User SKU: offered only while Plus is held, and Plus is gone.
        prices.upsertOverride(t, "1010340003", Money(400, Currency.EUR), "admin@dls-au-stale.test")
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, standardOnly, FixtureDomain.TODAY)
        val rows = licences.licences(tenants.find(t)!!)
        assertThat(rows.filter { it.archivedUserOption }.map { it.skuId }).describedAs("the held edition's option, and the stale rate")
            .containsExactlyInAnyOrder("1010340006", "1010340003")
        val stale = rows.single { it.skuId == "1010340003" }
        assertThat(stale.skuName).isEqualTo("Google Workspace Business Plus - Archived User")
        assertThat(stale.declaredPrice).isEqualTo(Money(400, Currency.EUR))
        assertThat(stale.addOn).isTrue()
    }
}
