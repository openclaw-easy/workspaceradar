package com.licencereclaim.insight

import com.anthropic.client.AnthropicClient
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolChoiceTool
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue

/** The model's reply, reduced to what the brief needs. Keeps the SDK out of everything else. */
data class ModelReply(val stopReason: String?, val toolInputJson: String?)

/** One forced tool call. [toolDescription] says what the tool returns; [toolSchemaJson] is the JSON of the tool's `properties`; every top-level key is required. */
fun interface BriefModelClient { fun reply(system: String, user: String, toolName: String, toolDescription: String, toolSchemaJson: String): ModelReply }

class BriefWriteException(message: String) : RuntimeException(message)

/** Writes the brief's wording with Claude on Bedrock. Anything unexpected throws; BriefService falls back. */
class BedrockBriefWriter(private val model: BriefModelClient) : BriefWriter, AutoCloseable {
    private val mapper = ObjectMapper().findAndRegisterModules()
    private val schemaJson = mapper.writeValueAsString(BriefPrompt.TOOL_SCHEMA)

    override fun write(facts: BriefFacts): BriefText {
        val reply = model.reply(BriefPrompt.SYSTEM, BriefPrompt.userMessage(facts), BriefPrompt.TOOL_NAME, BriefPrompt.TOOL_DESCRIPTION, schemaJson)
        if (reply.stopReason != "tool_use" || reply.toolInputJson == null) throw BriefWriteException("no tool call: ${reply.stopReason}")
        return try {
            mapper.readValue<BriefText>(reply.toolInputJson)
        } catch (e: Exception) {
            throw BriefWriteException("tool input does not match the schema")
        }
    }

    /** Spring calls this at shutdown (inferred destroy method); releases the SDK's HTTP client. */
    override fun close() { (model as? AutoCloseable)?.close() }
}

/** The only code that talks to Bedrock. Forced tool call: structured outputs aren't available for Opus 5 on Bedrock. */
class AnthropicBriefModelClient(private val client: AnthropicClient, private val model: String) : BriefModelClient, AutoCloseable {
    private val mapper = ObjectMapper()

    override fun reply(system: String, user: String, toolName: String, toolDescription: String, toolSchemaJson: String): ModelReply {
        val schema: Map<String, Any> = mapper.readValue(toolSchemaJson)
        val properties = Tool.InputSchema.Properties.builder().apply {
            schema.forEach { (k, v) -> putAdditionalProperty(k, JsonValue.from(v)) }
        }.build()
        val tool = Tool.builder()
            .name(toolName)
            .description(toolDescription)
            .inputSchema(
                Tool.InputSchema.builder().properties(properties).required(schema.keys.toList())
                    .putAdditionalProperty("additionalProperties", JsonValue.from(false)).build(),
            )
            .build()
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(2000L)
            .system(system)
            .addTool(tool)
            .toolChoice(ToolChoiceTool.builder().name(toolName).build())
            .addUserMessage(user)
            .build()
        val message = client.messages().create(params)
        val toolUse = message.content().firstOrNull { it.isToolUse() }?.asToolUse()
        val stop = message.stopReason().map { it.toString() }.orElse(null)
        return ModelReply(stop, toolUse?.let { mapper.writeValueAsString(it._input()) })
    }

    override fun close() = client.close()
}
