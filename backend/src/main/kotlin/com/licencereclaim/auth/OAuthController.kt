package com.licencereclaim.auth

import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpSession
import org.slf4j.LoggerFactory
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * The two legs of the browser-facing OAuth dance. `state` is generated per authorize call and
 * stashed in the [HttpSession] rather than trusted from the callback's query string alone --
 * a callback whose `state` doesn't match what this session itself put there is a forged or
 * replayed request, and is rejected before the authorization `code` is ever exchanged (an
 * exchange call is not idempotent from Google's side, so a code must never be spent on an
 * unverified callback).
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
        session: HttpSession,
        response: HttpServletResponse,
    ) {
        val expectedState = session.getAttribute(STATE_ATTRIBUTE) as? String
        session.removeAttribute(STATE_ATTRIBUTE)

        if (expectedState == null || expectedState != state || code == null) {
            log.warn("OAuth callback rejected: state mismatch or missing authorization code")
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "invalid or expired OAuth state")
            return
        }

        val token = oauth.exchange(code)
        val tenant = provisioner.provision(token)
        session.setAttribute(TENANT_ATTRIBUTE, tenant.id)
        response.sendRedirect("/")
    }

    companion object {
        const val STATE_ATTRIBUTE = "oauth_state"
        const val TENANT_ATTRIBUTE = "tenantId"
    }
}
