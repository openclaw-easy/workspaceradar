package com.licencereclaim.guides

import com.licencereclaim.persistence.ListPriceSeeder
import com.licencereclaim.pricing.ListPricePlan
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate

class CalculatorTest {

    private val prices = GuidePrices(
        Edition.entries.flatMap { edition ->
            val (annual, flexible) = when (edition) {
                Edition.STARTER -> 680L to 810L
                Edition.STANDARD -> 1360L to 1620L
                Edition.PLUS -> 2110L to 2530L
            }
            listOf(row(edition, annual, ListPricePlan.ANNUAL), row(edition, flexible, ListPricePlan.FLEXIBLE))
        },
    )

    @Test
    fun `no parameters is the empty form, and so are unrelated ones such as a campaign tag`() {
        assertThat(Calculator.parse(emptyMap())).isEqualTo(Calculator.Parsed.Empty)
        assertThat(Calculator.parse(mapOf("utm_source" to "newsletter"))).isEqualTo(Calculator.Parsed.Empty)
    }

    @Test
    fun `a full question parses, and a blank idle count means none`() {
        val parsed = Calculator.parse(mapOf("users" to " 25 ", "edition" to "plus", "plan" to "flexible", "idle" to ""))
        assertThat(parsed).isEqualTo(Calculator.Parsed.Valid(Calculator.Input(25, Edition.PLUS, ListPricePlan.FLEXIBLE, 0)))
    }

    @ParameterizedTest
    @CsvSource(
        "0, standard, annual, 0, USERS",
        "301, standard, annual, 0, USERS",
        "ten, standard, annual, 0, USERS",
        "10, enterprise, annual, 0, EDITION",
        "10, standard, monthly, 0, PLAN",
        "10, standard, annual, 11, IDLE",
        "10, standard, annual, -1, IDLE",
    )
    fun `anything outside the question it can answer is an error, never a guess`(
        users: String,
        edition: String,
        plan: String,
        idle: String,
        error: Calculator.Error,
    ) {
        val parsed = Calculator.parse(mapOf("users" to users, "edition" to edition, "plan" to plan, "idle" to idle))
        assertThat(parsed).isEqualTo(Calculator.Parsed.Invalid(error))
    }

    @Test
    fun `on the annual plan, cost per month and year, idle seats priced, no switch suggested`() {
        val r = Calculator.compute(Calculator.Input(25, Edition.STANDARD, ListPricePlan.ANNUAL, 3), prices)

        assertThat(r.perUserMinor).isEqualTo(1360)
        assertThat(r.monthlyMinor).isEqualTo(25 * 1360L)
        assertThat(r.yearlyMinor).isEqualTo(25 * 1360L * 12)
        assertThat(r.idleMonthlyMinor).isEqualTo(3 * 1360L)
        assertThat(r.idleYearlyMinor).isEqualTo(3 * 1360L * 12)
        assertThat(r.annualPlanSavingYearlyMinor).isNull()
    }

    @Test
    fun `on the Flexible plan, priced at the Flexible rate, with what the annual plan would save`() {
        val r = Calculator.compute(Calculator.Input(10, Edition.STARTER, ListPricePlan.FLEXIBLE, 0), prices)

        assertThat(r.perUserMinor).isEqualTo(810)
        assertThat(r.monthlyMinor).isEqualTo(8100)
        assertThat(r.annualPlanSavingYearlyMinor).isEqualTo((810L - 680L) * 10 * 12)
    }

    private fun row(edition: Edition, minor: Long, plan: ListPricePlan) = ListPriceSeeder.Row(
        skuId = edition.skuId,
        skuName = "Business ${edition.name.lowercase().replaceFirstChar(Char::titlecase)}",
        currency = "EUR",
        monthlyMinor = minor,
        source = "test",
        effectiveFrom = LocalDate.of(2026, 10, 10),
        plan = plan,
    )
}
