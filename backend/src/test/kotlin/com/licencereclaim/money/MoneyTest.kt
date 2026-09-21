package com.licencereclaim.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Locale

class MoneyTest {

    @Test
    fun `adds two amounts in the same currency`() {
        val sum = Money(1380, Currency.EUR) + Money(2200, Currency.EUR)
        assertThat(sum).isEqualTo(Money(3580, Currency.EUR))
    }

    @Test
    fun `refuses to add different currencies`() {
        assertThatThrownBy { Money(100, Currency.EUR) + Money(100, Currency.USD) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("currency")
    }

    @Test
    fun `multiplies by a seat count`() {
        assertThat(Money(1380, Currency.EUR) * 40).isEqualTo(Money(55_200, Currency.EUR))
    }

    @Test
    fun `rejects a negative amount`() {
        assertThatThrownBy { Money(-1, Currency.EUR) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `rejects a multiplication that would overflow`() {
        assertThatThrownBy { Money(Long.MAX_VALUE / 2, Currency.EUR) * 3 }
            .isInstanceOf(ArithmeticException::class.java)
    }

    @Test
    fun `formats as major units with two decimals`() {
        assertThat(Money(91_690, Currency.EUR).format()).isEqualTo("916.90 EUR")
    }

    @Test
    fun `zero is zero in the given currency`() {
        assertThat(Money.zero(Currency.EUR)).isEqualTo(Money(0, Currency.EUR))
    }

    @Test
    fun `formats with ASCII digits regardless of the JVM default locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertThat(Money(91_690, Currency.EUR).format()).isEqualTo("916.90 EUR")
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `pads a minor-unit remainder below ten`() {
        assertThat(Money(91_605, Currency.EUR).format()).isEqualTo("916.05 EUR")
    }
}
