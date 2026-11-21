package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogParameters
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.savings.SavingsLabels
import java.time.ZoneId
import java.util.UUID

/** Who did it and to whom, as the app names people (spec §2.3; the email never does). */
class AdminLogLabels(
    private val emails: Map<UUID, String>,
    /** Ruling 867: the daily read declines to guess, so its unmatched target is one the next scan matches. */
    private val unmatchedTarget: String = NO_RECORD,
) {
    fun actor(e: AdminLogEventRow): String = when (e.actorKind) {
        AdminLogActorKind.SEAT -> e.actorSeatId?.let(emails::get) ?: UNNAMED
        AdminLogActorKind.OUTSIDE -> e.actorDomain?.let { "an admin at $it" } ?: UNNAMED
        AdminLogActorKind.SYSTEM -> "Google or an automated process"
        // Ruling 243: also every actor on a scan that could not read RENAME_USER; never a guessed person.
        AdminLogActorKind.UNKNOWN -> UNNAMED
    }

    fun target(e: AdminLogEventRow): String =
        e.targetSeatId?.takeIf { e.targetKind == AdminLogTargetKind.SEAT }?.let(emails::get) ?: unmatchedTarget

    fun seat(id: String?): String? = id?.let { runCatching { UUID.fromString(it) }.getOrNull() }?.let(emails::get)

    companion object {
        private const val UNNAMED = "someone the log does not name"
        const val NO_RECORD = "an account Radar has no record of"
        const val MATCHED_NEXT_SCAN = "an account Radar matches at the next scan"
    }
}

/** Spec 2026-11-19 (admin log) §2.3's table, verbatim, and rulings 230, 232 to 234. Pure. */
object AdminLogSentences {
    fun scope(e: AdminLogEventRow): String = when (val s = e.details["scope"] as? String) {
        null, "DOMAIN" -> "the whole domain"
        "GROUP" -> "a group"
        else -> s
    }

