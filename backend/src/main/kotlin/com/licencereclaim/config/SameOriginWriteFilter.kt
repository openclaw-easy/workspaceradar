package com.licencereclaim.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.net.URI

/**
 * Refuses a state-changing request that a browser says came from another origin.
 *
 * The session cookie is `SameSite=Lax`, and that is what keeps other *sites* from sending it on
 * a POST, PUT or DELETE. But a browser counts every subdomain of our registrable domain as the
 * same site: a taken-over marketing or docs subdomain could post to disconnect or change
 * settings with the admin's cookie attached. This closes that gap by checking *origin*, not
 * site:
 *  - `Sec-Fetch-Site` (sent by every current browser) must be `same-origin`, or `none` for a
 *    request the user typed or bookmarked.
 *  - An older browser without it: an `Origin` header, when sent, must name this host.
 *  - Neither header: not a browser, so no ambient cookie to abuse. Allowed. That is also what a
 *    mail provider's one-click unsubscribe POST (RFC 8058) looks like.
 *
 * Safe methods are never checked: every GET here is a read.
 */
@Component
class SameOriginWriteFilter : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        if (request.method.uppercase() !in SAFE_METHODS && isCrossOrigin(request)) {
            response.status = HttpServletResponse.SC_FORBIDDEN
            response.contentType = "application/json"
            response.writer.write("""{"error":"cross_origin"}""")
            return
        }
        chain.doFilter(request, response)
    }

    private fun isCrossOrigin(request: HttpServletRequest): Boolean {
        val fetchSite = request.getHeader("Sec-Fetch-Site")
        if (fetchSite != null) return fetchSite !in ALLOWED_FETCH_SITES
        val origin = request.getHeader("Origin") ?: return false
        val originHost = runCatching { URI(origin).authority }.getOrNull() ?: return true
        val host = request.getHeader("X-Forwarded-Host")?.substringBefore(',')?.trim() ?: request.getHeader("Host")
        return host == null || !originHost.equals(host, ignoreCase = true)
    }

    companion object {
        private val SAFE_METHODS = setOf("GET", "HEAD", "OPTIONS", "TRACE")
        private val ALLOWED_FETCH_SITES = setOf("same-origin", "none")
    }
}
