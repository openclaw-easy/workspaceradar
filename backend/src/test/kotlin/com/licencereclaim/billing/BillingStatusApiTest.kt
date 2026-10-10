package com.licencereclaim.billing

import com.licencereclaim.api.dto.toDto
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

class BillingStatusApiTest : BillingTestBase() {

    private fun billingOf(tenantId: java.util.UUID) = objectMapper.readTree(
        mockMvc.get("/api/v1/billing") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    @Test
    fun `no session is a 401`() {
        mockMvc.get("/api/v1/billing").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `a domain with no finished scan is free, with no tier yet, and sees the four prices`() {
        val tenant = tenants.create("C-noscan", "noscan.test")
        val body = billingOf(tenant.id)
        assertThat(body["enabled"].asBoolean()).isTrue()
        assertThat(body["paid"].asBoolean()).isFalse()
        assertThat(body["tier"].isNull).isTrue()
        assertThat(body["licensedUsers"].isNull).isTrue()
        assertThat(body["nextFreeScanAt"].isNull).isTrue()
        assertThat(body["chargesFrom"].isNull).isTrue()
        assertThat(body["prices"].map { it["lookupKey"].asText() to it["amount"]["minorUnits"].asLong() }).containsExactly(
            "wr_small_month" to 500L, "wr_small_year" to 5000L, "wr_business_month" to 1500L, "wr_business_year" to 15000L,
        )
        assertThat(body["prices"].all { it["amount"]["currency"].asText() == "EUR" }).isTrue()
    }

    @Test
    fun `a free domain's tier, why, and when its next free scan is`() {
        val started = Instant.now().minus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS)
        val (tenant, _) = tenantWithScan("small18", licensedUsers = 18, startedAt = started)
        val body = billingOf(tenant.id)
        assertThat(body["tier"].asText()).isEqualTo("SMALL")
        assertThat(body["licensedUsers"].asInt()).isEqualTo(18)
        assertThat(Instant.parse(body["nextFreeScanAt"].asText())).isEqualTo(started.plus(Duration.ofDays(30)))
    }

    @Test
    fun `26 licensed users is Business`() {
        val (tenant, _) = tenantWithScan("biz26", licensedUsers = 26)
        assertThat(billingOf(tenant.id)["tier"].asText()).isEqualTo("BUSINESS")
    }

    @Test
    fun `a paying domain sees its subscription, traceable to the Stripe object`() {
        val (tenant, _) = tenantWithScan("payer", licensedUsers = 4)
        val sub = subscribe(tenant.googleCustomerId, lookupKey = "wr_small_year")
        val body = billingOf(tenant.id)
        assertThat(body["paid"].asBoolean()).isTrue()
        assertThat(body["status"].asText()).isEqualTo("active")
        assertThat(body["subscribedTier"].asText()).isEqualTo("SMALL")
        assertThat(body["interval"].asText()).isEqualTo("YEAR")
        assertThat(Instant.parse(body["currentPeriodEnd"].asText())).isEqualTo(sub.currentPeriodEnd!!.truncatedTo(ChronoUnit.MICROS))
        assertThat(body["cancelAtPeriodEnd"].asBoolean()).isFalse()
        assertThat(body["nextFreeScanAt"].isNull).isTrue()
    }

    @Test
    fun `a complimentary domain is paid, with no subscription`() {
        val tenant = tenants.create("C-comp-1", "comp.test")
        val body = billingOf(tenant.id)
        assertThat(body["paid"].asBoolean()).isTrue()
        assertThat(body["complimentary"].asBoolean()).isTrue()
        assertThat(body["status"].isNull).isTrue()
    }

    @Test
    fun `a lapsed subscription is free again`() {
        val (tenant, _) = tenantWithScan("lapsed", licensedUsers = 3)
        subscribe(tenant.googleCustomerId, status = "canceled", periodEnd = Instant.now().minus(Duration.ofDays(1)))
        assertThat(billingOf(tenant.id)["paid"].asBoolean()).isFalse()
    }

    @Test
    fun `while the 30 days' notice runs, the day charges start is reported`() {
        val tenant = tenants.create("C-notice", "notice.test")
        val beforeCharges = Instant.parse("2025-12-15T09:00:00Z") // billing.charges-from is 2026-01-01

        val status = billing.status(tenant, beforeCharges)

        assertThat(status.toDto().chargesFrom).isEqualTo(LocalDate.of(2026, 1, 1))
        assertThat(status.active).isFalse()
        assertThat(status.paid).isTrue()
        assertThat(billing.status(tenant, Instant.parse("2026-01-01T00:00:00Z")).chargesFrom).isNull()
    }
}
