package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Instant

/**
 * Token log spec (2026-11-21) §2.1 and §4: what the `token` log's answers become inside the client, before anything else sees
 * them. Plain JSON work, apart from the HTTP client (which only calls it), so no Jackson `put` stands beside a Google host in one
 * file (`ArchitectureTest`'s guard), as [DriveSharingEvidence] is.
 *
 * Nothing here returns, records or throws with an address (a requester's or an actor's becomes a per-call ordinal, `p1`, `p2`,
 * …, ruling 809), a scope or `scope_data` (never read, ruling 819), or Google's error message.
 */
object TokenLogEvidence {
    private val json = ObjectMapper()

    private const val UNREADABLE_NOTE = """{"omitted":"Google's answer could not be read, so it was not kept"}"""

    private fun JsonNode?.textOrNull(): String? = this?.takeIf { !it.isNull && it.isValueNode }?.asText()?.trim()?.takeIf { it.isNotEmpty() }

    private fun read(body: String): JsonNode? = try { json.readTree(body)?.takeIf { it.isObject } } catch (e: Exception) { null }

    /** At most [TokenLogRead.MAX_TEXT] characters, never splitting a surrogate pair. */
    fun cut(text: String): String {
        if (text.length <= TokenLogRead.MAX_TEXT) return text
        val end = if (Character.isHighSurrogate(text[TokenLogRead.MAX_TEXT - 1])) TokenLogRead.MAX_TEXT - 1 else TokenLogRead.MAX_TEXT
        return text.substring(0, end)
    }

    /** An event's parameters by name, `value` only (the mask asks no other field, ruling 807); the first of a repeated name wins. */
    private fun parameters(event: JsonNode): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        event["parameters"]?.takeIf { it.isArray }?.forEach { p ->
            val name = p["name"].textOrNull() ?: return@forEach
            if (name in out) return@forEach
            p["value"].textOrNull()?.let { out[name] = it }
        }
        return out
    }

    /** Ruling 809: who an event counts. A request's `requester_email`, else the actor; a grant's or removal's actor. Lower-cased. */
    private fun identity(name: String, params: Map<String, String>, actorEmail: String?): String? =
        (if (name == TokenLogEvents.REQUEST) params[TokenLogEvents.REQUESTER_EMAIL] ?: actorEmail else actorEmail)?.lowercase()

    private fun ordinal(identity: String?, people: MutableMap<String, String>): String? =
        identity?.let { people.getOrPut(it) { "p${people.size + 1}" } }

    /**
     * Ruling 827 (review M7): an app's name as kept, with any address in it reduced to `***@domain` (the admin log's rule), then cut
     * to 200 characters. Google's reference shows no address in `app_name`, but nothing stops an app being named after one.
     */
    fun appName(raw: String): String = cut(AdminLogParameters.withoutLocalParts(raw.trim()))

    /**
     * Ruling 828 (review M4): an event's key. Google's `uniqueQualifier` tells apart two events at one `id.time`; without it, the item's
     * place in the read (page and index) stands in, so two distinct events at one time are never collapsed into one. The cost: an
     * event Google repeats on two pages without a qualifier could count twice (live check 6).
     */
    private fun key(at: Instant, qualifier: String?, name: String, index: Int, page: Int, item: Int): String =
        "$at|${qualifier ?: "radar-p$page-i$item"}|$name|$index"

    /** Ruling 808: a client ID Radar trusts, or null. */
    fun clientId(raw: String?): String? = raw?.takeIf { it.matches(TokenLogEvents.CLIENT_ID_SHAPE) }

    /**
     * One page's events of [name], keyed as the admin log keys them (rulings 201, 202). Null when an item's `id.time` cannot be
     * read: the page is then not understood and nothing of it counts (ruling 820). [people] is the call's one map from an address
     * to its ordinal: addresses live there, for this call, and nowhere else.
     */
    fun events(root: JsonNode, name: String, people: MutableMap<String, String>, page: Int = 0): List<TokenEvent>? {
        val out = mutableListOf<TokenEvent>()
        val items = root["items"] ?: return emptyList()
        if (!items.isArray) return null
        for ((itemIndex, item) in items.withIndex()) {
            val id = item["id"]
            val at: Instant = AdminLogParameters.time(id?.get("time").textOrNull()) ?: return null
            val qualifier = id?.get("uniqueQualifier").textOrNull()
            val actorEmail = item["actor"]?.get("email").textOrNull()
            item["events"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == name }?.forEachIndexed { index, e ->
                val params = parameters(e)
                out += TokenEvent(
                    key = key(at, qualifier, name, index, page, itemIndex), name = name, at = at,
                    clientId = clientId(params[TokenLogEvents.CLIENT_ID]),
                    appName = params[TokenLogEvents.APP_NAME]?.let(::appName),
                    person = ordinal(identity(name, params, actorEmail), people),
                )
            }
        }
        return out
    }

    /**
     * Spec §4, ruling 819: the recorded body, rebuilt from what is kept. Per item `id.time`, `id.uniqueQualifier` and
     * `actor.callerType`; per event of [name] its `type`, `name`, the [TokenLogEvents.PARAMETERS] (each cut to 200 characters)
     * and `radarPerson`, the ordinal of the person it counts. `radarEventsOnPage` (a key Radar adds) says how many events of
     * [name] the page held. No address, no scope, no `scope_data`. Runs before recording, so nothing else reaches the database.
     */
    fun rebuild(body: String, name: String, people: MutableMap<String, String>): String {
        val root = read(body) ?: return UNREADABLE_NOTE
        val out = json.createObjectNode()
        root["nextPageToken"].textOrNull()?.let { out.put("nextPageToken", it) }
        val items = out.putArray("items")
        var onPage = 0
        root["items"]?.takeIf { it.isArray }?.forEach { item ->
            val kept = json.createObjectNode()
            item["id"]?.let { id ->
                val keptId = kept.putObject("id")
                id["time"].textOrNull()?.let { keptId.put("time", it) }
                id["uniqueQualifier"].textOrNull()?.let { keptId.put("uniqueQualifier", it) }
            }
            item["actor"]?.get("callerType").textOrNull()?.let { kept.putObject("actor").put("callerType", it) }
            val actorEmail = item["actor"]?.get("email").textOrNull()
            val events = kept.putArray("events")
            item["events"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == name }?.forEach { e ->
                onPage++
                val params = parameters(e)
                val ev = events.addObject()
                e["type"].textOrNull()?.let { ev.put("type", it) }
                ev.put("name", name)
                val ps = ev.putArray("parameters")
                // Re-review N2 (ruling 837): every kept value, the client ID included, gets the app name's address mask.
                params.filterKeys { it in TokenLogEvents.PARAMETERS }.forEach { (n, v) -> ps.addObject().put("name", n).put("value", appName(v)) }
                ordinal(identity(name, params, actorEmail), people)?.let { ev.put("radarPerson", it) }
            }
            items.add(kept)
        }
        out.put("radarEventsOnPage", onPage)
        return json.writeValueAsString(out)
    }
}
