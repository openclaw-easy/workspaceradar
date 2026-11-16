package com.licencereclaim.guides

import com.licencereclaim.legal.PublicPage
import org.springframework.core.io.ClassPathResource
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.time.Duration

/**
 * The guides: public, server-rendered pages written for search (docs/SEO-KEYWORDS.md §5,
 * docs/superpowers/specs/2026-10-13-seo-guides-design.md). No session, no JavaScript. All are
 * rendered at startup, so a broken guide stops the app rather than serving a 500 later.
 *
 * A calculator answer lives on the guide's own URL with query parameters; the canonical link
 * stays the bare URL, so those variants never compete with the guide in search.
 */
@RestController
class GuideController {

    private val prices = GuidePrices.load()

    private val guides: Map<String, Guide> = FILES.associate { file ->
        val guide = Guide.render(file, ClassPathResource("guides/$file").getContentAsString(Charsets.UTF_8), prices)
        guide.path to guide
    }

    /** Every guide, for the pages that list them (the sitemap, llms-full.txt). */
    val all: Collection<Guide> get() = guides.values

    init {
        require(guides.keys == PATHS) { "the guides' paths ${guides.keys} must be exactly the mapped routes $PATHS" }
        guides.values.forEach { guide ->
            guide.alternates.values.forEach { require(it in guides) { "${guide.path} names an alternate $it that is not a guide" } }
        }
    }

    @GetMapping(PRICING, produces = [MediaType.TEXT_HTML_VALUE])
    fun pricing(@RequestParam params: Map<String, String>) = serve(PRICING, params)

    @GetMapping(PRICING_DE, produces = [MediaType.TEXT_HTML_VALUE])
    fun pricingDe(@RequestParam params: Map<String, String>) = serve(PRICING_DE, params)

    @GetMapping(UNUSED, produces = [MediaType.TEXT_HTML_VALUE])
    fun unused() = serve(UNUSED, emptyMap())

    @GetMapping(LICENSE_MANAGEMENT, produces = [MediaType.TEXT_HTML_VALUE])
    fun licenseManagement() = serve(LICENSE_MANAGEMENT, emptyMap())

    @GetMapping(LICENSE_MANAGEMENT_DE, produces = [MediaType.TEXT_HTML_VALUE])
    fun licenseManagementDe() = serve(LICENSE_MANAGEMENT_DE, emptyMap())

    @GetMapping(UNUSED_DE, produces = [MediaType.TEXT_HTML_VALUE])
    fun unusedDe() = serve(UNUSED_DE, emptyMap())

    @GetMapping(MICROSOFT_365, produces = [MediaType.TEXT_HTML_VALUE])
    fun microsoft365() = serve(MICROSOFT_365, emptyMap())

    @GetMapping(ARCHIVED_USER, produces = [MediaType.TEXT_HTML_VALUE])
    fun archivedUser() = serve(ARCHIVED_USER, emptyMap())

    @GetMapping(ARCHIVED_USER_DE, produces = [MediaType.TEXT_HTML_VALUE])
    fun archivedUserDe() = serve(ARCHIVED_USER_DE, emptyMap())

    @GetMapping(GMAIL, produces = [MediaType.TEXT_HTML_VALUE])
    fun gmail() = serve(GMAIL, emptyMap())

    @GetMapping(GMAIL_DE, produces = [MediaType.TEXT_HTML_VALUE])
    fun gmailDe() = serve(GMAIL_DE, emptyMap())

    @GetMapping(REMOVE_LICENSE, produces = [MediaType.TEXT_HTML_VALUE])
    fun removeLicense() = serve(REMOVE_LICENSE, emptyMap())

    @GetMapping(DELETE_USER, produces = [MediaType.TEXT_HTML_VALUE])
    fun deleteUser() = serve(DELETE_USER, emptyMap())

    @GetMapping(SUSPENDED_USER, produces = [MediaType.TEXT_HTML_VALUE])
    fun suspendedUser() = serve(SUSPENDED_USER, emptyMap())

    @GetMapping(SECURITY_CHECKLIST, produces = [MediaType.TEXT_HTML_VALUE])
    fun securityChecklist() = serve(SECURITY_CHECKLIST, emptyMap())

    @GetMapping(VS_GMAIL, produces = [MediaType.TEXT_HTML_VALUE])
    fun vsGmail() = serve(VS_GMAIL, emptyMap())

    @GetMapping(PAYMENT_PLANS, produces = [MediaType.TEXT_HTML_VALUE])
    fun paymentPlans() = serve(PAYMENT_PLANS, emptyMap())

    @GetMapping(EDITIONS, produces = [MediaType.TEXT_HTML_VALUE])
    fun editions() = serve(EDITIONS, emptyMap())

