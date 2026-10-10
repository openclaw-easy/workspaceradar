package com.licencereclaim.savings

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Since 2026-10-10 a FLEXIBLE tenant is priced at Google's Flexible list price and every other
 * tenant at the annual-commitment one, so the note says which plan an estimate is priced at and
 * which way it errs for this tenant. It must never say the list price overstates, never scale a
 * figure up, and never again tell a Flexible tenant its figure is low when it is not.
 */
class SavingsLabelsTest {

    @Test
    fun `an annual tenant is told the estimate matches their plan, with no overstatement warning`() {
        assertThat(SavingsLabels.listPriceNote(PlanType.ANNUAL_COMMITMENT))
            .isEqualTo("Estimates use Google's annual-commitment list price, which matches the plan you declared.")
    }

    @Test
    fun `a flexible tenant is told the estimate uses the Flexible price and matches their plan`() {
        assertThat(SavingsLabels.listPriceNote(PlanType.FLEXIBLE))
            .isEqualTo("Estimates use Google's Flexible-plan list price, which matches the plan you declared.")
            .doesNotContain("higher than shown")
            .doesNotContain("annual-commitment")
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
