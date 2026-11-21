package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.time.Instant

/**
 * Drive sharing spec (2026-11-21) §4.1-§4.3: what the `drive` log's answers become inside the client, before anything else sees
 * them. Plain JSON work, apart from the HTTP client (which only calls it), so no Jackson `put` stands beside a Google host in one
 * file (`ArchitectureTest`'s guard), as [AdminLogEvidence] and [RecoveryEvidence] are.
 *
 * Nothing here returns, records or throws with a file title (`doc_title` is never read), a file id (`doc_id` becomes a per-call
 * ordinal, `f1`, `f2`, ...), a shared drive's name (`owner` of a shared drive item) or an outside person's address (only its
 * domain). Own-domain owner and actor addresses are the customer's own accounts and stay verbatim (spec §4.3).
 */
object DriveSharingEvidence {
    private val json = ObjectMapper()

    private const val UNREADABLE_NOTE = """{"omitted":"Google's answer could not be read, so it was not kept"}"""
    const val SHARED_DRIVE = "[shared drive]"
    const val MAX_VALUE = 120
    private const val OWNER = "owner"
    private const val SHARED = "owner_is_shared_drive"
    private const val DOC_ID = "doc_id"
    private const val TARGET_USER = "target_user"
    private const val TARGET_DOMAIN = "target_domain"

    private fun JsonNode?.textOrNull(): String? = this?.takeIf { !it.isNull && it.isValueNode }?.asText()?.takeIf { it.isNotBlank() }

    private fun read(body: String): JsonNode? = try { json.readTree(body)?.takeIf { it.isObject } } catch (e: Exception) { null }

    /** A parameter's single value: `value`, else `boolValue`, else `intValue`, else the first of `multiValue` (ruling 687). */
    private fun valueOf(p: JsonNode): String? =
        p["value"].textOrNull() ?: p["boolValue"].textOrNull() ?: p["intValue"].textOrNull()
            ?: p["multiValue"]?.takeIf { it.isArray }?.firstNotNullOfOrNull { it.textOrNull() }

