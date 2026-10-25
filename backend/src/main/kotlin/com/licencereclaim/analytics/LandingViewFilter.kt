package com.licencereclaim.analytics

import com.licencereclaim.api.isSignedIn
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Counts [FunnelEvent.LANDING_VIEW] when the landing page is served: a browser navigation
 * (`Accept: text/html`) to `/` that is not signed in, is not a crawler, and is not the Connect
 * screen showing a refused consent (`connect_error`, which the callback already counted).
 * Signed in means what the API means by it ([isSignedIn]): an admin back after the sign-in
 * expired sees the start page again, and is counted.
 *
 * The referrer and `utm_source` are read only to pick a [TrafficSource] bucket; neither, nor the
 * user agent used to skip crawlers, is stored or sent anywhere.
 */
@Component
class LandingViewFilter(private val analytics: FunnelAnalytics) : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val landing = isLandingView(request)
        chain.doFilter(request, response)
        // Counted after the page was served: an error answer is not a view (a 304 is -- the
        // browser shows the page it holds).
        if (landing && response.status < 400) {
            val source = TrafficSource.of(request.getHeader("Referer"), request.getParameter("utm_source"), request.serverName)
            analytics.record(FunnelEvent.LANDING_VIEW, source, null)
        }
    }

    private fun isLandingView(request: HttpServletRequest): Boolean =
        request.method == "GET" &&
            request.requestURI in LANDING_PATHS &&
            request.getHeader("Accept")?.contains("text/html") == true &&
            request.getParameter("connect_error") == null &&
            !request.isSignedIn() &&
            !isCrawler(request.getHeader("User-Agent"))

    companion object {
        private val LANDING_PATHS = setOf("/", "/index.html")
        private val CRAWLER = Regex("bot|crawl|spider|slurp|preview|monitor|headless|lighthouse|curl|wget|python|java/|go-http|okhttp|axios|node-fetch|httpclient", RegexOption.IGNORE_CASE)

        /** No user agent at all is a script, not a person in a browser. */
        fun isCrawler(userAgent: String?): Boolean = userAgent.isNullOrBlank() || CRAWLER.containsMatchIn(userAgent)
    }
}
