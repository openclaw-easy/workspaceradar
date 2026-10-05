package com.licencereclaim.analytics

import java.net.URI

/**
 * Pure. Where a visitor came from, reduced to one of a fixed set of buckets. Only the bucket name
 * ever leaves the app: never the referrer URL, never a raw `utm_source` (a campaign link can carry
 * anything, an email address included), so nothing sent to Google Analytics can identify anyone.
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
         * `utm_source` wins over the referrer when it names a known source (ChatGPT adds
         * `utm_source=chatgpt.com` to its links, and an AI app often sends no referrer at all).
         * A referrer from [ownHost] is the visitor moving around this site, not a source.
         */
        fun of(referer: String?, utmSource: String?, ownHost: String): TrafficSource {
            utmSource?.takeIf { it.isNotBlank() }?.let { utm ->
                return fromName(utm.trim().lowercase()) ?: OTHER
            }
            val host = hostOf(referer) ?: return DIRECT
            if (host == ownHost.lowercase() || host.endsWith(".${ownHost.lowercase()}")) return DIRECT
            return fromName(host) ?: OTHER
        }

        private fun hostOf(referer: String?): String? =
            referer?.takeIf { it.isNotBlank() }
                ?.let { runCatching { URI(it.trim()).host }.getOrNull() }
                ?.lowercase()
                ?.removePrefix("www.")

        /** A host or a utm value. Order matters: gemini.google.com and the Marketplace are on Google hosts. */
        private fun fromName(name: String): TrafficSource? = when {
            name.contains("gemini") || name == "bard.google.com" -> GEMINI
            name == "workspace.google.com" || name.contains("marketplace") -> MARKETPLACE
            name.contains("chatgpt") || name.contains("openai") -> CHATGPT
            name.contains("perplexity") -> PERPLEXITY
            name.contains("claude") || name.contains("anthropic") -> CLAUDE
            name.contains("copilot") -> COPILOT
            name == "google" || GOOGLE_HOST.matches(name) -> GOOGLE
            name == "bing" || name.endsWith("bing.com") -> BING
            SEARCH_ENGINES.any { name == it || name.endsWith(".$it") || name == it.substringBefore('.') } -> OTHER_SEARCH
            else -> null
        }

        private val GOOGLE_HOST = Regex("""^([a-z0-9-]+\.)*google\.[a-z.]{2,6}$""")
        private val SEARCH_ENGINES = listOf("duckduckgo.com", "ecosia.org", "yahoo.com", "yandex.com", "yandex.ru", "search.brave.com", "startpage.com", "qwant.com")
    }
}
