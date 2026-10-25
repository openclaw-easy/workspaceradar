package com.licencereclaim.analytics

import com.licencereclaim.api.MAX_SESSION_AGE
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.signedInAttributes
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import java.time.Instant
import java.util.UUID

/** A recording [FunnelAnalytics], shared by the funnel tests. */
class RecordingAnalytics : FunnelAnalytics {
    data class Recorded(val event: FunnelEvent, val source: TrafficSource?, val reason: String?)

    val events = mutableListOf<Recorded>()

    override fun record(event: FunnelEvent, source: TrafficSource?, reason: String?) {
        events += Recorded(event, source, reason)
    }
}

class LandingViewFilterTest {

    private val analytics = RecordingAnalytics()
    private val filter = LandingViewFilter(analytics)

    private fun browserGet(path: String = "/", configure: MockHttpServletRequest.() -> Unit = {}) =
        MockHttpServletRequest("GET", path).apply {
            serverName = "workspaceradar.com"
            addHeader("Accept", "text/html,application/xhtml+xml")
            addHeader("User-Agent", "Mozilla/5.0 (Macintosh) AppleWebKit/537.36 Chrome/141.0 Safari/537.36")
            configure()
        }

    private fun run(request: MockHttpServletRequest): MockFilterChain =
        MockFilterChain().also { filter.doFilter(request, MockHttpServletResponse(), it) }

    /** A page that was not served is not a view: the count follows the answer, not the request. */
    @Test
    fun `an error answer is not a landing view, a not-modified one is`() {
        val failing = MockFilterChain(object : jakarta.servlet.http.HttpServlet() {
            override fun service(req: jakarta.servlet.http.HttpServletRequest, res: jakarta.servlet.http.HttpServletResponse) { res.status = 500 }
        })
        filter.doFilter(browserGet(), MockHttpServletResponse(), failing)
        assertThat(analytics.events).isEmpty()

        val cached = MockFilterChain(object : jakarta.servlet.http.HttpServlet() {
            override fun service(req: jakarta.servlet.http.HttpServletRequest, res: jakarta.servlet.http.HttpServletResponse) { res.status = 304 }
        })
        filter.doFilter(browserGet(), MockHttpServletResponse(), cached)
        assertThat(analytics.events).hasSize(1)
    }

    @Test
    fun `a signed-out browser opening the landing page is one landing view, with its source`() {
        val chain = run(browserGet { addHeader("Referer", "https://www.google.com/") })

        assertThat(analytics.events).containsExactly(RecordingAnalytics.Recorded(FunnelEvent.LANDING_VIEW, TrafficSource.GOOGLE, null))
        assertThat(chain.request).isNotNull() // the page is still served
    }

    @Test
    fun `utm_source on the landing URL names the source`() {
        run(browserGet { setParameter("utm_source", "chatgpt.com") })

        assertThat(analytics.events.single().source).isEqualTo(TrafficSource.CHATGPT)
    }

    @Test
    fun `crawlers, scripts, other paths, non-page requests, signed-in admins and refused consents are not landing views`() {
        run(browserGet { removeHeader("User-Agent"); addHeader("User-Agent", "Mozilla/5.0 (compatible; Googlebot/2.1)") })
        run(browserGet { removeHeader("User-Agent") })
        run(browserGet("/privacy"))
        run(browserGet("/assets/index.js") { removeHeader("Accept"); addHeader("Accept", "*/*") })
        run(browserGet { method = "HEAD" })
        run(browserGet { setParameter("connect_error", "cancelled") })
        run(browserGet { setSession(MockHttpSession().apply { signedInAttributes(UUID.randomUUID()).forEach(::setAttribute) }) })

        assertThat(analytics.events).isEmpty()
    }

    /**
     * The API ends a sign-in after [MAX_SESSION_AGE] however active the tab. A session past it, or
     * one with no sign-in time, is signed out there, so the start page it gets is a landing view.
     */
    @Test
    fun `a session the API would refuse as expired is a signed-out visitor, and counted`() {
        val expired = signedInAttributes(UUID.randomUUID(), Instant.now().minus(MAX_SESSION_AGE).minusSeconds(60))
        run(browserGet { setSession(MockHttpSession().apply { expired.forEach(::setAttribute) }) })
        run(browserGet { setSession(MockHttpSession().apply { setAttribute(OAuthController.TENANT_ATTRIBUTE, UUID.randomUUID()) }) })

        assertThat(analytics.events.map { it.event }).containsExactly(FunnelEvent.LANDING_VIEW, FunnelEvent.LANDING_VIEW)
    }

    @Test
    fun `common crawler and script user agents are recognised`() {
        listOf("curl/8.4.0", "python-requests/2.31", "Mozilla/5.0 (compatible; bingbot/2.0)", "HeadlessChrome/120", "facebookexternalhit/1.1 preview")
            .forEach { assertThat(LandingViewFilter.isCrawler(it)).describedAs(it).isTrue() }
        assertThat(LandingViewFilter.isCrawler("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) Safari/604.1")).isFalse()
    }
}
