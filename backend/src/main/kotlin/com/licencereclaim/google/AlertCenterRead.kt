package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import java.time.Duration
import java.time.Instant

/**
 * Alert Center spec (2026-11-21) §2: the one table of what Radar reads from Google's Alert Center API (`alerts.list`, v1beta1).
 * Only `alerts.list` is ever called (ruling 902): never `get`, `getMetadata`, `delete`, `undelete`, `batchDelete`,
 * `batchUndelete`, `feedback` or `settings`, and `ArchitectureTest` fails the build if any of their paths appears in main. The
 * mask leaves out each alert's `data` (who and what, ruling 908), `securityInvestigationToolLink`, `metadata.assignee` (an
 * address) and both `etag`s; [AlertCenterEvidence.rebuild] keeps only [ALERT_FIELDS] even if Google ignores the mask.
 */
object AlertCenterRead {
    /** Ruling 904: the 30 days before the scan, by the alert's `createTime`, re-read in full each scan. */
    const val WINDOW_DAYS = 30L
    const val PAGE_SIZE = 100
    /** Ruling 904: 5 pages (500 alerts) a scan; past that the read is PARTIAL and every count is "at least". */
    const val MAX_PAGES = 5
    val BUDGET: Duration = Duration.ofSeconds(30)
    /** Ruling 909: the longest type or source text kept. Google's are short names ("Leaked password"). */
    const val MAX_TEXT = 100

    /** Ruling 903, verbatim: the only fields asked for. */
    const val FIELDS =
        "nextPageToken,alerts(alertId,createTime,startTime,endTime,type,source,deleted,updateTime,metadata(status,severity))"

    /** What the evidence keeps of one alert, whatever Google sent. `metadata` keeps only [METADATA_FIELDS]. */
    val ALERT_FIELDS = listOf("alertId", "createTime", "startTime", "endTime", "type", "source", "deleted", "updateTime")
    val METADATA_FIELDS = listOf("status", "severity")

    /** Google's documented values (AlertMetadata, fetched 2026-11-21). Anything else is kept as unknown (null). */
    val STATUSES = setOf("NOT_STARTED", "IN_PROGRESS", "CLOSED")
    val SEVERITIES = setOf("HIGH", "MEDIUM", "LOW")

    /** Ruling 910: Google's account verdicts, which the login log already gives Security and the weekly (should-have #13). */
    val ACCOUNT_WARNING_SOURCES = setOf("Google identity", "State Sponsored Attack")
    /** Ruling 910: notices of an admin's own change, which the admin log already reports where it reads that change. */
    val ADMIN_CHANGE_SOURCES = setOf("User Changes", "App Settings Changed")

    /** Ruling 914: the alert center's own page in the Admin console (Google's "Use the alert center", admin.google.com/ac/ac). */
    const val CONSOLE_URL = "https://admin.google.com/ac/ac"

    /** Ruling 909: an alert id Radar stores, Google's opaque identifier, nothing else. */
    val ALERT_ID_SHAPE = Regex("[A-Za-z0-9._-]{1,128}")

    // Reason codes, the only text kept about a read that did not finish.
    const val NOT_GRANTED = "NOT_GRANTED"
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val API_DISABLED = "API_DISABLED"
    const val TIME_BUDGET = "TIME_BUDGET"
    const val PAGE_CAP = "PAGE_CAP"
    const val TRANSIENT_ERROR = "TRANSIENT_ERROR"
    const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
    const val REFUSED = "REFUSED"
    const val NOT_SUPPORTED = "NOT_SUPPORTED"

    init {
        require("data" !in ALERT_FIELDS && "assignee" !in METADATA_FIELDS && "securityInvestigationToolLink" !in ALERT_FIELDS)
        require(listOf("data", "assignee", "etag", "securityInvestigationToolLink", "customerId").none { Regex("[(,]$it[,)]").containsMatchIn(FIELDS) })
    }
}

/** Spec §3: how much of the 30 days was read. Only READ lets "no alerts" be said. */
enum class AlertRead { READ, PARTIAL, UNREAD, NOT_READABLE, REFUSED }

/**
 * One alert as the stage sees it (spec §4): Google's id, its type and source (cut, addresses masked, ruling 909), its dates and,
 * when Google gave a documented value, its status and severity. Never its `data`.
 */
data class GoogleAlert(
    val alertId: String,
    val type: String,
    val source: String,
    val createdAt: Instant,
    val startedAt: Instant?,
    val endedAt: Instant?,
    val updatedAt: Instant?,
    val status: String?,
    val severity: String?,
)

/**
 * Spec §2: the whole read. [reason]: why it is not READ (a code of [AlertCenterRead]); [refused]: `HTTP_{status}[:{reason}]`
 * when the first page was refused (ruling 906). [deletedSkipped]: alerts Google marked for deletion, not counted (ruling 907).
 */
data class AlertListing(
    val read: AlertRead,
    val reason: String?,
    val alerts: List<GoogleAlert>,
    val pages: Int = 0,
    val refused: String? = null,
    val deletedSkipped: Int = 0,
) {
    override fun toString(): String = "AlertListing(read=$read, reason=$reason, alerts=${alerts.size}, pages=$pages, refused=$refused)"

    companion object {
        fun unavailable(reason: String) = AlertListing(AlertRead.UNREAD, reason, emptyList())
    }
}

