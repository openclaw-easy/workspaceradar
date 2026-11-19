package com.licencereclaim.google

import java.time.Duration

/** Spec 2026-11-19 (admin log) §1.1: the eight groups and how far back each is read. Google keeps the log 180 days. */
enum class AdminLogGroup(val window: Duration) {
    ACCOUNTS(Duration.ofDays(180)),
    OFFBOARDING(Duration.ofDays(180)),
    ADMIN_ACCESS(Duration.ofDays(180)),
    MAIL_ACCESS(Duration.ofDays(180)),
    SIGN_IN(Duration.ofDays(180)),
    /** Ruling 233: domain-wide delegation to an API client, and Marketplace apps installed or removed. */
    APP_ACCESS(Duration.ofDays(180)),
    /** Ruling 234: automatic licence assignment, which can hand a released licence to someone else (ruling 92). */
    LICENSING(Duration.ofDays(180)),
    /** The noisy group: only the timeline and "this week" use it. */
    SETTINGS(Duration.ofDays(35)),
}

/**
 * One event name Radar requests. [targeted]: the event is about one account, named by `USER_EMAIL`. [rawParameters]: the
 * parameters the recorded evidence keeps (spec §1.6; never a long list such as an API scope list, ruling 233); every other parameter is removed before anything is stored.
 */
data class AdminLogEventSpec(val name: String, val group: AdminLogGroup, val targeted: Boolean, val rawParameters: Set<String>)

/** The one table of what is read from the `admin` log. Nothing outside it is ever requested. */
object AdminLogEvents {
    const val RENAME_USER = "RENAME_USER"
    private const val USER = "USER_EMAIL"
    private val VALUES = setOf("OLD_VALUE", "NEW_VALUE", "ORG_UNIT_NAME")
    /** Ruling 232: a setting's values are never kept (live: a Gmail footer rule's value is a whole HTML page). */
    private val APP_SETTING = setOf("APPLICATION_NAME", "SETTING_NAME", "ORG_UNIT_NAME")

    private fun about(name: String, group: AdminLogGroup, vararg extra: String) = AdminLogEventSpec(name, group, true, setOf(USER) + extra)
    private fun setting(name: String, group: AdminLogGroup, params: Set<String>) = AdminLogEventSpec(name, group, false, params)

