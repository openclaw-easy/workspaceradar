package com.licencereclaim.savings

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The seeded list prices are Google's annual-commitment rates (confirmed 2026-10-02), so the
 * note says which plan an estimate is priced at and which way it errs for this tenant. It must
 * never again say the list price overstates an annual plan, and never scale a figure up.
 */
class SavingsLabelsTest {

    @Test
    fun `an annual tenant is told the estimate matches their plan, with no overstatement warning`() {
        assertThat(SavingsLabels.listPriceNote(PlanType.ANNUAL_COMMITMENT))
            .isEqualTo("Estimates use Google's annual-commitment list price, which matches the plan you declared.")
    }

    @Test
    fun `a flexible tenant is told the estimate is low, because flexible costs more per seat`() {
        assertThat(SavingsLabels.listPriceNote(PlanType.FLEXIBLE))
            .isEqualTo(
                "Estimates use Google's annual-commitment list price. The Flexible plan costs more per seat, " +
                    "so the real amounts are likely higher than shown.",
            )
    }

    @Test
    fun `an undeclared plan is told which list price was used, and what Flexible would mean`() {
        assertThat(SavingsLabels.listPriceNote(PlanType.UNKNOWN))
            .isEqualTo(
                "Estimates use Google's annual-commitment list price. If you're on the Flexible plan, " +
                    "the real amounts are likely higher than shown.",
            )
    }

    @Test
    fun `no plan is ever told the list price overstates its cost`() {
        PlanType.entries.forEach {
            assertThat(SavingsLabels.listPriceNote(it)).doesNotContainIgnoringCase("overstate")
                .doesNotContainIgnoringCase("lower")
        }
    }
}