    /** `/de` has no page of its own; a visitor who trims a German URL to its prefix lands on the German pricing guide. */
    @GetMapping("/de", "/de/")
    fun germanIndex(): ResponseEntity<Void> =
        ResponseEntity.status(HttpStatus.MOVED_PERMANENTLY).location(URI.create(PRICING_DE)).build()

    private fun serve(path: String, params: Map<String, String>): ResponseEntity<String> {
        val guide = guides.getValue(path)
        val body = guide.body { guide.locale.calculator(path, Calculator.parse(params), prices) }
        val html = PublicPage.html(
            title = guide.title,
            body = body,
            path = path,
            description = guide.description,
            lang = guide.locale.lang,
            alternates = guide.alternates,
            head = guide.jsonLd(),
            published = guide.published,
            updated = guide.updated,
        )
        return ResponseEntity.ok()
            .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
            .body(html)
    }

    companion object {
        const val PRICING = "/google-workspace-pricing"
        const val PRICING_DE = "/de/google-workspace-preise"
        const val UNUSED = "/unused-google-workspace-licenses"
        const val LICENSE_MANAGEMENT = "/google-workspace-license-management"
        const val LICENSE_MANAGEMENT_DE = "/de/google-workspace-lizenzmanagement"
        const val UNUSED_DE = "/de/ungenutzte-google-workspace-lizenzen"
        const val MICROSOFT_365 = "/microsoft-365-license-optimization"

        /** Added 2026-11-03: Search Console showed "archive user license cost" queries landing on three pages that only mention it (docs/SEO-REVIEW-2026-11-03.md). */
        const val ARCHIVED_USER = "/google-workspace-archived-user-license"
        const val ARCHIVED_USER_DE = "/de/google-workspace-archivierte-nutzer-lizenz"

        /**
         * Added 2026-11-10: Search Console showed 16 Gmail-for-business queries ("gmail for business pricing",
         * "google email cost per user", "gmail business kosten") with 107 impressions and no click, all on the
         * pricing guide at positions 70 to 92. This pair answers that one question.
         */
        const val GMAIL = "/gmail-for-business-pricing"
        const val GMAIL_DE = "/de/gmail-business-kosten"

        /**
         * Added 2026-11-16 (docs/SEO-RESEARCH-2026-11-16.md), English only: German Trends showed no demand for them.
         * Bing: a dozen "remove license from user" queries at positions 3 to 9 on the license-management guide, which
         * only touches them. Google Trends, past year: "google workspace delete user" about 7 times "archive user", and
         * "suspend user" about twice; "google workspace security" about half of "google workspace pricing".
         */
        const val REMOVE_LICENSE = "/google-workspace-remove-license"
        const val DELETE_USER = "/google-workspace-delete-user"
        const val SUSPENDED_USER = "/google-workspace-suspended-user"
        const val SECURITY_CHECKLIST = "/google-workspace-security-checklist"

        /**
         * The second batch, 2026-11-16 (docs/SEO-RESEARCH-2026-11-16.md §6), English only. Google Trends, past year:
         * "google workspace vs gmail" at a third of "google workspace pricing" and above "google workspace plans";
         * "business standard vs business plus" and "business starter vs business standard" at or above "delete user";
         * "annual plan" and "flexible plan" at the level of "delete user", with Search Console's "annual payment plan"
         * and Bing's "reduce contract" queries on the license-management guide.
         */
        const val VS_GMAIL = "/google-workspace-vs-gmail"
        const val PAYMENT_PLANS = "/google-workspace-flexible-vs-annual-plan"
        const val EDITIONS = "/google-workspace-starter-vs-standard-vs-plus"
        val PATHS = setOf(
            PRICING, PRICING_DE, UNUSED, LICENSE_MANAGEMENT, LICENSE_MANAGEMENT_DE, UNUSED_DE, MICROSOFT_365, ARCHIVED_USER, ARCHIVED_USER_DE,
            GMAIL, GMAIL_DE, REMOVE_LICENSE, DELETE_USER, SUSPENDED_USER, SECURITY_CHECKLIST, VS_GMAIL, PAYMENT_PLANS, EDITIONS,
        )
        val FILES = listOf(
            "google-workspace-pricing.md",
            "google-workspace-preise.md",
            "unused-google-workspace-licenses.md",
            "google-workspace-license-management.md",
            "google-workspace-lizenzmanagement.md",
            "ungenutzte-google-workspace-lizenzen.md",
            "microsoft-365-license-optimization.md",
            "google-workspace-archived-user-license.md",
            "google-workspace-archivierte-nutzer-lizenz.md",
            "gmail-for-business-pricing.md",
            "gmail-business-kosten.md",
            "google-workspace-remove-license.md",
            "google-workspace-delete-user.md",
            "google-workspace-suspended-user.md",
            "google-workspace-security-checklist.md",
            "google-workspace-vs-gmail.md",
            "google-workspace-flexible-vs-annual-plan.md",
            "google-workspace-starter-vs-standard-vs-plus.md",
        )
    }
}
