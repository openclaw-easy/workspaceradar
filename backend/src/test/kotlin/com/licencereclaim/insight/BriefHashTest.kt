package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A prompt change must regenerate stored briefs, so the prompt version is part of the hash. */
class BriefHashTest {
    private val facts = BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, false, emptyList())

    @Test fun `the same facts under a different prompt version hash differently`() {
        assertThat(facts.hash()).isEqualTo(facts.hash(BriefPrompt.VERSION))
        assertThat(facts.hash(BriefPrompt.VERSION + "-next")).isNotEqualTo(facts.hash(BriefPrompt.VERSION))
    }
}
