package com.licencereclaim.api

import com.licencereclaim.auth.OAuthController
import jakarta.servlet.http.HttpServletRequest
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Every handler in this package resolves the tenant the same way: read
 * [OAuthController.TENANT_ATTRIBUTE] back off the session [OAuthController.callback] put it
 * on. No controller here ever takes a tenant id from the request itself (a path variable, a
 * header, a query param) -- that is precisely the shape of bug that would let one tenant read
 * another tenant's data merely by asking for it.
 *
 * **Never creates a session.** Handlers take the [HttpServletRequest] and read the session
 * with `getSession(false)`, not an `HttpSession` parameter: Spring resolves that parameter
 * with `getSession(true)`, so every anonymous API request used to allocate a server-side
 * session that lived in heap for the idle timeout. A flood of them was an unbounded memory
 * cost for no work at all.
 *
 * **Absolute lifetime.** The idle timeout alone never ends a session while a tab stays open,
 * because the frontend polls. We check super-admin status only at connect time, so an admin
 * demoted or removed at Google would keep reading the tenant's data for as long as their tab
 * lived. A session older than [MAX_SESSION_AGE] since sign-in is invalidated here and answers
 * 401, which sends the admin back through consent (and the super-admin check). A session with
 * no sign-in time is treated the same way: only [OAuthController.callback] creates an
 * authenticated session, and it always records one.
 */
fun HttpServletRequest.tenantId(now: Instant = Instant.now()): UUID? {
    val session = getSession(false) ?: return null
    val tenantId = session.getAttribute(OAuthController.TENANT_ATTRIBUTE) as? UUID ?: return null
    val signedInAt = session.getAttribute(OAuthController.SIGNED_IN_AT_ATTRIBUTE) as? Instant
    if (signedInAt == null || now.isAfter(signedInAt.plus(MAX_SESSION_AGE))) {
        session.invalidate()
        return null
    }
    return tenantId
}

/**
 * Whether this request is signed in, by exactly the rule the API applies ([tenantId]), for code
 * outside a handler that must agree with it: the start page's CSP and its landing-view count. A
 * session past [MAX_SESSION_AGE] is signed out here too, and is invalidated as the API would.
 */
fun HttpServletRequest.isSignedIn(now: Instant = Instant.now()): Boolean = tenantId(now) != null

/**
 * The admin who signed in to this session (audit B15), for attributing what they change. Null
 * for a session created before the callback recorded it; callers then fall back to the stored
 * credential's email, which names whoever consented last.
 */
fun HttpServletRequest.adminEmail(): String? =
    getSession(false)?.getAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE) as? String

/** How long a sign-in lasts, however active the tab. A working day, with margin. */
val MAX_SESSION_AGE: Duration = Duration.ofHours(12)
