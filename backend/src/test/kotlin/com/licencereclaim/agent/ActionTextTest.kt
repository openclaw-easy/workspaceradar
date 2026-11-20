package com.licencereclaim.agent

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/** Spec 2026-11-20 §5: the CSV's `action` column says what Activity's list says, pinned to the fixture `actionTitles.test.ts` reads. */
class ActionTextTest {
    private val fixture = ObjectMapper().readTree(File("../frontend/src/lib/action-titles.fixture.json"))

    @Test
    fun `every title is the Activity list's, word for word`() {
        val cases = fixture["cases"].toList()
        assertThat(cases.map { it["kind"].asText() }.toSet()).containsExactlyInAnyOrderElementsOf(ProposalKind.entries.map { it.name })
        for (c in cases) {
            fun text(k: String) = c[k]?.takeUnless { it.isNull }?.asText()
            val title = ActionText.title(ProposalKind.valueOf(c["kind"].asText()), text("skuName"), ActionOutcome.valueOf(c["outcome"].asText()), text("reason"))
            assertThat(title).describedAs(c.toString()).isEqualTo(c["title"].asText())
        }
    }
}
