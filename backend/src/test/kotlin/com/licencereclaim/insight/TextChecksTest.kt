package com.licencereclaim.insight

import com.licencereclaim.insight.TextChecks.matchesAny
import com.licencereclaim.money.Currency
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class TextChecksTest {
    @Test fun `an address is an email, a two-step phrase is not`() {
        assertThat(TextChecks.hasEmail("a@b.co")).isTrue()
        assertThat(TextChecks.hasEmail("2-step")).isFalse()
    }

    @Test fun `a number word is caught unless it is part of 2-step`() {
        assertThat(TextChecks.hasNumberWord("two seats")).isTrue()
        assertThat(TextChecks.hasNumberWord("2-step verification")).isFalse()
        assertThat(TextChecks.hasNumberWord("two-step verification")).isFalse()
    }

    @Test fun `promises of an immediate saving and yearly figures are caught`() {
        assertThat(TextChecks.promisesNow("on your next bill")).isTrue()
        assertThat(TextChecks.promisesNow("at renewal")).isFalse()
        assertThat(TextChecks.saysPerYear("per annum")).isTrue()
        assertThat(TextChecks.saysPerYear("a month")).isFalse()
    }

    @Test fun `only the tenant's own currency is allowed`() {
        assertThat(TextChecks.foreignCurrency("$5", Currency.EUR)).isTrue()
        assertThat(TextChecks.foreignCurrency("5 EUR", Currency.EUR)).isFalse()
        assertThat(TextChecks.foreignCurrency("5 GBP", Currency.GBP)).isFalse()
        assertThat(TextChecks.foreignCurrency("no money here", Currency.EUR)).isFalse()
    }

    @Test fun `numbers match under either separator reading`() {
        assertThat("1.200,00" matchesAny setOf(BigDecimal("1200.00"))).isTrue()
        assertThat("1,200.00" matchesAny setOf(BigDecimal("1200.00"))).isTrue()
        assertThat("1,201.00" matchesAny setOf(BigDecimal("1200.00"))).isFalse()
    }

    @Test fun `a date is excused in its written forms but a bare day is not`() {
        val d = TextChecks.dateMentions(LocalDate.of(2027, 3, 1))
        assertThat(d.replace("on 1 March 2027 and March 1st", "")).doesNotContain("2027")
        assertThat(d.containsMatchIn("3 seats")).isFalse()
        assertThat(TextChecks.dateMentions(null).containsMatchIn("1 March 2027")).isFalse()
    }
}