    /** An event's whitelisted parameters ([DriveLogEvents.PARAMETERS]) as text; everything else, `doc_title` first, is never read. */
    fun parameters(event: JsonNode): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        event["parameters"]?.takeIf { it.isArray }?.forEach { p ->
            val name = p["name"].textOrNull() ?: return@forEach
            if (name !in DriveLogEvents.PARAMETERS || name in out) return@forEach
            valueOf(p)?.trim()?.takeIf { it.isNotEmpty() }?.let { out[name] = it }
        }
        return out
    }

    /**
     * One event as [DriveEvent], for classifying it (the evidence's `kept` test) and for the stage. [refs] is the call's one map
     * from `doc_id` to its ordinal; null leaves the file unnumbered (a test of the event only, nothing assigned).
     */
    fun eventOf(event: JsonNode, name: String, key: String, at: Instant, actorEmail: String?, callerType: String?, refs: MutableMap<String, String>?): DriveEvent {
        val params = parameters(event)
        val shared = params[SHARED]?.lowercase() == "true"
        val ref = params[DOC_ID]?.let { id -> refs?.getOrPut(id) { "f${refs.size + 1}" } }
        return DriveEvent(
            key = key, name = name, at = at, actorEmail = actorEmail, actorCallerType = callerType, fileRef = ref,
            docType = params["doc_type"]?.lowercase(),
            owner = if (shared) null else params[OWNER]?.lowercase(),
            ownerIsSharedDrive = shared,
            params = params - setOf(OWNER, SHARED, DOC_ID),
        )
    }

    /**
     * One page's events of [name], keyed as the admin log keys them (rulings 201, 202). Null when an item's `id.time` cannot be
     * read: the page is then not understood and nothing of it counts.
     */
    fun events(root: JsonNode, name: String, refs: MutableMap<String, String>): List<DriveEvent>? {
        val out = mutableListOf<DriveEvent>()
        for (item in root["items"]?.takeIf { it.isArray } ?: return emptyList()) {
            val id = item["id"]
            val at = AdminLogParameters.time(id?.get("time").textOrNull()) ?: return null
            val qualifier = id?.get("uniqueQualifier").textOrNull() ?: ""
            val actor = item["actor"]
            val actorEmail = actor?.get("email").textOrNull()?.trim()?.lowercase()
            val callerType = actor?.get("callerType").textOrNull()
            item["events"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == name }?.forEachIndexed { index, e ->
                out += eventOf(e, name, "$at|$qualifier|$name|$index", at, actorEmail, callerType, refs)
            }
        }
        return out
    }

    /** The coverage probe (spec §3.4): whether any event in the page is on a file [email] owns, not a shared drive item. */
    fun ownFileSeen(root: JsonNode, email: String): Boolean =
        root["items"]?.takeIf { it.isArray }?.any { item ->
            item["events"]?.takeIf { it.isArray }?.any { e -> ownFile(e, email) } == true
        } == true

    private fun ownFile(e: JsonNode, email: String): Boolean {
        val params = parameters(e)
        return params[SHARED]?.lowercase() != "true" && params[OWNER]?.trim()?.lowercase() == email.trim().lowercase()
    }

    /**
     * An address as the evidence keeps it: verbatim in an own domain, else `***@domain`, and `***` for no domain at all or for one
     * that is no domain name (final review 9, ruling 752: a shared drive's name can stand where an address should).
     */
    private fun address(value: String, ownDomains: Set<String>): String {
        val v = value.trim().lowercase()
        val domain = AdminLogParameters.domainOf(v)
        return when {
            domain != null && domain in ownDomains -> AdminLogParameters.cut(v, MAX_VALUE)
            else -> outside(domain)
        }
    }

    /** `***@domain` when [domain] is a domain name ([DriveClassifier.domain]), else `***`. */
    private fun outside(domain: String?): String =
        com.licencereclaim.drive.DriveClassifier.domain(domain)?.let { AdminLogParameters.cut("***@$it", MAX_VALUE) } ?: "***"

    /** `target_user` as the evidence keeps it, always without a local part: `***@domain`, a bare domain, or `***` (ruling 752). */
    private fun target(value: String): String {
        val v = value.trim().lowercase()
        return if ('@' in v) outside(AdminLogParameters.domainOf(v))
        else com.licencereclaim.drive.DriveClassifier.domain(v)?.let { AdminLogParameters.cut(it, MAX_VALUE) } ?: "***"
    }

    /**
     * Spec §4.3, ruling 668: the recorded body of a 200, rebuilt from what is kept. Only events of [name] that [kept] accepts (the
     * events a count rests on) stay; an item with none of them is gone. The page keeps `radarEventsOnPage` and `radarEventsKept`,
     * keys Radar adds, so a page read in full shows even when nothing on it counted. Per event: `id.time`, `id.uniqueQualifier`,
     * `actor.callerType`, `actor.email` (own domain verbatim, else `***@domain`), `type`, `name`, `radarFile` (the ordinal from
     * [refs]) and the whitelisted parameters: `owner` verbatim in an own domain, [SHARED_DRIVE] for a shared drive item, else
     * `***@domain`; `target_user` without its local part; every other value with any address masked and cut to 120 characters.
     * `doc_id`, `doc_title` and every parameter off the whitelist are gone.
     */
    fun rebuild(body: String, name: String, refs: MutableMap<String, String>, ownDomains: Set<String>, kept: (JsonNode) -> Boolean): String {
        val root = read(body) ?: return UNREADABLE_NOTE
        val own = ownDomains.map { it.trim().lowercase() }.toSet()
        val out = json.createObjectNode()
        root["nextPageToken"].textOrNull()?.let { out.put("nextPageToken", it) }
        val items = out.putArray("items")
        var onPage = 0
        var keptCount = 0
        root["items"]?.takeIf { it.isArray }?.forEach { item ->
            val events = item["events"]?.takeIf { it.isArray }?.filter { it["name"].textOrNull() == name }.orEmpty()
            onPage += events.size
            val keep = events.filter { runCatching { kept(it) }.getOrDefault(false) }
            if (keep.isEmpty()) return@forEach
            keptCount += keep.size
            val k = items.addObject()
            item["id"]?.let { id ->
                val keptId = k.putObject("id")
                id["time"].textOrNull()?.let { keptId.put("time", AdminLogParameters.cut(it, MAX_VALUE)) }
                id["uniqueQualifier"].textOrNull()?.let { keptId.put("uniqueQualifier", AdminLogParameters.cut(it, MAX_VALUE)) }
            }
            item["actor"]?.let { a ->
                val keptActor = k.putObject("actor")
                a["callerType"].textOrNull()?.let { keptActor.put("callerType", AdminLogParameters.cut(it, MAX_VALUE)) }
                a["email"].textOrNull()?.let { keptActor.put("email", address(it, own)) }
            }
            val evs = k.putArray("events")
            keep.forEach { e -> evs.add(keptEvent(e, name, refs, own)) }
        }
        out.put("radarEventsOnPage", onPage)
        out.put("radarEventsKept", keptCount)
        return json.writeValueAsString(out)
    }

    private fun keptEvent(e: JsonNode, name: String, refs: MutableMap<String, String>, own: Set<String>): ObjectNode {
        val ev = json.createObjectNode()
        e["type"].textOrNull()?.let { ev.put("type", AdminLogParameters.cut(it, MAX_VALUE)) }
        ev.put("name", name)
        val params = e["parameters"]?.takeIf { it.isArray }?.toList().orEmpty()
        val shared = params.any { it["name"].textOrNull() == SHARED && valueOf(it)?.lowercase() == "true" }
        params.firstOrNull { it["name"].textOrNull() == DOC_ID }?.let(::valueOf)?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { id -> ev.put("radarFile", refs.getOrPut(id) { "f${refs.size + 1}" }) }
        val ps = ev.putArray("parameters")
        params.forEach { p ->
            val pname = p["name"].textOrNull() ?: return@forEach
            if (pname !in DriveLogEvents.PARAMETERS || pname == DOC_ID) return@forEach
            fun shown(v: String): String = when (pname) {
                OWNER -> if (shared) SHARED_DRIVE else address(v, own)
                TARGET_USER -> target(v)
                TARGET_DOMAIN -> AdminLogParameters.kept(v, MAX_VALUE)
                else -> AdminLogParameters.kept(v, MAX_VALUE)
            }
            val np = ps.addObject().put("name", pname)
            p["value"].textOrNull()?.let { np.put("value", shown(it)) }
            p["multiValue"]?.takeIf { it.isArray }?.let { mv -> np.putArray("multiValue").also { arr -> mv.mapNotNull { it.textOrNull() }.forEach { arr.add(shown(it)) } } }
            p["boolValue"]?.takeIf { it.isBoolean }?.let { np.put("boolValue", it.booleanValue()) }
            p["intValue"].textOrNull()?.let { np.put("intValue", shown(it)) }
        }
        return ev
    }

    /** Spec §4.3: the probe's recorded body keeps, per event, its `id.time` and `radarOwnFile` only. */
    fun rebuildProbe(body: String, email: String): String {
        val root = read(body) ?: return UNREADABLE_NOTE
        val out = json.createObjectNode()
        val items = out.putArray("items")
        var onPage = 0
        root["items"]?.takeIf { it.isArray }?.forEach { item ->
            val time = item["id"]?.get("time").textOrNull()
            item["events"]?.takeIf { it.isArray }?.forEach { e ->
                onPage++
                val k = items.addObject()
                time?.let { k.putObject("id").put("time", AdminLogParameters.cut(it, MAX_VALUE)) }
                k.put("radarOwnFile", ownFile(e, email))
            }
        }
        out.put("radarEventsOnPage", onPage)
        return json.writeValueAsString(out)
    }

    /** Any other status's body: Google's error code, status and reason identifiers only, never its message (ruling 655). */
    fun errorBody(body: String): String = RecoveryEvidence.errorBody(body)

    private val IDENTIFIER = Regex("[A-Za-z_]{1,64}")

    /** Google's reason identifiers in an error body, `errors[].reason` then `details[].reason`; never the message. */
    fun errorReasons(body: String): List<String> {
        val error = read(body)?.get("error") ?: return emptyList()
        return ((error["errors"]?.takeIf { it.isArray }?.mapNotNull { it["reason"].textOrNull() }.orEmpty()) +
            (error["details"]?.takeIf { it.isArray }?.mapNotNull { it["reason"].textOrNull() }.orEmpty()))
            .filter { it.matches(IDENTIFIER) }
    }
}
