package com.licencereclaim

import com.licencereclaim.auth.OAuthController
import com.licencereclaim.signedIn
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import java.time.Instant
import java.util.UUID

/**
 * A session as [OAuthController.callback] leaves it: the tenant and the sign-in time. Both
 * are required -- [com.licencereclaim.api.tenantId] treats a session with no sign-in time as
 * expired, so a tenant attribute on its own no longer authenticates.
 */
fun MockHttpServletRequestDsl.signedIn(tenantId: UUID, at: Instant = Instant.now()) {
    sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
    sessionAttr(OAuthController.SIGNED_IN_AT_ATTRIBUTE, at)
}

/** The same, for a test that builds its own session. */
fun signedInAttributes(tenantId: UUID, at: Instant = Instant.now()): Map<String, Any> = mapOf(
    OAuthController.TENANT_ATTRIBUTE to tenantId,
    OAuthController.SIGNED_IN_AT_ATTRIBUTE to at,
)
