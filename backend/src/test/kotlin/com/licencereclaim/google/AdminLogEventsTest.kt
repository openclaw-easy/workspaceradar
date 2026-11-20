package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * Spec 2026-11-19 (admin log) §1.1 and rulings 233, 234: 42 admin names in eight groups, each with its window and its whitelist;
 * spec 2026-11-20 §4.1: ten more from the `login` log, in a ninth.
 */
class AdminLogEventsTest {
    @Test
    fun `the spec's thirty-six names and the six added from the live check, in eight groups, and no other`() {
        assertThat(AdminLogEvents.NAMES).hasSize(52).doesNotHaveDuplicates()
        assertThat(AdminLogEvents.ADMIN_NAMES).hasSize(42)
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.ACCOUNTS)).containsExactly(
            "SUSPEND_USER", "UNSUSPEND_USER", "DELETE_USER", "UNDELETE_USER", "ARCHIVE_USER", "UNARCHIVE_USER", "RENAME_USER",
        )
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.OFFBOARDING)).containsExactly(
            "CREATE_DATA_TRANSFER_REQUEST", "MAIL_ROUTING_DESTINATION_ADDED", "MAIL_ROUTING_DESTINATION_REMOVED",
            "REVOKE_3LO_TOKEN", "REVOKE_3LO_DEVICE_TOKENS", "REVOKE_ASP", "RESET_SIGNIN_COOKIES",
        )
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.ADMIN_ACCESS)).containsExactly(
            "GRANT_ADMIN_PRIVILEGE", "REVOKE_ADMIN_PRIVILEGE", "GRANT_DELEGATED_ADMIN_PRIVILEGES", "ASSIGN_ROLE", "UNASSIGN_ROLE",
        )
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.MAIL_ACCESS)).containsExactly("CREATE_EMAIL_MONITOR", "DELETE_EMAIL_MONITOR", "REQUEST_MAILBOX_DUMP")
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.SIGN_IN)).containsExactly(
            "TURN_OFF_2_STEP_VERIFICATION", "ENFORCE_STRONG_AUTHENTICATION", "ALLOW_STRONG_AUTHENTICATION",
            "CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS", "WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED",
            "ADD_TO_TRUSTED_OAUTH2_APPS", "UNBLOCK_ALL_THIRD_PARTY_API_ACCESS",
        )
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.APP_ACCESS)).containsExactly(
            "AUTHORIZE_API_CLIENT_ACCESS", "REMOVE_API_CLIENT_ACCESS", "ADD_APPLICATION", "REMOVE_APPLICATION",
        )
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.LICENSING)).containsExactly("CHANGE_LICENSE_AUTO_ASSIGN", "UPDATE_DYNAMIC_LICENSE")
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.SETTINGS)).containsExactly(
            "CHANGE_APPLICATION_SETTING", "CREATE_APPLICATION_SETTING", "DELETE_APPLICATION_SETTING",
            "CHANGE_EMAIL_SETTING", "CHANGE_GMAIL_SETTING", "CREATE_GMAIL_SETTING", "DELETE_GMAIL_SETTING",
        )
        assertThat(AdminLogEvents.NAMES).doesNotContain("USER_LICENSE_REVOKE", "USER_LICENSE_ASSIGNMENT", "CREATE_USER", "CHANGE_PASSWORD", "ADD_NICKNAME")
        assertThat(AdminLogEvents.NAMES.take(3)).describedAs("the HTTP tests' outage case relies on this order").containsExactly("SUSPEND_USER", "UNSUSPEND_USER", "DELETE_USER")
    }

    @Test
    fun `Google's ten account warnings come from the login log, about the affected account or the actor`() {
        assertThat(AdminLogEvents.LOGIN_NAMES).hasSize(10)
        assertThat(AdminLogEvents.namesIn(AdminLogGroup.GOOGLE_FLAGGED)).containsExactly(
            "account_disabled_password_leak", "account_disabled_hijacked", "account_disabled_generic", "account_disabled_spamming",
            "account_disabled_spamming_through_relay", "suspicious_login", "suspicious_login_less_secure_app", "suspicious_programmatic_login",
            "user_signed_out_due_to_suspicious_session_cookie", "gov_attack_warning",
        )
        AdminLogEvents.ALL.forEach { spec ->
            val login = spec.group == AdminLogGroup.GOOGLE_FLAGGED
            assertThat(spec.application).describedAs(spec.name).isEqualTo(if (login) LogApplication.LOGIN else LogApplication.ADMIN)
            assertThat(spec.name in AdminLogEvents.ADMIN_NAMES).describedAs(spec.name).isEqualTo(!login)
        }
        AdminLogEvents.LOGIN_NAMES.forEach { name ->
            val spec = AdminLogEvents.spec(name)!!
            assertThat(spec.targeted).describedAs(name).isTrue()
            if (name == "gov_attack_warning") {
                assertThat(spec.targetParameter).isNull()
                assertThat(spec.rawParameters).isEmpty()
            } else {
                assertThat(spec.targetParameter).describedAs(name).isEqualTo("affected_email_address")
                assertThat(spec.rawParameters).describedAs(name).containsExactly("affected_email_address")
            }
        }
        assertThat(AdminLogEvents.FLAGGED_DISABLED).hasSize(5).allMatch { it.startsWith("account_disabled_") }
        assertThat(AdminLogEvents.FLAGGED_SUSPICIOUS).containsExactlyInAnyOrder("suspicious_login", "suspicious_login_less_secure_app", "suspicious_programmatic_login")
        assertThat(AdminLogEvents.ADMIN_NAMES).doesNotContainAnyElementsOf(AdminLogEvents.LOGIN_NAMES)
        // The forwarding read has its own request: never one of these.
        assertThat(AdminLogEvents.NAMES).doesNotContain("login_success", "email_forwarding_out_of_domain")
        assertThat(AdminLogGroup.GOOGLE_FLAGGED.window).isEqualTo(Duration.ofDays(180))
    }

    @Test
    fun `settings are read for 35 days and every other group for 180`() {
        assertThat(AdminLogGroup.SETTINGS.window).isEqualTo(Duration.ofDays(35))
        AdminLogGroup.entries.filter { it != AdminLogGroup.SETTINGS }.forEach { assertThat(it.window).describedAs(it.name).isEqualTo(Duration.ofDays(180)) }
    }

    @Test
    fun `no role, device, app id, search query, group address or typed text is on any whitelist`() {
        val never = setOf(
            "ROLE_NAME", "ROLE_ID", "ROLE_ASSIGNMENT_ID", "DEVICE_ID", "DEVICE_TYPE", "APP_ID", "ASP_ID", "SEARCH_QUERY_FOR_DUMP", "GROUP_EMAIL",
            "SETTING_DESCRIPTION", "USER_DEFINED_SETTING_NAME", "APPLICATION_EDITION", "DOMAIN_NAME",
        )
        assertThat(AdminLogEvents.ALL.flatMap { it.rawParameters }).doesNotContainAnyElementsOf(never)
        // Ruling 232: no setting's values, in the tables or the evidence.
        AdminLogEvents.namesIn(AdminLogGroup.SETTINGS).forEach {
            assertThat(AdminLogEvents.spec(it)!!.rawParameters).describedAs(it).doesNotContain("OLD_VALUE", "NEW_VALUE")
        }
        // Ruling 233 and the controller's: the evidence keeps a delegation's client id only, never its (long) scope list.
        assertThat(AdminLogEvents.spec("AUTHORIZE_API_CLIENT_ACCESS")!!.rawParameters).containsExactly("API_CLIENT_NAME")
        assertThat(AdminLogEvents.spec("ASSIGN_ROLE")!!.rawParameters).containsExactly("USER_EMAIL")
        assertThat(AdminLogEvents.spec("GRANT_DELEGATED_ADMIN_PRIVILEGES")!!.rawParameters).containsExactly("USER_EMAIL")
        assertThat(AdminLogEvents.spec("REQUEST_MAILBOX_DUMP")!!.rawParameters).containsExactly("USER_EMAIL")
    }

    @Test
    fun `an event about one account is targeted, and a domain or org unit setting is not`() {
        val targeted = AdminLogEvents.ALL.filter { it.targeted }.map { it.name }.toSet()
        assertThat(targeted).containsAll(AdminLogEvents.namesIn(AdminLogGroup.ACCOUNTS) + AdminLogEvents.namesIn(AdminLogGroup.OFFBOARDING))
        assertThat(targeted).contains("TURN_OFF_2_STEP_VERIFICATION", "REQUEST_MAILBOX_DUMP", "ASSIGN_ROLE")
        assertThat(targeted).doesNotContain(
            "ENFORCE_STRONG_AUTHENTICATION", "CHANGE_APPLICATION_SETTING", "CHANGE_GMAIL_SETTING", "AUTHORIZE_API_CLIENT_ACCESS", "CHANGE_LICENSE_AUTO_ASSIGN",
        )
    }
}
