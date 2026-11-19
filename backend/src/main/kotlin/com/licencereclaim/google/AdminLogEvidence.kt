package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Spec 2026-11-19 (admin log) §1.6: what the admin log's raw evidence keeps. Plain JSON work, apart from the HTTP client
 * (which only calls it), so no Jackson `put` stands beside a Google host in one file (`ArchitectureTest`'s guard).
 */
object AdminLogEvidence {
    private val json = ObjectMapper()

    private const val UNREADABLE_NOTE = """{"omitted":"Google's answer could not be read, so it was not kept"}"""
    private const val DATA_TRANSFER_EVENT = "CREATE_DATA_TRANSFER_REQUEST"
    private const val API_CLIENT_EVENT = "AUTHORIZE_API_CLIENT_ACCESS"

    private fun JsonNode?.textOrNull(): String? = this?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }

    /** An event's parameters as Google sent them; a `boolValue` or `intValue` is read as text into `value`. */
    fun parameters(event: JsonNode): List<AdminLogParameter> =
        event["parameters"]?.takeIf { it.isArray }?.mapNotNull { p ->
            val name = p["name"].textOrNull() ?: return@mapNotNull null
            AdminLogParameter(
                name,
                p["value"].textOrNull() ?: p["boolValue"].textOrNull() ?: p["intValue"].textOrNull(),
                p["multiValue"]?.takeIf { it.isArray }?.mapNotNull { it.textOrNull() }.orEmpty(),
            )
        }.orEmpty()

    /**
     * Rulings 203, 237, 238 and 239: the recorded body is rebuilt from what is kept. Parameters off the event's whitelist are
     * gone. Spec §1.6's four stay verbatim, as Google sent them: `USER_EMAIL`, `DESTINATION_USER_EMAIL`, `RENAME_USER`'s
     * `NEW_VALUE` and `actor.email` (the tenant's own accounts and audit trail, to trace the match to a seat). Every other
     * value goes through [AdminLogParameters.kept], as `details` does: every address in it becomes `***@domain` and it is
     * cut to the tables' 120 characters (a data transfer's app names to 100, at most 10). `AUTHORIZE_API_CLIENT_ACCESS`
     * keeps no scope list, only `radarScopeCount`, a key Radar adds (Google sends no such field), counted here.
     * Runs before recording, so nothing else reaches the database.
     */
    fun rebuild(body: String, spec: AdminLogEventSpec): String {
        val root = try { json.readTree(body) } catch (e: Exception) { null }
        if (root == null || !root.isObject) return UNREADABLE_NOTE
        val out = json.createObjectNode()
        root["nextPageToken"].textOrNull()?.let { out.put("nextPageToken", it) }
        val items = out.putArray("items")
        root["items"]?.takeIf { it.isArray }?.forEach { item ->
            val kept = json.createObjectNode()
            item["id"]?.let { id ->
                val keptId = kept.putObject("id")
                id["time"]?.let { keptId.set<JsonNode>("time", it) }
                id["uniqueQualifier"]?.let { keptId.set<JsonNode>("uniqueQualifier", it) }
            }
            item["actor"]?.let { a ->
                val keptActor = kept.putObject("actor")
                a["email"]?.let { keptActor.set<JsonNode>("email", it) }
                a["callerType"]?.let { keptActor.set<JsonNode>("callerType", it) }
            }
            val events = kept.putArray("events")
            item["events"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == spec.name }?.forEach { e ->
                val ev = events.addObject()
                e["type"]?.let { ev.set<JsonNode>("type", it) }
                ev.put("name", spec.name)
                val ps = ev.putArray("parameters")
                e["parameters"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() in spec.rawParameters }?.forEach { p ->
                    val name = p["name"].asText()
                    val verbatim = name in AdminLogEvents.IDENTITY_PARAMETERS || (spec.name == AdminLogEvents.RENAME_USER && name == "NEW_VALUE")
                    val apps = spec.name == DATA_TRANSFER_EVENT && name == "APPLICATION_NAME"
                    fun shown(v: String) =
                        if (verbatim) v else AdminLogParameters.kept(v, if (apps) AdminLogParameters.MAX_APP else AdminLogParameters.MAX_VALUE)
                    val np = ps.addObject().put("name", name)
                    p["value"].textOrNull()?.let { np.put("value", shown(it)) }
                    p["multiValue"]?.takeIf { it.isArray }?.let { mv ->
                        val arr = np.putArray("multiValue")
                        mv.mapNotNull { it.textOrNull() }.let { if (apps) it.take(AdminLogParameters.MAX_APPS) else it }.forEach { arr.add(shown(it)) }
                    }
                    p["boolValue"]?.let { np.set<JsonNode>("boolValue", it) }
                    p["intValue"]?.let { np.set<JsonNode>("intValue", it) }
                }
                if (spec.name == API_CLIENT_EVENT) ev.put("radarScopeCount", AdminLogParameters.scopes(parameters(e)).size)
            }
            items.add(kept)
        }
        return json.writeValueAsString(out)
    }
}
