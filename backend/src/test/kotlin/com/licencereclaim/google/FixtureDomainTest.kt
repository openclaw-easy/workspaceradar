package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Asserts the fixture's own composition and arithmetic, independently of the calculator that
 * consumes it. A cohort-count typo that happens to preserve the grand total would pass the
 * gross-total assertions below but fail here, naming exactly which cohort moved.
 */
class FixtureDomainTest {

    @Test
    fun `the fixture has the documented shape`() {
        assertThat(FixtureDomain.client.listUsers()).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(FixtureDomain.client.listLicenceAssignments()).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `every sampled date returns data`() {
        FixtureDomain.sampleDates.forEach { date ->
            assertThat(FixtureDomain.client.getUserUsageReport(date, listOf("accounts:last_login_time")).hasData)
                .`as`("report for %s", date).isTrue()
        }
    }

    @Test
    fun `the per-SKU seat counts match the documented composition`() {
        val bySku = FixtureDomain.client.listLicenceAssignments().groupingBy { it.skuId }.eachCount()

        assertThat(bySku)
            .containsEntry("1010020027", 204) // Business Standard: 151+40+5+4+3+1
            .containsEntry("1010020020", 80) // Business Plus: 70+10
            .containsEntry("1010020025", 30) // Enterprise Standard: 24+3+3
            .containsEntry("1010020030", 2) // Frontline Starter: 2
    }

    @Test
    fun `the seat ids group into the documented cohorts by prefix`() {
        val cohorts = FixtureDomain.client.listUsers()
            .map { it.id.substringBeforeLast("-") }
            .groupingBy { it }
            .eachCount()

        assertThat(cohorts).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "bs-active" to 151,
                "bs-dormant" to 40,
                "bs-suspended" to 5,
                "bs-unknown" to 4,
                "bs-gmail-active" to 3,
                "bs-count-active" to 1,
                "bp-active" to 70,
                "bp-dormant" to 10,
                "ent-active" to 24,
                "ent-dormant" to 3,
                "ent-new" to 3,
                "fl-dormant" to 2,
            ),
        )
    }

    @Test
    fun `the cohort counts sum to the documented total`() {
        val cohortSum = 151 + 40 + 5 + 4 + 3 + 1 + 70 + 10 + 24 + 3 + 3 + 2
        assertThat(cohortSum).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(FixtureDomain.client.listUsers()).hasSize(cohortSum)
    }

    @Test
    fun `the priced-dormant arithmetic derives the expected realisable figure`() {
        // 40 dormant + 5 suspended Business Standard @ 1380, 10 dormant Business Plus @ 2200,
        // 3 dormant Enterprise Standard @ 2530. Frontline's 2 dormant seats are unpriced.
        assertThat(40 * 1380L + 10 * 2200L + 3 * 2530L + 5 * 1380L)
            .isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }
}
