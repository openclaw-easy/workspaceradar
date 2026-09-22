package com.licencereclaim.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpSession
import org.slf4j.LoggerFactory
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.security.MessageDigest
import java.util.UUID

/**
 * The two legs of the browser-facing OAuth dance. `state` is generated per authorize call and
 * stashed in the [HttpSession] rather than trusted from the callback's query string alone --
 * a callback whose `state` doesn't match what this session itself put there is a forged or
 * replayed request, and is rejected before the authorization `code` is ever exchanged (an
 * exchange call is not idempotent from Google's side, so a code must never be spent on an
 * unverified callback). The comparison itself is constant-time ([constantTimeEquals]); there
 * is no practical timing oracle on a per-session nonce, but the check costs nothing.
 *
 * There is no Spring Security on the classpath, so nothing rotates the session id for us.
 * Without that rotation, a session cookie planted in a victim's browser *before* consent --
 * which is unauthenticated and worthless on its own -- would become authenticated the moment
 * the victim completes consent on it, and could then read the victim's licence data. A
 * successful callback therefore calls [HttpServletRequest.changeSessionId] on the very same
 * pre-auth session, before it is ever marked authenticated by [TENANT_ATTRIBUTE].
 *
 * A callback carrying `error` (the admin clicked Cancel on Google's consent screen) is
 * reported as a declined consent, distinctly from an invalid/expired state -- this product's
 * whole wedge is effortless connection, and a misleading error at that exact moment undermines
 * it more than most bugs would.
 *
 * Google can grant a *subset* of [GoogleOAuthService.SCOPES] (a partial consent). Provisioning
 * that anyway would create a tenant that looks connected right up until its first scan hits a
 * 403 far from this cause, so a callback with a granted set short of [GoogleOAuthService.SCOPES]
 * is rejected, naming what's missing, before [TenantProvisioner.provision] is ever called.
 */
@RestController
class OAuthController(private val oauth: GoogleOAuthService, private val provisioner: TenantProvisioner) {

    private val log = LoggerFactory.getLogger(OAuthController::class.java)

    @GetMapping("/oauth2/authorize")
    fun authorize(session: HttpSession, response: HttpServletResponse) {
        val state = UUID.randomUUID().toString()
        session.setAttribute(STATE_ATTRIBUTE, state)
        response.sendRedirect(oauth.authorizationUrl(state))
    }

    @GetMapping("/oauth2/callback")
    fun callback(
        @RequestParam state: String,
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) error: String?,
        request: HttpServletRequest,
        session: HttpSession,
        response: HttpServletResponse,
    ) {
        val expectedState = session.getAttribute(STATE_ATTRIBUTE) as? String
        session.removeAttribute(STATE_ATTRIBUTE)

        if (error != null) {
            log.info("OAuth callback: admin did not complete consent (error=$error)")
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Google sign-in was cancelled -- nothing was connected")
            return
        }

        if (expectedState == null || !constantTimeEquals(expectedState, state) || code == null) {
            log.warn("OAuth callback rejected: state mismatch or missing authorization code")
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "invalid or expired OAuth state")
            return
        }

        val token = oauth.exchange(code)

        val missingScopes = GoogleOAuthService.SCOPES.toSet() - token.grantedScopes.toSet()
        if (missingScopes.isNotEmpty()) {
            log.warn("OAuth callback rejected: Google granted only a partial scope set, missing $missingScopes")
            response.sendError(
                HttpServletResponse.SC_BAD_REQUEST,
                "Google granted only partial access; missing: ${missingScopes.joinToString(", ")}",
            )
            return
        }

        val tenant = provisioner.provision(token)
        // Rotate before marking authenticated -- see the class KDoc.
        request.changeSessionId()
        session.setAttribute(TENANT_ATTRIBUTE, tenant.id)
        response.sendRedirect("/")
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    companion object {
        const val STATE_ATTRIBUTE = "oauth_state"
        const val TENANT_ATTRIBUTE = "tenantId"
    }
}