/**
 * Spec §4.3: what one `alerts.list` page keeps as evidence (Rule 9), rebuilt before it is recorded: per alert only
 * [AlertCenterRead.ALERT_FIELDS] and `metadata`'s [AlertCenterRead.METADATA_FIELDS], type and source as [AlertCenterEvidence.text]
 * keeps them; `nextPageToken` is replaced by whether there was one. Whatever else Google sends (an alert's `data`, its assignee)
 * never reaches a table.
 */
object AlertCenterEvidence {
    private val json = ObjectMapper()
    private val ADDRESS = Regex("[^\\s@<>()\"',;:]+@([A-Za-z0-9.-]+)")

    /** Ruling 909: trimmed, any address reduced to `***@domain`, cut to [AlertCenterRead.MAX_TEXT] without splitting a pair. */
    fun text(raw: String?): String? {
        val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val masked = ADDRESS.replace(t) { "***@${it.groupValues[1]}" }
        if (masked.length <= AlertCenterRead.MAX_TEXT) return masked
        val end = if (Character.isHighSurrogate(masked[AlertCenterRead.MAX_TEXT - 1])) AlertCenterRead.MAX_TEXT - 1 else AlertCenterRead.MAX_TEXT
        return masked.substring(0, end)
    }

    fun rebuild(body: String): String {
        val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return UNREADABLE_BODY
        val out = JsonNodeFactory.instance.objectNode()
        val alerts = root["alerts"]
        if (alerts != null && alerts.isArray) {
            val arr = out.putArray("alerts")
            alerts.forEach { a -> if (a.isObject) arr.add(alert(a)) }
        }
        out.put("radarAlertsOnPage", alerts?.takeIf { it.isArray }?.size() ?: 0)
        out.put("radarHasNextPage", root["nextPageToken"]?.takeIf { it.isTextual && it.asText().isNotBlank() } != null)
        return json.writeValueAsString(out)
    }

    private fun alert(a: JsonNode): ObjectNode {
        val o = JsonNodeFactory.instance.objectNode()
        for (f in AlertCenterRead.ALERT_FIELDS) {
            val v = a[f] ?: continue
            when {
                f == "type" || f == "source" -> text(v.takeIf { it.isTextual }?.asText())?.let { o.put(f, it) }
                f == "alertId" -> v.takeIf { it.isTextual && it.asText().matches(AlertCenterRead.ALERT_ID_SHAPE) }?.let { o.put(f, it.asText()) }
                f == "deleted" -> v.takeIf { it.isBoolean }?.let { o.put(f, it.booleanValue()) }
                else -> v.takeIf { it.isTextual }?.asText()?.takeIf { it.length <= 40 }?.let { o.put(f, it) }
            }
        }
        val m = a["metadata"]
        if (m != null && m.isObject) {
            val mo = o.putObject("metadata")
            m["status"]?.takeIf { it.isTextual && it.asText() in AlertCenterRead.STATUSES }?.let { mo.put("status", it.asText()) }
            m["severity"]?.takeIf { it.isTextual && it.asText() in AlertCenterRead.SEVERITIES }?.let { mo.put("severity", it.asText()) }
        }
        return o
    }

    /**
     * The alerts of one parsed page (spec §2.1). An alert without a usable id or a readable `createTime` makes the page unreadable
     * (null): nothing is then counted from it, rather than an alert being lost silently. A deleted one is returned in the second count.
     */
    fun alerts(root: JsonNode): Pair<List<GoogleAlert>, Int>? {
        val arr = root["alerts"] ?: return emptyList<GoogleAlert>() to 0
        if (!arr.isArray) return null
        var deleted = 0
        val out = mutableListOf<GoogleAlert>()
        for (a in arr) {
            if (!a.isObject) return null
            val id = a["alertId"]?.takeIf { it.isTextual }?.asText()?.takeIf { it.matches(AlertCenterRead.ALERT_ID_SHAPE) } ?: return null
            val created = time(a["createTime"]) ?: return null
            if (a["deleted"]?.takeIf { it.isBoolean }?.booleanValue() == true) { deleted++; continue }
            val m = a["metadata"]?.takeIf { it.isObject }
            out += GoogleAlert(
                alertId = id,
                type = text(a["type"]?.takeIf { it.isTextual }?.asText()) ?: UNKNOWN_TYPE,
                source = text(a["source"]?.takeIf { it.isTextual }?.asText()) ?: UNKNOWN_SOURCE,
                createdAt = created,
                startedAt = time(a["startTime"]),
                endedAt = time(a["endTime"]),
                updatedAt = time(a["updateTime"]),
                status = m?.get("status")?.takeIf { it.isTextual }?.asText()?.takeIf { it in AlertCenterRead.STATUSES },
                severity = m?.get("severity")?.takeIf { it.isTextual }?.asText()?.takeIf { it in AlertCenterRead.SEVERITIES },
            )
        }
        return out to deleted
    }

    private fun time(v: JsonNode?): Instant? = v?.takeIf { it.isTextual }?.asText()?.let { runCatching { Instant.parse(it) }.getOrNull() }

    /** An alert Google named no type or source for: counted, under these words, never dropped. */
    const val UNKNOWN_TYPE = "Unnamed alert type"
    const val UNKNOWN_SOURCE = "Unnamed source"
    /** A 2xx body that is not a JSON object: recorded as this, never verbatim (it may echo anything). */
    const val UNREADABLE_BODY = "{\"radarUnreadable\":true}"
}
