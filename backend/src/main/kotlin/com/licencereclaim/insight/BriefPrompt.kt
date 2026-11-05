package com.licencereclaim.insight

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature

/** The fixed prompt (versioned) and the facts-only user message (AI insights spec §3.1). [VERSION]
 *  is stamped onto every AI-written [StoredBrief][com.licencereclaim.persistence.StoredBrief] so a
 *  later prompt change can be told apart from an earlier one in stored data. */
object BriefPrompt {
    const val VERSION = "brief-v4"
    const val TOOL_NAME = "write_brief"
    const val TOOL_DESCRIPTION = "Return a headline and one title and body per action id."

    // ISO dates ("2027-03-01"), not arrays: the model copies what it sees.
    private val mapper = ObjectMapper().findAndRegisterModules()
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

    val SYSTEM = """
        You write the short action summary at the top of a Google Workspace licence dashboard for an IT admin.
        You receive computed facts as JSON. Call the $TOOL_NAME tool exactly once. Write one headline and, for every action id, a title and a body.
        Rules:
        - Use only numbers that appear in that action's figures, copied from their "display" value. Never compute, round or invent a number.
        - Write every number in digits, never as a word ("3", not "three"; no "half", "double" or "dozen").
        - If "realisableAtRenewalOnly" is true, never say a saving can be made now, this month, today or immediately; say "at renewal, if you renew for fewer licences". Any sentence that ties a saving to renewal must itself say "if you renew for fewer licences".
        - For figures with provenance PROJECTION, say "projected".
        - If an action's "unpricedSeats" is above 0, its money figure leaves out that many seats we could not price: whenever you give that figure, also say how many seats it does not include.
        - Every money figure is per month and in the facts' currency. Never call one yearly, and never write another currency.
        - Never name a person. Never tell the admin to delete accounts; removing a licence is their decision.
        - Headline at most 120 characters, titles at most 80, bodies at most 280. Plain, direct English.
    """.trimIndent()

    val TOOL_SCHEMA: Map<String, Any> = mapOf(
        "headline" to mapOf("type" to "string", "maxLength" to 120),
        "actions" to mapOf(
            "type" to "array",
            // As many as the facts can hold; the validator still checks the ids one by one.
            "maxItems" to BriefFactsBuilder.MAX_ACTIONS,
            "items" to mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "id" to mapOf("type" to "string"),
                    "title" to mapOf("type" to "string", "maxLength" to 80),
                    "body" to mapOf("type" to "string", "maxLength" to 280),
                ),
                "required" to listOf("id", "title", "body"),
                "additionalProperties" to false,
            ),
        ),
    )

    fun userMessage(facts: BriefFacts): String = mapper.writeValueAsString(facts)
}
