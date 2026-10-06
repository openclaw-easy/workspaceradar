package com.licencereclaim.analytics

import java.net.URI

/**
 * Pure. Where a visitor came from, reduced to one of a fixed set of buckets. Only the bucket name
 * ever leaves the app: never the referrer URL, never a raw `utm_source` (a campaign link can carry
 * anything, an email address included), so nothing sent to Google Analytics can identify anyone.
 *
 * Matching is exact: a referrer host must be the named domain or a subdomain of it, and a
 * `utm_source` must be one of [UTM_NAMES] or such a domain. Anything else is [OTHER], never a
 * guess from a substring.
 */
enum class TrafficSource(val code: String) {
    GOOGLE("google"),
    BING("bing"),
    OTHER_SEARCH("other_search"),
    CHATGPT("chatgpt"),
    PERPLEXITY("perplexity"),
    CLAUDE("claude"),
    GEMINI("gemini"),
    COPILOT("copilot"),
    MARKETPLACE("marketplace"),
    DIRECT("direct"),
    OTHER("other"),
    ;

    companion object {
        /**
         * `utm_source` wins over the referrer when it is set (ChatGPT adds `utm_source=chatgpt.com`
         * to its links, and an AI app often sends no referrer at all). A referrer from [ownHost] is
         * the visitor moving around this site, not a source.
         */
        fun of(referer: String?, utmSource: String?, ownHost: String): TrafficSource {
            utmSource?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { utm ->
                return UTM_NAMES[utm] ?: fromHost(utm.removePrefix("www.")) ?: OTHER
            }
            val host = hostOf(referer) ?: return DIRECT
            val own = ownHost.lowercase().removePrefix("www.")
            if (isDomain(host, own)) return DIRECT
            return fromHost(host) ?: OTHER
        }

        private fun hostOf(referer: String?): String? =
            referer?.takeIf { it.isNotBlank() }
                ?.let { runCatching { URI(it.trim()).host }.getOrNull() }
                ?.lowercase()
                ?.removePrefix("www.")

        /** Order matters: Gemini and the Marketplace live on Google hosts. */
        private fun fromHost(host: String): TrafficSource? = when {
            isDomain(host, "gemini.google.com") || isDomain(host, "bard.google.com") -> GEMINI
            isDomain(host, "workspace.google.com") -> MARKETPLACE
            isDomain(host, "chatgpt.com") || isDomain(host, "openai.com") -> CHATGPT
            isDomain(host, "perplexity.ai") -> PERPLEXITY
            isDomain(host, "claude.ai") || isDomain(host, "anthropic.com") -> CLAUDE
            isDomain(host, "copilot.microsoft.com") -> COPILOT
            GOOGLE_HOST.matches(host) || host == GOOGLE_ANDROID_APP -> GOOGLE
            isDomain(host, "bing.com") -> BING
            SEARCH_ENGINES.any { isDomain(host, it) } -> OTHER_SEARCH
            else -> null
        }

        private fun isDomain(host: String, domain: String) = host == domain || host.endsWith(".$domain")

        /** google.com, google.de, google.co.uk, and their subdomains. */
        private val GOOGLE_HOST = Regex("""^([a-z0-9-]+\.)*google\.(com|[a-z]{2}|co\.[a-z]{2}|com\.[a-z]{2})$""")

        /** The Google app on Android sends `android-app://com.google.android.googlequicksearchbox/...`. */
        private const val GOOGLE_ANDROID_APP = "com.google.android.googlequicksearchbox"

        private val SEARCH_ENGINES = listOf("duckduckgo.com", "ecosia.org", "yahoo.com", "yandex.com", "yandex.ru", "search.brave.com", "startpage.com", "qwant.com")

        /** Plain-word `utm_source` values in common use; a domain value goes through [fromHost]. */
        private val UTM_NAMES = mapOf(
            "google" to GOOGLE,
            "bing" to BING,
            "chatgpt" to CHATGPT,
            "openai" to CHATGPT,
            "perplexity" to PERPLEXITY,
            "claude" to CLAUDE,
            "gemini" to GEMINI,
            "copilot" to COPILOT,
            "marketplace" to MARKETPLACE,
            "google_workspace_marketplace" to MARKETPLACE,
            "duckduckgo" to OTHER_SEARCH,
            "ecosia" to OTHER_SEARCH,
        )
    }
}
