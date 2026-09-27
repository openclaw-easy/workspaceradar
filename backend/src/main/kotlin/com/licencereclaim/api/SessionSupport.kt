package com.licencereclaim.api

import com.licencereclaim.auth.OAuthController
import jakarta.servlet.http.HttpSession
import java.util.UUID

/**
 * Every handler in this package resolves the tenant the same way: read
 * [OAuthController.TENANT_ATTRIBUTE] back off the [HttpSession] [OAuthController.callback]
 * put it on. No controller here ever takes a tenant id from the request itself (a path
 * variable, a header, a query param) -- that is precisely the shape of bug that would let one
 * tenant read another tenant's data merely by asking for it.
 */
fun HttpSession.tenantId(): UUID? = getAttribute(OAuthController.TENANT_ATTRIBUTE) as? UUID

/**
 * The admin who signed in to this session (audit B15), for attributing what they change. Null
 * for a session created before the callback recorded it; callers then fall back to the stored
 * credential's email, which names whoever consented last.
 */
fun HttpSession.adminEmail(): String? = getAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE) as? String
