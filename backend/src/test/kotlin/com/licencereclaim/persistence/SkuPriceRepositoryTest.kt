package com.licencereclaim.persistence

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/** Ruling 274: Settings' add-on rows come from the newest finished scan's add-on read, and only the products it read. */
class SkuPriceRepositoryTest : ApiTestBase() {
    @Autowired lateinit var prices: SkuPriceRepository
    @Autowired lateinit var addOns: AddOnRepository

    private val sku = "1010380002"
    private val holder = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-dormant-0@") }

    /** [read]: what Licensing made of AppSheet; [failing]: the whole add-on read throws, so the stage records it not fetched. */
    private fun client(read: AddOnRead = AddOnRead.READ, held: Boolean = true, failing: Boolean = false): GoogleWorkspaceClient {
        val full = ActivitySignalMapper().parameterNames()
        val fake = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                if (read == AddOnRead.READ && held) listOf(LicenceAssignment(holder.primaryEmail, "101038", sku, "AppSheet Enterprise Standard")) else emptyList(),
                AddOnProducts.IDS.associateWith { if (it == "101038") read else AddOnRead.READ },
            ),
        )
        if (!failing) return fake
        return object : GoogleWorkspaceClient by fake {
            override fun listAddOnAssignments(): AddOnListing = throw IllegalStateException("add-on read failed")
        }
    }

    private fun tenantScannedWith(tag: String, vararg clients: GoogleWorkspaceClient): UUID {
        seedPrices()
        val tenant = tenants.create("C-skuprice-$tag", "skuprice-$tag.test")
        clients.forEach { orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, it, FixtureDomain.TODAY) }
        return tenant.id
    }

    @Test
    fun `a read add-on is listed with its seats`() {
        val t = tenantScannedWith("read", client())
        assertThat(prices.domainSkus(t).single { it.skuId == sku }.seatCount).isEqualTo(1)
    }

    @Test
    fun `the newest add-on read lists no product it could not read, unread or not readable`() {
        for (read in listOf(AddOnRead.UNREAD, AddOnRead.NOT_READABLE)) {
            val t = tenantScannedWith("unread-${read.name.lowercase()}", client(), client(read = read))
            assertThat(prices.domainSkus(t).map { it.skuId }).describedAs("$read").doesNotContain(sku)
        }
    }

    @Test
    fun `an add-on read that did not run lists no add-on, and never an older scan's`() {
        val t = tenantScannedWith("failed", client(), client(failing = true))
        assertThat(addOns.latestFinishedScan(t)!!.fetched).isFalse()
        assertThat(prices.domainSkus(t).map { it.skuId }).doesNotContain(sku)
    }

    @Test
    fun `the newest product of an add-on SKU is the one its newest row names`() {
        val t = tenantScannedWith("product", client())
        assertThat(addOns.latestProductIds(t)).containsEntry(sku, "101038")
    }
}
