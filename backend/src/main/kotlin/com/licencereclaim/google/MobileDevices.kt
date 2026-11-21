package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Mobile devices spec (2026-11-21) §2: the one table of what Radar reads from Directory `mobiledevices.list`. Nothing outside
 * [FIELDS] is ever requested, and nothing outside [RECORDED_FIELDS] is ever recorded. Google documents no enum values for the
 * four coded fields, so each is normalised from letters only (ruling 1009): a value Radar does not recognise is UNKNOWN, never
 * counted for or against a finding.
 */
object MobileDeviceRead {
    /** Ruling 1002: FULL, because BASIC promises neither the last sync nor the two flags; the mask makes it narrower than BASIC. */
    const val PROJECTION = "FULL"

    /** Ruling 1003: the only fields Google sends. No IMEI, MEID, serial, MAC, operator, accounts, apps or `deviceId`. */
    const val FIELDS = "nextPageToken,mobiledevices(resourceId,email,model,os,type,status,lastSync,deviceCompromisedStatus,encryptionStatus)"

    /** Ruling 1003, 1004: what a recorded page keeps of each device; `resourceId` is used in memory only, never recorded. */
    val RECORDED_FIELDS: List<String> = listOf("email", "model", "os", "type", "status", "lastSync", "deviceCompromisedStatus", "encryptionStatus")

    /** Ruling 1006. */
    const val PAGE_SIZE = 100
    const val MAX_PAGES = 30
    val BUDGET: Duration = Duration.ofSeconds(60)

    /** Ruling 1026: model and OS text as the device reports it, cut to this. */
    const val MAX_TEXT = 80

    /** Ruling 1027: a device whose last sync is older than this at the read is "not synced for 90 days". */
    const val STALE_DAYS = 90L

    // Reason codes, the only text kept about a read that did not finish.
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val REFUSED = "REFUSED"
    const val NOT_READABLE = "NOT_READABLE"
    const val TRANSIENT_ERROR = "TRANSIENT_ERROR"
    const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
    const val TIME_BUDGET = "TIME_BUDGET"
    const val PAGE_CAP = "PAGE_CAP"
    const val REPEATED_TOKEN = "REPEATED_TOKEN"
    const val NOT_SUPPORTED = "NOT_SUPPORTED"

    init {
        require(listOf("imei", "meid", "serialNumber", "hardwareId", "wifiMacAddress", "networkOperator", "otherAccountsInfo", "deviceId", "name", "applications")
            .none { Regex("[(,]$it[,)]").containsMatchIn(FIELDS) }) { "the mask must never ask for a device identifier" }
        require("resourceId" !in RECORDED_FIELDS)
    }
}

enum class DeviceType { ANDROID, IOS, GOOGLE_SYNC, WINDOWS, OTHER }
enum class DeviceStatus { APPROVED, PENDING, BLOCKED, WIPING, WIPED, UNPROVISIONED, UNKNOWN }
enum class DeviceCompromised { COMPROMISED, NOT_COMPROMISED, UNKNOWN }
enum class DeviceEncryption { ENCRYPTED, NOT_ENCRYPTED, UNSUPPORTED, UNKNOWN }

/**
 * One device as Radar reads it. [emails]: the owner addresses, trimmed and lower-cased (matched to seats, never stored).
 * [resourceId]: Google's id, for counting a device once within one read only (ruling 1004).
 */
data class MobileDevice(
    val resourceId: String?,
    val emails: List<String>,
    val type: DeviceType,
    val model: String?,
    val os: String?,
    val status: DeviceStatus,
    val lastSyncAt: Instant?,
    val compromised: DeviceCompromised,
    val encryption: DeviceEncryption,
)

enum class MobileDeviceReadState { READ, PARTIAL, UNREAD }

/**
 * `mobiledevices.list` as one scan read it. [state] READ: every page; PARTIAL: stopped after at least one page ([reason] says
 * why), [devices] are what was read; UNREAD: nothing read, [reason] says why. [pages]: pages read.
 */
data class MobileDeviceListing(
    val state: MobileDeviceReadState,
    val devices: List<MobileDevice>,
    val reason: String? = null,
    val pages: Int = 0,
) {
    companion object {
        fun unavailable(reason: String) = MobileDeviceListing(MobileDeviceReadState.UNREAD, emptyList(), reason, 0)
    }
}

/** Pure: Google's text to Radar's values, and a page to what Radar records of it. */
object MobileDeviceParsing {
    private fun letters(raw: String?): String = raw.orEmpty().lowercase().filter { it in 'a'..'z' }

    fun type(raw: String?): DeviceType {
        val v = letters(raw)
        return when {
            v.isEmpty() -> DeviceType.OTHER
            "android" in v -> DeviceType.ANDROID
            "googlesync" in v -> DeviceType.GOOGLE_SYNC
            "ios" in v -> DeviceType.IOS
            "windows" in v -> DeviceType.WINDOWS
            else -> DeviceType.OTHER
        }
    }

