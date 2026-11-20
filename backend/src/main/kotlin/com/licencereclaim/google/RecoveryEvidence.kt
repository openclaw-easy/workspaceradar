package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Spec 2026-11-20 §2.1, ruling 410: a super admin's recovery email and phone are reduced to presence here, inside the client,
 * before anything is recorded, logged or returned. Plain JSON work, apart from the HTTP client (which only calls it), so no
 * Jackson `put` stands beside a Google host in one file (`ArchitectureTest`'s guard).
 *
 * Nothing in this object logs, throws with, or returns a recovery value: [rebuild] writes `[present]`/`[absent]`, [presence]
 * returns booleans, and [errorBody] keeps only Google's error code and reason identifiers.
 */
object RecoveryEvidence {
    private val json = ObjectMapper()

    const val PRESENT = "[present]"
    const val ABSENT = "[absent]"
    /** A key Google sent as something other than text: neither present nor absent can be said. */
    const val UNREADABLE = "[unreadable]"
    private const val OMITTED = """{"omitted":"Google's answer could not be read, so it was not kept"}"""
    private val IDENTIFIER = Regex("[A-Za-z_]{1,64}")

    private fun read(body: String): JsonNode? = try { json.readTree(body)?.takeIf { it.isObject } } catch (e: Exception) { null }

    /** True: a non-blank text value; false: absent, null or blank (ruling 444); null: any other shape. */
    private fun set(node: JsonNode?): Boolean? = when {
        node == null || node.isNull -> false
        node.isTextual -> node.asText().isNotBlank()
        else -> null
    }

    /**
     * The recorded body of a 200: the id Google sent, and each key as `[present]`, `[absent]` or `[unreadable]`. Ruling 487:
     * `keysReturned` says whether each key was in Google's answer at all (the key, never its value), because Google's JSON
     * leaves out an unset field, so a missing key can mean "not set" or "not returned under this scope"; a later live check
     * reads it to tell the two apart.
     */
    fun rebuild(body: String): String {
        val root = read(body) ?: return OMITTED
        val out = json.createObjectNode()
        root["id"]?.takeIf { it.isTextual }?.let { out.put("id", it.asText()) }
        fun word(v: Boolean?) = when (v) { true -> PRESENT; false -> ABSENT; null -> UNREADABLE }
        out.put("recoveryEmail", word(set(root["recoveryEmail"])))
        out.put("recoveryPhone", word(set(root["recoveryPhone"])))
        out.putObject("keysReturned").also { k ->
            k.put("recoveryEmail", root.has("recoveryEmail"))
            k.put("recoveryPhone", root.has("recoveryPhone"))
        }
        return json.writeValueAsString(out)
    }

    /**
     * Ruling 411: "not set" is said only in a 200 whose `id` is [askedId]; any other answer, or a key in a shape that cannot be
     * read, is [RecoveryPresence.UNREAD].
     */
    fun presence(body: String, askedId: String): RecoveryPresence {
        val root = read(body) ?: return RecoveryPresence.UNREAD
        if (root["id"]?.takeIf { it.isTextual }?.asText() != askedId) return RecoveryPresence.UNREAD
        val email = set(root["recoveryEmail"]) ?: return RecoveryPresence.UNREAD
        val phone = set(root["recoveryPhone"]) ?: return RecoveryPresence.UNREAD
        return RecoveryPresence(RecoveryState.READ, email, phone)
    }

    /** Any other status's body: Google's error code and reason identifiers only, so no echoed field can reach the evidence. */
    fun errorBody(body: String): String {
        val error = read(body)?.get("error")
        val out = json.createObjectNode()
        val kept = out.putObject("error")
        error?.get("code")?.takeIf { it.isInt }?.let { kept.put("code", it.intValue()) }
        error?.get("status")?.takeIf { it.isTextual && it.asText().matches(IDENTIFIER) }?.let { kept.put("status", it.asText()) }
        val reasons = error?.get("errors")?.takeIf { it.isArray }?.mapNotNull { e -> e["reason"]?.takeIf { it.isTextual }?.asText()?.takeIf { it.matches(IDENTIFIER) } }.orEmpty()
        if (reasons.isNotEmpty()) kept.putArray("reasons").also { arr -> reasons.forEach(arr::add) }
        return json.writeValueAsString(out)
    }
}
