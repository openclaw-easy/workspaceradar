package com.licencereclaim.api.dto

import com.licencereclaim.ask.AskQuestion
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AskQuestionDtoTest {
    @Test
    fun `a billing read that fails leaves the chips, with the paid one locked, and is reported once (final review 8)`() {
        val failures = mutableListOf<Exception>()
        val chips = AskQuestionDto.chips({ error("billing is down") }) { failures += it }
        assertThat(chips.map { it.id }).containsExactlyElementsOf(AskQuestion.entries)
        assertThat(chips.single { it.id == AskQuestion.GEMINI_NO_ACTIVITY }.locked).isTrue()
        assertThat(chips.filter { it.locked }.map { it.id }).containsExactly(AskQuestion.GEMINI_NO_ACTIVITY)
        assertThat(failures).hasSize(1)
        assertThat(AskQuestionDto.chips({ true }) { failures += it }.none { it.locked }).isTrue()
        assertThat(failures).describedAs("a read that works reports nothing").hasSize(1)
    }
}
