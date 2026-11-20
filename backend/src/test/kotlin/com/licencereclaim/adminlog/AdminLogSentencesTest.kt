package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogTargetKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Spec §2.3's sentences, verbatim, and the live-check additions (rulings 230, 233, 234). */
class AdminLogSentencesTest {
    private val admin = UUID.randomUUID()
    private val leaver = UUID.randomUUID()
    private val alice = UUID.randomUUID()
    private val labels = AdminLogLabels(mapOf(admin to "admin@x.test", leaver to "leaver@x.test", alice to "alice@x.test"))
    private val zone = ZoneId.of("Europe/Berlin")

    private fun e(name: String, details: Map<String, Any?> = emptyMap(), target: UUID? = leaver, actor: AdminLogActorKind = AdminLogActorKind.SEAT, domain: String? = null) =
        AdminLogEventRow("k", name, AdminLogEvents.group(name)!!, Instant.parse("2026-11-01T09:30:00Z"), actor, admin.takeIf { actor == AdminLogActorKind.SEAT }, domain,
            when { !AdminLogEvents.spec(name)!!.targeted -> AdminLogTargetKind.NONE; target == null -> AdminLogTargetKind.UNMATCHED; else -> AdminLogTargetKind.SEAT },
            target, details, UUID.randomUUID(), Instant.parse("2026-11-02T00:00:00Z"))

    private fun say(name: String, details: Map<String, Any?> = emptyMap(), target: UUID? = leaver, actor: AdminLogActorKind = AdminLogActorKind.SEAT, domain: String? = null) =
        AdminLogSentences.sentence(e(name, details, target, actor, domain), labels, zone)

    @Test
    fun `account, offboarding and mail access sentences, word for word`() {
        assertThat(say("SUSPEND_USER")).isEqualTo("admin@x.test suspended leaver@x.test")
        assertThat(say("UNDELETE_USER")).isEqualTo("admin@x.test restored leaver@x.test")
        assertThat(say("RENAME_USER")).isEqualTo("admin@x.test changed leaver@x.test's address")
        assertThat(say("CREATE_DATA_TRANSFER_REQUEST", mapOf("apps" to listOf("Drive and Docs"), "destinationSeatId" to alice.toString())))
            .isEqualTo("admin@x.test requested a transfer of leaver@x.test's Drive and Docs data to alice@x.test")
        assertThat(say("CREATE_DATA_TRANSFER_REQUEST", mapOf("destinationDomain" to "partner.example")))
            .isEqualTo("admin@x.test requested a transfer of leaver@x.test's data to an address at partner.example")
        assertThat(say("MAIL_ROUTING_DESTINATION_ADDED", mapOf("destinationDomain" to "x.test"))).isEqualTo("admin@x.test routed leaver@x.test's mail to an address at x.test")
        assertThat(say("MAIL_ROUTING_DESTINATION_REMOVED", mapOf("destinationDomain" to "x.test"))).isEqualTo("admin@x.test stopped routing leaver@x.test's mail to an address at x.test")
        assertThat(say("REVOKE_3LO_TOKEN")).isEqualTo("admin@x.test revoked an app's access to leaver@x.test's account")
        assertThat(say("REVOKE_ASP")).isEqualTo("admin@x.test revoked an app password of leaver@x.test")
        assertThat(say("RESET_SIGNIN_COOKIES")).isEqualTo("admin@x.test signed leaver@x.test out of every session")
        assertThat(say("CREATE_EMAIL_MONITOR", mapOf("destinationDomain" to "audit.outside.example", "endsAt" to "2026-12-31T00:00:00Z")))
            .isEqualTo("admin@x.test set up an email monitor copying leaver@x.test's mail to an address at audit.outside.example, until 31 December 2026")
        assertThat(say("REQUEST_MAILBOX_DUMP")).isEqualTo("admin@x.test requested an export of leaver@x.test's mailbox")
    }

    @Test
    fun `admin access and sign-in sentences, with the super admin role worded as such`() {
        assertThat(say("GRANT_ADMIN_PRIVILEGE")).isEqualTo("admin@x.test gave leaver@x.test admin privileges")
        assertThat(say("ASSIGN_ROLE")).isEqualTo("admin@x.test assigned leaver@x.test an admin role")
        assertThat(say("ASSIGN_ROLE", mapOf("superAdminRole" to true))).isEqualTo("admin@x.test made leaver@x.test a super admin")
        assertThat(say("UNASSIGN_ROLE", mapOf("superAdminRole" to true))).isEqualTo("admin@x.test removed super admin from leaver@x.test")
        assertThat(say("TURN_OFF_2_STEP_VERIFICATION")).isEqualTo("admin@x.test turned off 2-step verification for leaver@x.test")
        assertThat(say("ENFORCE_STRONG_AUTHENTICATION", mapOf("oldValue" to "false", "newValue" to "true", "scope" to "DOMAIN"), actor = AdminLogActorKind.OUTSIDE, domain = "partner.example"))
            .isEqualTo("an admin at partner.example changed 2-step verification enforcement for the whole domain: false → true")
        assertThat(say("UNBLOCK_ALL_THIRD_PARTY_API_ACCESS", mapOf("scope" to "GROUP"), actor = AdminLogActorKind.SYSTEM))
            .isEqualTo("Google or an automated process unblocked third-party app access for a group")
        assertThat(say("ADD_TO_TRUSTED_OAUTH2_APPS", mapOf("appName" to "Zoom", "scope" to "/Eng"), actor = AdminLogActorKind.UNKNOWN))
            .isEqualTo("someone the log does not name marked the app Zoom as trusted for /Eng")
        assertThat(say("SUSPEND_USER", target = null)).isEqualTo("admin@x.test suspended an account Radar has no record of")
    }