    val ALL: List<AdminLogEventSpec> = listOf(
        about("SUSPEND_USER", AdminLogGroup.ACCOUNTS),
        about("UNSUSPEND_USER", AdminLogGroup.ACCOUNTS),
        about("DELETE_USER", AdminLogGroup.ACCOUNTS),
        about("UNDELETE_USER", AdminLogGroup.ACCOUNTS),
        about("ARCHIVE_USER", AdminLogGroup.ACCOUNTS),
        about("UNARCHIVE_USER", AdminLogGroup.ACCOUNTS),
        about(RENAME_USER, AdminLogGroup.ACCOUNTS, "NEW_VALUE"),
        about("CREATE_DATA_TRANSFER_REQUEST", AdminLogGroup.OFFBOARDING, "DESTINATION_USER_EMAIL", "APPLICATION_NAME"),
        about("MAIL_ROUTING_DESTINATION_ADDED", AdminLogGroup.OFFBOARDING, "NEW_VALUE"),
        about("MAIL_ROUTING_DESTINATION_REMOVED", AdminLogGroup.OFFBOARDING, "OLD_VALUE"),
        about("REVOKE_3LO_TOKEN", AdminLogGroup.OFFBOARDING),
        about("REVOKE_3LO_DEVICE_TOKENS", AdminLogGroup.OFFBOARDING),
        about("REVOKE_ASP", AdminLogGroup.OFFBOARDING),
        about("RESET_SIGNIN_COOKIES", AdminLogGroup.OFFBOARDING),
        about("GRANT_ADMIN_PRIVILEGE", AdminLogGroup.ADMIN_ACCESS),
        about("REVOKE_ADMIN_PRIVILEGE", AdminLogGroup.ADMIN_ACCESS),
        about("GRANT_DELEGATED_ADMIN_PRIVILEGES", AdminLogGroup.ADMIN_ACCESS),
        about("ASSIGN_ROLE", AdminLogGroup.ADMIN_ACCESS),
        about("UNASSIGN_ROLE", AdminLogGroup.ADMIN_ACCESS),
        about("CREATE_EMAIL_MONITOR", AdminLogGroup.MAIL_ACCESS, "EMAIL_MONITOR_DEST_EMAIL", "END_DATE_TIME"),
        about("DELETE_EMAIL_MONITOR", AdminLogGroup.MAIL_ACCESS, "EMAIL_MONITOR_DEST_EMAIL"),
        about("REQUEST_MAILBOX_DUMP", AdminLogGroup.MAIL_ACCESS),
        about("TURN_OFF_2_STEP_VERIFICATION", AdminLogGroup.SIGN_IN),
        setting("ENFORCE_STRONG_AUTHENTICATION", AdminLogGroup.SIGN_IN, VALUES),
        setting("ALLOW_STRONG_AUTHENTICATION", AdminLogGroup.SIGN_IN, VALUES),
        setting("CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS", AdminLogGroup.SIGN_IN, setOf("ALLOWED_TWO_STEP_VERIFICATION_METHOD", "ORG_UNIT_NAME")),
        setting("WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED", AdminLogGroup.SIGN_IN, VALUES),
        setting("ADD_TO_TRUSTED_OAUTH2_APPS", AdminLogGroup.SIGN_IN, setOf("OAUTH2_APP_NAME", "ORG_UNIT_NAME")),
        setting("UNBLOCK_ALL_THIRD_PARTY_API_ACCESS", AdminLogGroup.SIGN_IN, setOf("ORG_UNIT_NAME")),
        setting("AUTHORIZE_API_CLIENT_ACCESS", AdminLogGroup.APP_ACCESS, setOf("API_CLIENT_NAME")),
        setting("REMOVE_API_CLIENT_ACCESS", AdminLogGroup.APP_ACCESS, setOf("API_CLIENT_NAME")),
        setting("ADD_APPLICATION", AdminLogGroup.APP_ACCESS, setOf("APPLICATION_NAME")),
        setting("REMOVE_APPLICATION", AdminLogGroup.APP_ACCESS, setOf("APPLICATION_NAME")),
        setting("CHANGE_LICENSE_AUTO_ASSIGN", AdminLogGroup.LICENSING, setOf("PRODUCT_NAME", "SKU_NAME", "NEW_VALUE")),
        setting("UPDATE_DYNAMIC_LICENSE", AdminLogGroup.LICENSING, setOf("PRODUCT_NAME", "OLD_VALUE", "NEW_VALUE", "ORG_UNIT_NAME")),
        setting("CHANGE_APPLICATION_SETTING", AdminLogGroup.SETTINGS, APP_SETTING),
        setting("CREATE_APPLICATION_SETTING", AdminLogGroup.SETTINGS, APP_SETTING),
        setting("DELETE_APPLICATION_SETTING", AdminLogGroup.SETTINGS, APP_SETTING),
        setting("CHANGE_EMAIL_SETTING", AdminLogGroup.SETTINGS, setOf("SETTING_NAME", "ORG_UNIT_NAME")),
        setting("CHANGE_GMAIL_SETTING", AdminLogGroup.SETTINGS, setOf("SETTING_NAME", "ORG_UNIT_NAME")),
        setting("CREATE_GMAIL_SETTING", AdminLogGroup.SETTINGS, setOf("SETTING_NAME", "ORG_UNIT_NAME")),
        setting("DELETE_GMAIL_SETTING", AdminLogGroup.SETTINGS, setOf("SETTING_NAME", "ORG_UNIT_NAME")),
    )

    val NAMES: List<String> = ALL.map { it.name }

    private val byName = ALL.associateBy { it.name }

    fun spec(name: String): AdminLogEventSpec? = byName[name]

    fun group(name: String): AdminLogGroup? = byName[name]?.group

    fun namesIn(group: AdminLogGroup): List<String> = ALL.filter { it.group == group }.map { it.name }

    /** The customer's own accounts, kept verbatim in the evidence so the match to a seat can be traced (spec §1.6). */
    val IDENTITY_PARAMETERS = setOf(USER, "DESTINATION_USER_EMAIL")

    val GRANTS = setOf("GRANT_ADMIN_PRIVILEGE", "GRANT_DELEGATED_ADMIN_PRIVILEGES", "ASSIGN_ROLE")
    val ACCESS_REVOKED = setOf("REVOKE_3LO_TOKEN", "REVOKE_3LO_DEVICE_TOKENS", "REVOKE_ASP", "RESET_SIGNIN_COOKIES")
    /** The `SIGN_IN` events that are settings, not about one account: the briefing's "sign-in or app access settings". */
    val SIGN_IN_SETTINGS: Set<String> = namesIn(AdminLogGroup.SIGN_IN).toSet() - "TURN_OFF_2_STEP_VERIFICATION"
    val GMAIL_SETTINGS = setOf("CHANGE_GMAIL_SETTING", "CREATE_GMAIL_SETTING", "DELETE_GMAIL_SETTING")
    val AUTO_LICENSING = setOf("CHANGE_LICENSE_AUTO_ASSIGN", "UPDATE_DYNAMIC_LICENSE")

    /** Live 2026-11-19: making a user super admin logs `ASSIGN_ROLE` with this role name (ruling 230). The name itself is never kept. */
    const val SUPER_ADMIN_ROLE = "_SEED_ADMIN_ROLE"
}
