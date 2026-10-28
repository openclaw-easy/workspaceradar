package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class BedrockBriefWriterTest {
    private val facts = BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, false, listOf(
        BriefAction("a1", BriefActionKind.ADMINS_WITHOUT_2SV, listOf(BriefFigure(2, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "2")), BriefLink("security")),
    ))

    @Test fun `a forced tool call is parsed into brief text`() {
        val json = """{"headline":"One security gap","actions":[{"id":"a1","title":"Protect admins","body":"2 admins lack 2-step verification."}]}"""
        val text = BedrockBriefWriter { _, _, _, _, _ -> ModelReply("tool_use", json) }.write(facts)
        assertThat(text.headline).isEqualTo("One security gap")
        assertThat(text.actions.single().id).isEqualTo("a1")
    }

    @Test fun `no tool call, a refusal, a cut-off answer or malformed input throws, so the service falls back`() {
        listOf(ModelReply("end_turn", null), ModelReply("refusal", null), ModelReply("max_tokens", "{"), ModelReply("tool_use", """{"headline":1}"""))
            .forEach { reply -> assertThatThrownBy { BedrockBriefWriter { _, _, _, _, _ -> reply }.write(facts) }.describedAs(reply.toString()) }
    }

    @Test fun `the user message is the facts as JSON and names the tool`() {
        var seenUser = ""
        runCatching { BedrockBriefWriter { _, user, _, _, _ -> seenUser = user; ModelReply("end_turn", null) }.write(facts) }
        assertThat(seenUser).contains("\"ADMINS_WITHOUT_2SV\"").contains("\"display\":\"2\"")
        assertThat(BriefPrompt.SYSTEM).contains(BriefPrompt.TOOL_NAME)
    }

    @Test fun `closing the writer closes a closeable model client, so Spring releases the HTTP client at shutdown`() {
        var closed = false
        val model = object : BriefModelClient, AutoCloseable {
            override fun reply(system: String, user: String, toolName: String, toolDescription: String, toolSchemaJson: String) = ModelReply("end_turn", null)
            override fun close() { closed = true }
        }
        BedrockBriefWriter(model).close()
        assertThat(closed).isTrue()
        BedrockBriefWriter { _, _, _, _, _ -> ModelReply("end_turn", null) }.close() // not closeable: a no-op
    }
}
