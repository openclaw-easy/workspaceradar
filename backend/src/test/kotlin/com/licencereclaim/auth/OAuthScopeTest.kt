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
    fun `requests exactly the four sensitive scopes and no restricted scope`() {
        assertThat(GoogleOAuthService.SCOPES).containsExactlyInAnyOrder(
            "https://www.googleapis.com/auth/admin.directory.user.readonly",
            "https://www.googleapis.com/auth/admin.reports.usage.readonly",
            "https://www.googleapis.com/auth/apps.licensing",
            "openid", "email", "profile",
        )
    }

    @Test
    fun `no scope is a Gmail, Drive or Calendar content scope`() {
        assertThat(GoogleOAuthService.SCOPES).noneMatch {
            it.contains("auth/gmail.") || it.contains("auth/drive") || it.contains("auth/calendar")
        }
    }
}
