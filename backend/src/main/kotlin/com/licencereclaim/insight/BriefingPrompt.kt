package com.licencereclaim.insight

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.ObjectNode
import com.licencereclaim.agent.BriefingFacts
import com.licencereclaim.agent.BriefingTemplate
import com.licencereclaim.agent.BriefingValidator

/** The fixed prompt (versioned) and the facts-only user message for the weekly briefing (agent spec §3.1).
 *  [VERSION] is part of the cache hash and is stamped onto every AI-written briefing. */
object BriefingPrompt {
    const val VERSION = "briefing-v5"
    const val TOOL_NAME = "write_briefing"

    // ISO dates ("2027-03-01"), not arrays: the model copies what it sees.
    private val mapper = ObjectMapper().findAndRegisterModules()
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

    val SYSTEM = """
        You are the admin's own assistant, writing a short weekly note about their Google Workspace licences. Speak as "I". You receive computed facts as JSON. Call the $TOOL_NAME tool exactly once: one headline and one lead for each part named in "parts", and no lead for any other part.
        Voice: calm, specific, plain British English. No markdown, no emoji, no exclamation marks, no greeting, no sign-off. Never use alarm words such as urgent, critical, risk, breach, warning, danger or exposed.
        The parts:
        - NUMBER: what the idle seats cost a month, and when that saving can be realised under their plan (the facts carry "planType", "realisableAtRenewalOnly" and "idle"). If "idle.unpricedCount" is above 0, say how many seats the money figure leaves out. "idleSuspended" of the seats are suspended: say so, and do not say nobody has used them.
        - CHANGES: what changed since the previous scan, as counts only, from "changes".
        - WATCH: things to keep an eye on, stated as plain facts without alarm: seats likely unused by renewal, licences never used, accounts without 2-step verification, admin roles. Code adds how many days remain to renewal; do not count them yourself.
        Headline: a plain, specific summary of at most ${BriefingValidator.HEADLINE_MAX} characters. Not a hook, not a question. Each lead is at most ${BriefingValidator.LEAD_MAX} characters.
        Hard rules:
        - Use only the numbers in the facts. Write them as digits, never as words, and never compute, round, convert or invent one.
        - Every money figure is per month and carries the facts' currency code. Never call one yearly and never write another currency.
        - If "realisableAtRenewalOnly" is true, say nothing about now, today, this month or the next bill; say the saving can apply only at renewal, if they renew for fewer licences. Any sentence that ties a saving to renewal must itself say "if you renew for fewer licences". If the plan is UNKNOWN, say it depends on their plan.
        - If "unknownSeats" or "degradedSeats" is above 0, the scan could not judge every seat: never say that nothing needs attention or that all is clear. Code states those counts beside your words; you need not.
        - No names and no email addresses. Never suggest deleting accounts: removing a licence is the admin's decision.
    """.trimIndent()

    const val TOOL_DESCRIPTION = "Return a headline and one lead sentence per part."

    val TOOL_SCHEMA: Map<String, Any> = mapOf(
        "headline" to mapOf("type" to "string", "maxLength" to BriefingValidator.HEADLINE_MAX),
        "leads" to mapOf(
            "type" to "object",
            "properties" to BriefingTemplate.MODEL_PARTS.associate { it.name to mapOf("type" to "string", "maxLength" to BriefingValidator.LEAD_MAX) },
            "additionalProperties" to false,
        ),
    )

    /** The stable facts only ([BriefingFacts.stable]): the proposal list and the ignored count are code's to say. */
    fun userMessage(facts: BriefingFacts): String {
        val stable = facts.stable()
        val tree = mapper.valueToTree<ObjectNode>(stable)
        tree.remove(listOf("proposals", "idleIgnored"))
        tree.set<JsonNode>("parts", mapper.valueToTree(stable.parts()))
        tree.put("realisableAtRenewalOnly", stable.realisableAtRenewalOnly)
        return mapper.writeValueAsString(tree)
    }
}