    @Test
    fun `an actor or target Radar cannot name is never given a name`() {
        // Ruling 243: on a scan without RENAME_USER the stage stores the actor UNKNOWN; a seat kind without a seat, a seat
        // since deleted, or an outside actor without a domain is no person either.
        assertThat(say("SUSPEND_USER", actor = AdminLogActorKind.UNKNOWN)).isEqualTo("someone the log does not name suspended leaver@x.test")
        assertThat(AdminLogSentences.sentence(e("SUSPEND_USER").copy(actorSeatId = null), labels, zone)).isEqualTo("someone the log does not name suspended leaver@x.test")
        assertThat(AdminLogSentences.sentence(e("SUSPEND_USER").copy(actorSeatId = UUID.randomUUID()), labels, zone)).isEqualTo("someone the log does not name suspended leaver@x.test")
        assertThat(say("SUSPEND_USER", actor = AdminLogActorKind.OUTSIDE, domain = null)).isEqualTo("someone the log does not name suspended leaver@x.test")
        assertThat(AdminLogSentences.sentence(e("SUSPEND_USER").copy(targetSeatId = null), labels, zone)).isEqualTo("admin@x.test suspended an account Radar has no record of")
        assertThat(say("SUSPEND_USER", target = UUID.randomUUID())).isEqualTo("admin@x.test suspended an account Radar has no record of")
    }

    @Test
    fun `app access and automatic licensing sentences`() {
        assertThat(say("AUTHORIZE_API_CLIENT_ACCESS", mapOf("client" to "1234567890", "scopeCount" to 3)))
            .isEqualTo("admin@x.test gave the API client 1234567890 domain-wide access (3 scopes)")
        assertThat(say("REMOVE_API_CLIENT_ACCESS", mapOf("client" to "1234567890"))).isEqualTo("admin@x.test removed the domain-wide access of the API client 1234567890")
        assertThat(say("ADD_APPLICATION", mapOf("application" to "Zoom"))).isEqualTo("admin@x.test installed the app Zoom")
        assertThat(say("REMOVE_APPLICATION", mapOf("application" to "Zoom"))).isEqualTo("admin@x.test removed the app Zoom")
        assertThat(say("CHANGE_LICENSE_AUTO_ASSIGN", mapOf("product" to "Google Workspace", "sku" to "Business Starter", "newValue" to "true")))
            .isEqualTo("admin@x.test turned automatic licensing on for Google Workspace (Business Starter)")
        assertThat(say("CHANGE_LICENSE_AUTO_ASSIGN", mapOf("product" to "Google Workspace", "newValue" to "false")))
            .isEqualTo("admin@x.test turned automatic licensing off for Google Workspace")
        assertThat(say("UPDATE_DYNAMIC_LICENSE", mapOf("product" to "Google Workspace", "oldValue" to "OFF", "newValue" to "ON", "scope" to "/Eng")))
            .isEqualTo("admin@x.test changed automatic licensing of Google Workspace for /Eng: OFF → ON")
    }

    @Test
    fun `a setting line names the setting and what happened, never a value`() {
        assertThat(AdminLogSentences.settingLine("Spam filter", "CHANGE_APPLICATION_SETTING", "CHANGE_APPLICATION_SETTING", 1)).isEqualTo("Spam filter changed")
        assertThat(AdminLogSentences.settingLine("Footer rule", "CREATE_APPLICATION_SETTING", "CREATE_APPLICATION_SETTING", 1)).isEqualTo("Footer rule added")
        assertThat(AdminLogSentences.settingLine("Footer rule", "CREATE_APPLICATION_SETTING", "DELETE_APPLICATION_SETTING", 2)).isEqualTo("Footer rule removed (changed 2 times)")
        assertThat(AdminLogSentences.settingLine("Autoforwarding", "CHANGE_APPLICATION_SETTING", "CHANGE_APPLICATION_SETTING", 3)).isEqualTo("Autoforwarding changed (changed 3 times)")
    }
}