    fun sentence(e: AdminLogEventRow, l: AdminLogLabels, zone: ZoneId): String {
        val a = l.actor(e)
        val t = l.target(e)
        fun d(k: String) = e.details[k]?.toString()
        fun values() = "${d("oldValue") ?: "—"} → ${d("newValue") ?: "—"}"
        val superAdmin = e.details["superAdminRole"] == true
        val domain = d("destinationDomain") ?: "another domain"
        val product = (d("product") ?: "a product") + (d("sku")?.let { " ($it)" } ?: "")
        return when (e.name) {
            "GRANT_ADMIN_PRIVILEGE" -> "$a gave $t admin privileges"
            "REVOKE_ADMIN_PRIVILEGE" -> "$a removed admin privileges from $t"
            "GRANT_DELEGATED_ADMIN_PRIVILEGES" -> "$a gave $t a delegated admin privilege"
            "ASSIGN_ROLE" -> if (superAdmin) "$a made $t a super admin" else "$a assigned $t an admin role"
            "UNASSIGN_ROLE" -> if (superAdmin) "$a removed super admin from $t" else "$a removed an admin role from $t"
            "TURN_OFF_2_STEP_VERIFICATION" -> "$a turned off 2-step verification for $t"
            "ENFORCE_STRONG_AUTHENTICATION" -> "$a changed 2-step verification enforcement for ${scope(e)}: ${values()}"
            "ALLOW_STRONG_AUTHENTICATION" -> "$a changed whether users may use 2-step verification: ${values()}"
            "CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS" -> "$a set the allowed 2-step verification methods for ${scope(e)} to ${d("method") ?: "—"}"
            "WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED" -> "$a changed less secure app access for ${scope(e)}: ${values()}"
            "ADD_TO_TRUSTED_OAUTH2_APPS" -> "$a marked the app ${d("appName") ?: "an app"} as trusted for ${scope(e)}"
            "UNBLOCK_ALL_THIRD_PARTY_API_ACCESS" -> "$a unblocked third-party app access for ${scope(e)}"
            "CREATE_EMAIL_MONITOR" -> "$a set up an email monitor copying $t's mail to an address at $domain" + (d("endsAt")?.let { ", until ${dateOf(it, zone)}" } ?: "")
            "DELETE_EMAIL_MONITOR" -> "$a removed an email monitor on $t's mail"
            "REQUEST_MAILBOX_DUMP" -> "$a requested an export of $t's mailbox"
            "SUSPEND_USER" -> "$a suspended $t"
            "UNSUSPEND_USER" -> "$a unsuspended $t"
            "DELETE_USER" -> "$a deleted $t"
            "UNDELETE_USER" -> "$a restored $t"
            "ARCHIVE_USER" -> "$a archived $t"
            "UNARCHIVE_USER" -> "$a unarchived $t"
            "RENAME_USER" -> "$a changed $t's address"
            "CREATE_DATA_TRANSFER_REQUEST" -> {
                val apps = (e.details["apps"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
                val destination = l.seat(d("destinationSeatId")) ?: d("destinationDomain")?.let { "an address at $it" } ?: "another account"
                "$a requested a transfer of $t's ${if (apps.isEmpty()) "" else apps.joinToString(", ") + " "}data to $destination"
            }
            "MAIL_ROUTING_DESTINATION_ADDED" -> "$a routed $t's mail to an address at $domain"
            "MAIL_ROUTING_DESTINATION_REMOVED" -> "$a stopped routing $t's mail to an address at $domain"
            "REVOKE_3LO_TOKEN" -> "$a revoked an app's access to $t's account"
            "REVOKE_3LO_DEVICE_TOKENS" -> "$a revoked a device's access to $t's account"
            "REVOKE_ASP" -> "$a revoked an app password of $t"
            "RESET_SIGNIN_COOKIES" -> "$a signed $t out of every session"
            "AUTHORIZE_API_CLIENT_ACCESS" -> {
                val n = (e.details["scopeCount"] as? Number)?.toInt()
                "$a gave the API client ${d("client") ?: "an API client"} domain-wide access" + (n?.let { " ($it ${if (it == 1) "scope" else "scopes"})" } ?: "")
            }
            "REMOVE_API_CLIENT_ACCESS" -> "$a removed the domain-wide access of the API client ${d("client") ?: "an API client"}"
            "ADD_APPLICATION" -> "$a installed the app ${d("application") ?: "an app"}"
            "REMOVE_APPLICATION" -> "$a removed the app ${d("application") ?: "an app"}"
            "CHANGE_LICENSE_AUTO_ASSIGN" -> when (d("newValue")?.lowercase()) {
                "true" -> "$a turned automatic licensing on for $product"
                "false" -> "$a turned automatic licensing off for $product"
                else -> "$a changed automatic licensing for $product: ${d("newValue") ?: "—"}"
            }
            "UPDATE_DYNAMIC_LICENSE" -> "$a changed automatic licensing of ${d("product") ?: "a product"} for ${scope(e)}: ${values()}"
            else -> "$a changed ${AdminLogSettings.setting(e).ifEmpty { "a setting" }}"
        }
    }

    /** Ruling 232: the setting and what happened, never its values; "(changed {k} times)" when it changed more than once that day. */
    fun settingLine(setting: String, firstName: String, lastName: String, times: Int): String {
        val what = when {
            lastName.startsWith("DELETE_") -> "$setting removed"
            firstName.startsWith("CREATE_") && times == 1 -> "$setting added"
            else -> "$setting changed"
        }
        return if (times > 1) "$what (changed $times times)" else what
    }

    /** A date Google gave as text, in the tenant's zone ("31 December 2026"), or the text as given when it is no time. */
    fun dateOf(raw: String, zone: ZoneId): String =
        AdminLogParameters.time(raw)?.atZone(zone)?.toLocalDate()?.format(SavingsLabels.longDate) ?: raw
}
