package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Instant

/**
 * Spec 2026-11-20 §1.1: what an admin's `login_success` listing keeps. The recorded body is rebuilt with each event's time and
 * its `login_challenge_method` alone; every other parameter (`login_type`, `is_suspicious`, …) is gone before anything is stored.
 * Plain JSON work, apart from the HTTP client, as [AdminLogEvidence] is.
 */
object SignInMethodEvidence {
    private val json = ObjectMapper()

    const val EVENT = "login_success"
    const val METHOD = "login_challenge_method"
    /** Ruling 407: the only values called "a code sent to a phone" until the live check says otherwise. */
    val PHONE_METHODS = setOf("idv_preregistered_phone", "idv_any_phone")
    private val METHOD_VALUE = Regex("[a-z_]{1,40}")
    private const val UNREADABLE_NOTE = """{"omitted":"Google's answer could not be read, so it was not kept"}"""

    private fun JsonNode?.textOrNull(): String? = this?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }

    /** One event's methods, `value` or `multiValue`, each matched against `[a-z_]{1,40}`; anything else is dropped. */
    fun methods(event: JsonNode): List<String> =
        event["parameters"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == METHOD }?.flatMap { p ->
            listOfNotNull(p["value"].textOrNull()) + p["multiValue"]?.takeIf { it.isArray }?.mapNotNull { it.textOrNull() }.orEmpty()
        }.orEmpty().map { it.trim() }.filter { it.matches(METHOD_VALUE) }

    /** One page's sign-ins: (time, methods) per `login_success` event; a time that cannot be read is null. */
    fun signIns(root: JsonNode): List<Pair<Instant?, List<String>>> =
        root["items"]?.takeIf { it.isArray }?.flatMap { item ->
            val at = AdminLogParameters.time(item["id"]?.get("time").textOrNull())
            item["events"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == EVENT }?.map { at to methods(it) }.orEmpty()
        }.orEmpty()

    fun rebuild(body: String): String {
        val root = try { json.readTree(body) } catch (e: Exception) { null }
        if (root == null || !root.isObject) return UNREADABLE_NOTE
        val out = json.createObjectNode()
        root["nextPageToken"].textOrNull()?.let { out.put("nextPageToken", it) }
        val items = out.putArray("items")
        root["items"]?.takeIf { it.isArray }?.forEach { item ->
            val kept = items.addObject()
            item["id"]?.get("time")?.let { kept.putObject("id").set<JsonNode>("time", it) }
            val events = kept.putArray("events")
            item["events"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == EVENT }?.forEach { e ->
                val ev = events.addObject().put("name", EVENT)
                val ms = methods(e)
                if (ms.isNotEmpty()) ev.putArray("parameters").addObject().put("name", METHOD).putArray("multiValue").also { arr -> ms.forEach(arr::add) }
            }
        }
        return json.writeValueAsString(out)
    }
}
