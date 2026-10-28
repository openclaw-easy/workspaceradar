package com.licencereclaim.insight

import com.licencereclaim.agent.BriefingFixtures
import com.licencereclaim.agent.BriefingPart
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class BedrockBriefingWriterTest {
    private val facts = BriefingFixtures.priced()

    @Test fun `a forced tool call is parsed into briefing text`() {
        val json = """{"headline":"916.90 EUR a month on idle seats","leads":{"NUMBER":"You're paying 916.90 EUR a month for 60 seats."}}"""
        val text = BedrockBriefingWriter { _, _, _, _, _ -> ModelReply("tool_use", json) }.write(facts)
        assertThat(text.headline).startsWith("916.90")
        assertThat(text.leads).containsOnlyKeys(BriefingPart.NUMBER)
    }

    @Test fun `no tool call, a refusal, a cut-off answer or malformed input throws, so the service falls back`() {
        listOf(
            ModelReply("end_turn", null), ModelReply("refusal", null), ModelReply("max_tokens", "{"),
            ModelReply("tool_use", """{"headline":1}"""), ModelReply("tool_use", """{"headline":"h","leads":{"BOGUS":"x"}}"""),
        ).forEach { reply -> assertThatThrownBy { BedrockBriefingWriter { _, _, _, _, _ -> reply }.write(facts) }.describedAs(reply.toString()) }
    }

    @Test fun `the request names the write_briefing tool, the numbers rule and the facts`() {
        var system = ""; var user = ""; var tool = ""; var schema = ""
        runCatching {
            BedrockBriefingWriter { s, u, t, _, j -> system = s; user = u; tool = t; schema = j; ModelReply("end_turn", null) }.write(facts)
        }
        assertThat(tool).isEqualTo("write_briefing")
        assertThat(system).contains("Use only the numbers in the facts").contains(BriefingPrompt.TOOL_NAME)
        assertThat(schema).contains("\"headline\"").contains("\"leads\"").contains("\"WATCH\"")
        assertThat(user).contains("\"planType\":\"ANNUAL_COMMITMENT\"").contains("\"realisableAtRenewalOnly\":true").contains("\"parts\":[\"NUMBER\"]")
            .contains("\"renewalDate\":\"2027-03-01\"")
    }
}
