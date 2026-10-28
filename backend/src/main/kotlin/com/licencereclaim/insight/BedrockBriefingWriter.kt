package com.licencereclaim.insight

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.licencereclaim.agent.BriefingFacts
import com.licencereclaim.agent.BriefingText
import com.licencereclaim.agent.BriefingWriter

/** Writes the briefing's wording with Claude on Bedrock. Anything unexpected throws; the service falls back. */
class BedrockBriefingWriter(private val model: BriefModelClient) : BriefingWriter {
    private val mapper = ObjectMapper().findAndRegisterModules()
    private val schemaJson = mapper.writeValueAsString(BriefingPrompt.TOOL_SCHEMA)

    override fun write(facts: BriefingFacts): BriefingText {
        val reply = model.reply(BriefingPrompt.SYSTEM, BriefingPrompt.userMessage(facts), BriefingPrompt.TOOL_NAME, BriefingPrompt.TOOL_DESCRIPTION, schemaJson)
        if (reply.stopReason != "tool_use" || reply.toolInputJson == null) throw BriefWriteException("no tool call: ${reply.stopReason}")
        return try {
            mapper.readValue<BriefingText>(reply.toolInputJson)
        } catch (e: Exception) {
            throw BriefWriteException("tool input does not match the schema")
        }
    }
}
