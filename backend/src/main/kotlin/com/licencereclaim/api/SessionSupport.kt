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
