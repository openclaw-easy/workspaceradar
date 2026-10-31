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
}
