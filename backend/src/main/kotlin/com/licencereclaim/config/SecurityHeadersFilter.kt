package com.licencereclaim.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import com.licencereclaim.api.isSignedIn
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Security headers on every response (audit B18). No Spring Security is on the classpath, so
 * nothing else sets them, and they must not depend on whatever proxy ends up in front.
 *
 * The CSP is written for the page this app serves (the Vite build of `frontend/index.html`):
 *  - `script-src` allows the one inline script by hash, never `'unsafe-inline'`.
 *    `SecurityHeadersTest` fails if that script changes and [INLINE_SCRIPT_HASH] does not.
 *  - `style-src` needs `'unsafe-inline'`: Emotion (MUI) injects its styles at runtime.
 *  - Fonts are self-hosted and every API call is same-origin. The one exception is Google
 *    Analytics ([GA_SCRIPT], [GA_BEACONS]), loaded by the start page only after consent, and
 *    allowed only in that document's policy ([LANDING_CSP]).
 * Sign-in leaves through a top-level redirect to Google, which a CSP does not govern.
 */
@Component
class SecurityHeadersFilter : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        response.setHeader("X-Content-Type-Options", "nosniff")
        response.setHeader("X-Frame-Options", "DENY")
        response.setHeader("Referrer-Policy", "same-origin")
        // Camera, microphone and location are never asked for; saying so stops any injected script asking.
        response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
        // Ignored by browsers over plain http, so harmless in local dev; the session cookie is
        // already `secure`, so this app is only usable over TLS anyway.
        response.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
        response.setHeader("Content-Security-Policy", if (isSignedOutLandingPage(request)) LANDING_CSP else CSP)
        // Seat lists, CSVs and the PDF carry employee emails and org units: never written to a
        // browser or proxy cache, where the next user of a shared machine could find them.
        if (request.requestURI.startsWith("/api/")) response.setHeader("Cache-Control", "no-store")
        // The page at `/` gets a different policy signed in and signed out, so a browser must never
        // reuse one for the other: it revalidates every time (a 304 carries the current headers).
        if (request.requestURI in LANDING_PATHS) {
            response.setHeader("Cache-Control", "no-cache")
            response.setHeader("Vary", "Cookie")
        }
        chain.doFilter(request, response)
    }

    /**
     * The start page as a signed-out visitor loads it: the one document that may load Google
     * Analytics after consent. Every other response, the signed-in app's own document at `/`
     * included, keeps the strict policy, so an injection anywhere else can never reach Google's
     * hosts (googletagmanager.com can serve any container, which would be a CSP bypass).
     * "Signed in" is the API's own rule, so a sign-in past its absolute lifetime gets this page.
     */
    private fun isSignedOutLandingPage(request: HttpServletRequest): Boolean =
        request.method == "GET" &&
            request.requestURI in LANDING_PATHS &&
            !request.isSignedIn()

    companion object {
        /** `document.documentElement.classList.add("js");` in frontend/index.html. */
        const val INLINE_SCRIPT_HASH = "'sha256-WZRJfWvsnNCPcxzZwvyhovnZGqhZaC+8gPGPRbx6wTk='"

        /**
         * Google Analytics, which the start page loads only after the visitor accepts the consent
         * banner (frontend/src/lib/analytics.ts). Google's documented hosts for GA4 with Google
         * signals off: the script from googletagmanager.com, the measurement hits to
         * google-analytics.com (EU: region1.) and analytics.google.com. Nothing else.
         */
        const val GA_SCRIPT = "https://www.googletagmanager.com"
        const val GA_BEACONS = "https://*.google-analytics.com https://*.analytics.google.com https://*.googletagmanager.com"

        private val LANDING_PATHS = setOf("/", "/index.html")

        private fun policy(scriptExtra: String, beacons: String) = listOf(
            "default-src 'self'",
            "script-src 'self' $INLINE_SCRIPT_HASH$scriptExtra",
            "style-src 'self' 'unsafe-inline'",
            "img-src 'self' data:$beacons",
            "font-src 'self'",
            "connect-src 'self'$beacons",
            "object-src 'none'",
            "base-uri 'self'",
            "form-action 'self'",
            "frame-ancestors 'none'",
        ).joinToString("; ")

        /** Every response but the signed-out start page: nothing but this origin. */
        val CSP = policy("", "")

        /** The signed-out start page: [CSP] plus Google Analytics' hosts. */
        val LANDING_CSP = policy(" $GA_SCRIPT", " $GA_BEACONS")
    }
}