    fun status(raw: String?): DeviceStatus = when (letters(raw)) {
        "approved" -> DeviceStatus.APPROVED
        "pending", "accountpending", "pendingapproval" -> DeviceStatus.PENDING
        "blocked" -> DeviceStatus.BLOCKED
        "wiping", "accountwiping" -> DeviceStatus.WIPING
        "wiped", "accountwiped" -> DeviceStatus.WIPED
        "unprovisioned" -> DeviceStatus.UNPROVISIONED
        else -> DeviceStatus.UNKNOWN
    }

    fun compromised(raw: String?): DeviceCompromised {
        val v = letters(raw)
        return when {
            v.startsWith("nocompromise") || v == "uncompromised" || v == "notcompromised" -> DeviceCompromised.NOT_COMPROMISED
            v == "compromisedetected" || v == "compromised" -> DeviceCompromised.COMPROMISED
            else -> DeviceCompromised.UNKNOWN
        }
    }

    fun encryption(raw: String?): DeviceEncryption = when (letters(raw)) {
        "notencrypted", "unencrypted" -> DeviceEncryption.NOT_ENCRYPTED
        "encrypted" -> DeviceEncryption.ENCRYPTED
        "unsupported", "encryptionunsupported" -> DeviceEncryption.UNSUPPORTED
        else -> DeviceEncryption.UNKNOWN
    }

    /** Ruling 1026: control characters out, trimmed, cut to [MobileDeviceRead.MAX_TEXT]; empty is absent. */
    fun text(raw: String?): String? =
        raw?.filterNot { it.isISOControl() }?.trim()?.take(MobileDeviceRead.MAX_TEXT)?.trim()?.takeIf { it.isNotEmpty() }

    fun time(raw: String?): Instant? = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

    private fun JsonNode?.str(): String? = this?.takeIf { it.isTextual }?.asText()

    /** One item; every field optional (ruling 1009). */
    fun device(node: JsonNode): MobileDevice = MobileDevice(
        resourceId = node["resourceId"].str()?.takeIf { it.isNotBlank() },
        emails = node["email"].let { e -> if (e != null && e.isTextual) listOf(e) else e?.takeIf { it.isArray }?.toList().orEmpty() }
            .mapNotNull { it.str()?.trim()?.lowercase()?.takeIf { e -> e.isNotEmpty() } }.distinct(),
        type = type(node["type"].str()),
        model = text(node["model"].str()),
        os = text(node["os"].str()),
        status = status(node["status"].str()),
        lastSyncAt = time(node["lastSync"].str()),
        compromised = compromised(node["deviceCompromisedStatus"].str()),
        encryption = encryption(node["encryptionStatus"].str()),
    )

    /**
     * Ruling 1028: an address that is not one of [own] (lower-cased) is kept only as `***@domain`; one of [own] is kept as Google wrote
     * it, trimmed (review N-8).
     */
    fun maskAddress(raw: String, own: Set<String>): String {
        val a = raw.trim()
        return if (a.lowercase() in own) a else "***@" + a.lowercase().substringAfterLast('@', "")
    }

    /**
     * Ruling 1003: the body as recorded. Only `kind`, `nextPageToken` and each device's [MobileDeviceRead.RECORDED_FIELDS]; if
     * Google ignored the mask, nothing else reaches the evidence. Owner addresses that are none of [own] (the scan's users) are
     * reduced to `***@domain` (ruling 1028). A body that is not an object is recorded as `{}`.
     */
    fun forRecord(json: ObjectMapper, body: String, own: Set<String> = emptySet()): String {
        val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return "{}"
        val out = json.createObjectNode()
        root["kind"]?.takeIf { it.isTextual }?.let { out.put("kind", it.asText()) }
        root["nextPageToken"]?.takeIf { it.isTextual }?.let { out.put("nextPageToken", it.asText()) }
        val items = root["mobiledevices"]
        if (items != null && items.isArray) {
            val arr = out.putArray("mobiledevices")
            for (item in items) {
                if (!item.isObject) continue
                val kept: ObjectNode = arr.addObject()
                // Review M-6: by type as well as by name. `email` only as strings (a lone string is one address), each masked; the
                // other seven only when textual. Anything else Google might send is left out, never copied whole.
                for (f in MobileDeviceRead.RECORDED_FIELDS) {
                    val v = item[f] ?: continue
                    when {
                        f == "email" && v.isArray -> kept.putArray("email").also { list -> v.forEach { e -> if (e.isTextual) list.add(maskAddress(e.asText(), own)) } }
                        f == "email" && v.isTextual -> kept.putArray("email").add(maskAddress(v.asText(), own))
                        f != "email" && v.isTextual -> kept.put(f, v.asText())
                    }
                }
            }
        }
        return json.writeValueAsString(out)
    }
}
