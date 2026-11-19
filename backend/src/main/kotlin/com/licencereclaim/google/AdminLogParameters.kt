package com.licencereclaim.google

import java.time.Instant
import java.time.OffsetDateTime

/** One event parameter as Google sent it: `value`, or `multiValue`; a `boolValue` or `intValue` is read as text into [value]. */
data class AdminLogParameter(val name: String, val value: String?, val multiValue: List<String>)

/**
 * Spec 2026-11-19 (admin log) §1.4: what `admin_log_event.details` keeps, by whitelist. Everything else is dropped here,
 * before anything is stored. Addresses are rewritten `***@domain`, then each value is cut (ruling 204).
 */
object AdminLogParameters {
    const val MAX_VALUE = 120
    const val MAX_APP = 100
    const val MAX_APPS = 10
    private val ADDRESS = Regex("""[A-Za-z0-9._%+'-]+@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+)""")

    fun withoutLocalParts(text: String): String = ADDRESS.replace(text) { "***@${it.groupValues[1].lowercase()}" }

    fun cut(text: String, max: Int = MAX_VALUE): String = if (text.length <= max) text else text.take(max - 1) + "…"

    fun kept(text: String, max: Int = MAX_VALUE): String = cut(withoutLocalParts(text.trim()), max)

    /** The domain of an address, lower-cased; null for anything that is not one. */
    fun domainOf(address: String?): String? =
        address?.trim()?.takeIf { '@' in it }?.substringAfterLast('@')?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() && '.' in it }

    /** Ruling 201: RFC 3339, or an epoch number (seconds below 10^11, else milliseconds). Anything else is no time. */
    fun time(raw: String?): Instant? {
        val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        t.toLongOrNull()?.let { n -> return if (kotlin.math.abs(n) < 100_000_000_000L) Instant.ofEpochSecond(n) else Instant.ofEpochMilli(n) }
        return runCatching { OffsetDateTime.parse(t).toInstant() }.getOrNull()
    }

    /** `AUTHORIZE_API_CLIENT_ACCESS`'s `API_SCOPES`, as `multiValue` or a comma list; counted the same in `details` and in the evidence (ruling 237). */
    fun scopes(params: List<AdminLogParameter>): List<String> {
        val p = params.firstOrNull { it.name == "API_SCOPES" }
        return (p?.multiValue?.takeIf { it.isNotEmpty() } ?: p?.value?.split(',').orEmpty()).map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun details(name: String, params: List<AdminLogParameter>): Map<String, Any> {
        fun one(p: String): String? = params.firstOrNull { it.name == p }
            ?.let { it.value ?: it.multiValue.takeIf { m -> m.isNotEmpty() }?.joinToString(", ") }
            ?.takeIf { it.isNotBlank() }
        // Ruling 205: the group's address is never kept, only that a group was the scope.
        fun scope(): String = if (params.any { it.name == "GROUP_EMAIL" }) "GROUP" else one("ORG_UNIT_NAME")?.let { kept(it) } ?: "DOMAIN"
        val out = linkedMapOf<String, Any>()
        fun put(key: String, value: String?) { if (value != null) out[key] = kept(value) }
        fun domain(p: String) { domainOf(one(p))?.let { out["destinationDomain"] = cut(it) } }
        when (name) {
            "CREATE_DATA_TRANSFER_REQUEST" -> {
                val p = params.firstOrNull { it.name == "APPLICATION_NAME" }
                val apps = (p?.multiValue?.takeIf { it.isNotEmpty() } ?: listOfNotNull(p?.value)).filter { it.isNotBlank() }
                if (apps.isNotEmpty()) out["apps"] = apps.take(MAX_APPS).map { kept(it, MAX_APP) }
            }
            "MAIL_ROUTING_DESTINATION_ADDED" -> domain("NEW_VALUE")
            "MAIL_ROUTING_DESTINATION_REMOVED" -> domain("OLD_VALUE")
            "CREATE_EMAIL_MONITOR" -> { domain("EMAIL_MONITOR_DEST_EMAIL"); put("endsAt", one("END_DATE_TIME")) }
            "DELETE_EMAIL_MONITOR" -> domain("EMAIL_MONITOR_DEST_EMAIL")
            "ENFORCE_STRONG_AUTHENTICATION", "ALLOW_STRONG_AUTHENTICATION", "WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED" -> {
                put("oldValue", one("OLD_VALUE")); put("newValue", one("NEW_VALUE")); out["scope"] = scope()
            }
            "CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS" -> { put("method", one("ALLOWED_TWO_STEP_VERIFICATION_METHOD")); out["scope"] = scope() }
            "ADD_TO_TRUSTED_OAUTH2_APPS" -> { put("appName", one("OAUTH2_APP_NAME")); out["scope"] = scope() }
            "UNBLOCK_ALL_THIRD_PARTY_API_ACCESS" -> out["scope"] = scope()
            // Ruling 232: a setting's name and where it applies, never its values.
            "CHANGE_APPLICATION_SETTING", "CREATE_APPLICATION_SETTING", "DELETE_APPLICATION_SETTING" -> {
                put("application", one("APPLICATION_NAME")); put("setting", one("SETTING_NAME")); out["scope"] = scope()
            }
            "CHANGE_EMAIL_SETTING" -> { put("setting", one("SETTING_NAME")); out["scope"] = scope() }
            in AdminLogEvents.GMAIL_SETTINGS -> { put("setting", one("SETTING_NAME")); out["scope"] = scope() }
            // Ruling 230: the role's name is not kept (Google: not for persistent data); only whether it is the super admin role.
            "ASSIGN_ROLE", "UNASSIGN_ROLE" -> if (one("ROLE_NAME") == AdminLogEvents.SUPER_ADMIN_ROLE) out["superAdminRole"] = true
            // Ruling 233: the client and how many scopes; the scope list only when it is short.
            "AUTHORIZE_API_CLIENT_ACCESS" -> {
                put("client", one("API_CLIENT_NAME"))
                val list = scopes(params)
                out["scopeCount"] = list.size
                list.joinToString(", ").takeIf { list.isNotEmpty() && it.length <= MAX_VALUE }?.let { out["scopes"] = it }
            }
            "REMOVE_API_CLIENT_ACCESS" -> put("client", one("API_CLIENT_NAME"))
            "ADD_APPLICATION", "REMOVE_APPLICATION" -> put("application", one("APPLICATION_NAME"))
            "CHANGE_LICENSE_AUTO_ASSIGN" -> { put("product", one("PRODUCT_NAME")); put("sku", one("SKU_NAME")); put("newValue", one("NEW_VALUE")) }
            "UPDATE_DYNAMIC_LICENSE" -> {
                put("product", one("PRODUCT_NAME")); put("oldValue", one("OLD_VALUE")); put("newValue", one("NEW_VALUE")); out["scope"] = scope()
            }
        }
        return out
    }
}
