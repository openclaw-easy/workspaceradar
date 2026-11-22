package com.licencereclaim.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The cheapest guard on the batch's biggest cost risk: adding a Gmail/Drive/Calendar
 * *content* scope moves this product from a free review into an annual CASA security
 * assessment ($500-$4,500/yr, DAST scan, security questionnaire) -- see CLAUDE.md section 3.
 * This is not a technical decision, so it gets a test rather than a code comment.
 */
class OAuthScopeTest {

    @Test
    // Six became seven on 2026-09-25: admin.reports.audit.readonly, for the AI seat view, whose
    // Gemini activity log is an activity report the usage scope cannot read. Changing this list
    // is meant to be a visible decision, which is why it is pinned here rather than inferred.
    fun `requests exactly the seven read-only scopes and no restricted scope`() {
        assertThat(GoogleOAuthService.SCOPES).containsExactlyInAnyOrder(
            "https://www.googleapis.com/auth/admin.directory.user.readonly",
            "https://www.googleapis.com/auth/admin.reports.usage.readonly",
            "https://www.googleapis.com/auth/admin.reports.audit.readonly",
            "https://www.googleapis.com/auth/apps.licensing",
            "openid", "email", "profile",
        )
    }

    @Test
    fun `no scope is a Gmail, Drive or Calendar content scope`() {
        assertThat(GoogleOAuthService.SCOPES).noneMatch {
            it.contains("auth/gmail.") || it.contains("auth/drive") || it.contains("auth/calendar") ||
                it.contains("mail.google.com")
        }
    }

    @Test
    fun `the full set is the connect set plus exactly the directory write scope, and the connect set is unchanged`() {
        assertThat(OAuthScopes.WITH_ACTIONS).containsExactlyInAnyOrderElementsOf(GoogleOAuthService.SCOPES + "https://www.googleapis.com/auth/admin.directory.user")
        assertThat(OAuthScopes.WITH_ACTIONS).noneMatch { it.contains("auth/gmail.") || it.contains("auth/drive") || it.contains("auth/calendar") || it.contains("mail.google.com") }
        assertThat(OAuthScopes.hasDirectoryWrite(listOf("https://www.googleapis.com/auth/admin.directory.user.readonly"))).isFalse()
        assertThat(OAuthScopes.hasDirectoryWrite(OAuthScopes.WITH_ACTIONS)).isTrue()
    }

    @Test
    fun `the security read grant is exactly the three read scopes, none restricted and none on the Connect screen`() {
        assertThat(OAuthScopes.SECURITY_READ).containsExactly(
            "https://www.googleapis.com/auth/cloud-identity.policies.readonly",
            "https://www.googleapis.com/auth/admin.directory.orgunit.readonly",
            "https://www.googleapis.com/auth/admin.directory.rolemanagement.readonly",
        )
        assertThat(OAuthScopes.SECURITY_READ).allMatch { it.endsWith(".readonly") }
        assertThat(OAuthScopes.SECURITY_READ).noneMatch { it.contains("auth/gmail.") || it.contains("auth/drive") || it.contains("auth/calendar") || it.contains("mail.google.com") }
        assertThat(GoogleOAuthService.SCOPES).doesNotContainAnyElementsOf(OAuthScopes.SECURITY_READ)
        assertThat(GrantFeature.SECURITY_READ.scopes).isEqualTo(OAuthScopes.SECURITY_READ)
        assertThat(GrantFeature.DIRECTORY_WRITE.scopes).containsExactly(OAuthScopes.DIRECTORY_WRITE)
        assertThat(GrantFeature.SECURITY_READ.scopes).describedAs("the archive action is dropped: no write scope here (ruling 513)").doesNotContain(OAuthScopes.DIRECTORY_WRITE)
    }

    @Test
    fun `the alert center grant is apps alerts alone, never on the Connect screen (alert center ruling 900)`() {
        assertThat(OAuthScopes.ALERTS_READ).isEqualTo("https://www.googleapis.com/auth/apps.alerts")
        assertThat(GrantFeature.ALERT_CENTER.scopes).containsExactly(OAuthScopes.ALERTS_READ)
        assertThat(GoogleOAuthService.SCOPES).doesNotContain(OAuthScopes.ALERTS_READ)
        assertThat(OAuthScopes.SENSITIVE + OAuthScopes.OPTIONAL).doesNotContain(OAuthScopes.ALERTS_READ)
        assertThat(GrantFeature.fromParameter("ALERT_CENTER")).isEqualTo(GrantFeature.ALERT_CENTER)
        assertThat(GrantFeature.fromParameter("alert_center")).isNull()
    }

    @Test
    fun `a grant link without a feature is the write grant, and an unknown feature is none`() {
        assertThat(GrantFeature.fromParameter(null)).isEqualTo(GrantFeature.DIRECTORY_WRITE)
        assertThat(GrantFeature.fromParameter("")).isEqualTo(GrantFeature.DIRECTORY_WRITE)
        assertThat(GrantFeature.fromParameter("SECURITY_READ")).isEqualTo(GrantFeature.SECURITY_READ)
        assertThat(GrantFeature.fromParameter("DIRECTORY_WRITE")).isEqualTo(GrantFeature.DIRECTORY_WRITE)
        assertThat(GrantFeature.fromParameter("security_read")).isNull()
        assertThat(GrantFeature.fromParameter("ARCHIVE")).isNull()
        assertThat(GrantFeature.fromParameter("GROUPS_READ")).isEqualTo(GrantFeature.GROUPS_READ)
    }

    @Test
    fun `holds compares after mapping Google's long names`() {
        assertThat(OAuthScopes.holds(listOf("https://www.googleapis.com/auth/userinfo.email"), "email")).isTrue()
        assertThat(OAuthScopes.holds(OAuthScopes.SECURITY_READ, OAuthScopes.ROLES_READ)).isTrue()
        assertThat(OAuthScopes.holds(OAuthScopes.SENSITIVE, OAuthScopes.ROLES_READ)).isFalse()
    }

    @Test
    fun `the groups scopes are two, sensitive, never at connect, and neither is a content scope (groups audit ruling 950)`() {
        assertThat(OAuthScopes.GROUPS_READ).containsExactly(
            "https://www.googleapis.com/auth/admin.directory.group.readonly", "https://www.googleapis.com/auth/apps.groups.settings",
        )
        assertThat(OAuthScopes.GROUPS_READ).noneMatch { it.contains("auth/gmail.") || it.contains("auth/drive") || it.contains("auth/calendar") || it.contains("mail.google.com") }
        assertThat(GoogleOAuthService.SCOPES).doesNotContainAnyElementsOf(OAuthScopes.GROUPS_READ)
        assertThat(GrantFeature.GROUPS_READ.scopes).isEqualTo(OAuthScopes.GROUPS_READ)
        assertThat(GrantFeature.GROUPS_READ.scopes).doesNotContain(OAuthScopes.DIRECTORY_WRITE, "https://www.googleapis.com/auth/admin.directory.group")
    }
}
