package com.licencereclaim.insight

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.licencereclaim.agent.BriefingFacts
import com.licencereclaim.agent.BriefingPart
import com.licencereclaim.agent.BriefingValidator

/** The fixed prompt (versioned) and the facts-only user message for the weekly briefing (agent spec §3.1).
 *  [VERSION] is part of the cache hash and is stamped onto every AI-written briefing. */
object BriefingPrompt {
    const val VERSION = "briefing-v1"
    const val TOOL_NAME = "write_briefing"

    // ISO dates ("2027-03-01"), not arrays: the model copies what it sees.
    private val mapper = ObjectMapper().findAndRegisterModules()
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

    val SYSTEM = """
        You are the assistant of a Google Workspace admin, writing the short weekly note about their licences. You receive computed facts as JSON. Call the $TOOL_NAME tool exactly once: one headline and one lead for each part named in "parts".
        Rules:
        - Write in the first person, as the admin's assistant, in plain words and British English. No markdown, no emoji, no greeting, no sign-off.
        - Use only the numbers in the facts. Copy figures as digits; never compute, round, convert or invent one, and never write a number as a word.
        - Every money figure is per month and in the facts' currency. Never call one yearly and never write another currency.
        - If "realisableAtRenewalOnly" is true, never say a saving can be made now, this month, today or immediately; say it applies at renewal (the facts carry "planType" and "renewalDate"). If the plan is unknown, say so.
        - If "idle.unpricedCount" is above 0, say in the NUMBER lead how many seats the money figure leaves out.
        - Never name a person or give an address. Never tell the admin to delete accounts: removing a licence is their decision, and nothing happens until they approve a proposal.
        - Cover only what the facts hold. Give a lead only for the parts in "parts".
        - The headline is a hook of at most ${BriefingValidator.HEADLINE_MAX} characters; each lead is at most ${BriefingValidator.LEAD_MAX} characters.
    """.trimIndent()

    val TOOL_SCHEMA: Map<String, Any> = mapOf(
        "headline" to mapOf("type" to "string", "maxLength" to BriefingValidator.HEADLINE_MAX),
        "leads" to mapOf(
            "type" to "object",
            "properties" to BriefingPart.entries.associate { it.name to mapOf("type" to "string", "maxLength" to BriefingValidator.LEAD_MAX) },
            "additionalProperties" to false,
        ),
    )

    fun userMessage(facts: BriefingFacts): String {
        val tree = mapper.valueToTree<com.fasterxml.jackson.databind.node.ObjectNode>(facts)
        tree.set<com.fasterxml.jackson.databind.JsonNode>("parts", mapper.valueToTree(facts.parts()))
        tree.put("realisableAtRenewalOnly", facts.realisableAtRenewalOnly)
        return mapper.writeValueAsString(tree)
    }
}
