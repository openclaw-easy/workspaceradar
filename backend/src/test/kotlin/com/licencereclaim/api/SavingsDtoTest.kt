package com.licencereclaim.api

import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.SavingsDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.reflect.full.memberProperties

/**
 * Carries Batch 1's reflection guard on [com.licencereclaim.savings.SavingsSummary] forward to
 * the type that actually crosses the wire to an admin's browser. See [SavingsDto]'s own KDoc:
 * [SavingsDto.byProvenance] is a legitimate qualified breakdown (its classifier is `Map`, not
 * [MoneyDto]) and must not trip this guard; only a *bare* money total would.
 */
class SavingsDtoTest {

    @Test
    fun `the savings DTO exposes no unqualified money field`() {
        val moneyFields = SavingsDto::class.memberProperties
            .filter { it.returnType.classifier == MoneyDto::class }
            .map { it.name }
        assertThat(moneyFields).containsExactlyInAnyOrder("realisableNow", "realisableAtRenewal")
    }
}
