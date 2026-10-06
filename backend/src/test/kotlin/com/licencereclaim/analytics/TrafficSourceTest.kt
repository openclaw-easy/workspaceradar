package com.licencereclaim.analytics

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.api.Test

class TrafficSourceTest {

    private val own = "workspaceradar.com"

    @ParameterizedTest
    @CsvSource(
        "https://www.google.com/, google",
        "https://www.google.de/search?q=x, google",
        "https://gemini.google.com/app, gemini",
        "https://workspace.google.com/marketplace/app/x, marketplace",
        "https://www.bing.com/search?q=x, bing",
        "https://duckduckgo.com/, other_search",
        "https://www.ecosia.org/search, other_search",
        "https://chatgpt.com/, chatgpt",
        "https://www.perplexity.ai/search/x, perplexity",
        "https://claude.ai/chat/x, claude",
        "https://copilot.microsoft.com/, copilot",
        "https://news.ycombinator.com/item?id=1, other",
        "https://workspaceradar.com/privacy, direct",
        "android-app://com.google.android.googlequicksearchbox/https/www.google.com, google",
        "https://www.google.co.uk/, google",
        "https://claudette-blog.example/, other",
        "https://notbing.com/, other",
        "https://chat.openai.com/, chatgpt",
        "https://www.workspaceradar.com/, direct",
    )
    fun `a referrer is reduced to its bucket`(referer: String, expected: String) {
        assertThat(TrafficSource.of(referer, null, own).code).isEqualTo(expected)
    }

    @Test
    fun `no referrer, or one that is not a URL, is direct`() {
        assertThat(TrafficSource.of(null, null, own)).isEqualTo(TrafficSource.DIRECT)
        assertThat(TrafficSource.of("", null, own)).isEqualTo(TrafficSource.DIRECT)
        assertThat(TrafficSource.of("not a url at all", null, own)).isEqualTo(TrafficSource.DIRECT)
    }

    @Test
    fun `a known utm_source wins over the referrer, an unknown one is other, and its text is never kept`() {
        assertThat(TrafficSource.of("https://www.google.com/", "chatgpt.com", own)).isEqualTo(TrafficSource.CHATGPT)
        assertThat(TrafficSource.of(null, "Perplexity", own)).isEqualTo(TrafficSource.PERPLEXITY)
        // A campaign value can be anything, an email address included: it becomes a bucket, not data.
        assertThat(TrafficSource.of(null, "jane.doe@example.com", own)).isEqualTo(TrafficSource.OTHER)
        assertThat(TrafficSource.of("https://www.bing.com/", " ", own)).isEqualTo(TrafficSource.BING)
    }

    @Test
    fun `a utm_source is matched as a whole word or domain, never by a piece of it`() {
        assertThat(TrafficSource.of(null, "marketplace_newsletter", own)).isEqualTo(TrafficSource.OTHER)
        assertThat(TrafficSource.of(null, "search", own)).isEqualTo(TrafficSource.OTHER)
        assertThat(TrafficSource.of(null, "www.bing.com", own)).isEqualTo(TrafficSource.BING)
        assertThat(TrafficSource.of(null, "google", own)).isEqualTo(TrafficSource.GOOGLE)
    }
}
