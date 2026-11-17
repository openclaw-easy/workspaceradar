package com.licencereclaim.guides

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.api.ApiTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get

/** The guides as a crawler and a reader get them: real resources, real prices, real routes. */
class GuidesApiTest : ApiTestBase() {

    private val prices = GuidePrices.load()

    private fun page(path: String): String = mockMvc.get(path).andExpect {
        status { isOk() }
        content { contentTypeCompatibleWith(MediaType.TEXT_HTML) }
        header { exists("Content-Security-Policy") }
    }.andReturn().response.contentAsString

    @ParameterizedTest
    @CsvSource(
        "/google-workspace-pricing, en-GB",
        "/de/google-workspace-preise, de",
        "/unused-google-workspace-licenses, en-GB",
        "/google-workspace-license-management, en-GB",
        "/de/google-workspace-lizenzmanagement, de",
        "/de/ungenutzte-google-workspace-lizenzen, de",
        "/microsoft-365-license-optimization, en-GB",
        "/google-workspace-archived-user-license, en-GB",
        "/de/google-workspace-archivierte-nutzer-lizenz, de",
        "/gmail-for-business-pricing, en-GB",
        "/de/gmail-business-kosten, de",
        "/google-workspace-remove-license, en-GB",
        "/google-workspace-delete-user, en-GB",
        "/google-workspace-suspended-user, en-GB",
        "/google-workspace-security-checklist, en-GB",
        "/google-workspace-vs-gmail, en-GB",
        "/google-workspace-flexible-vs-annual-plan, en-GB",
        "/google-workspace-starter-vs-standard-vs-plus, en-GB",
    )
    fun `each guide is public HTML with its own canonical URL, language, description and Article data`(path: String, lang: String) {
        val html = page(path)
        val head = html.substringBefore("</head>")

        assertThat(html).startsWith("<!DOCTYPE html>").contains("<html lang=\"$lang\">")
        assertThat(head).contains("<link rel=\"canonical\" href=\"https://workspaceradar.com$path\"/>")
        assertThat(head).containsPattern("<meta name=\"description\" content=\"[^\"]{80,200}\"/>")
        // An unfilled placeholder in the content (the stylesheet's own "}}" is fine).
        assertThat(html.substringAfter("<main>")).contains("<h1>").doesNotContain("{{", "}}")

        val json = Regex("<script type=\"application/ld\\+json\">(.*?)</script>").find(head)!!.groupValues[1]
        val graph = ObjectMapper().readTree(json)["@graph"].toList()
        val article = graph.single { it["@type"].asText() in setOf("Article", "TechArticle") }
        assertThat(article["inLanguage"].asText()).isEqualTo(lang)
        // The first seven guides went live on 2026-10-13, the Archived User pair on 2026-11-03, the Gmail pair on 2026-11-10,
        // the four admin how-tos and the three comparisons (second batch) on 2026-11-16.
        val published = when {
            path in ADMIN_HOW_TOS || path in COMPARISONS -> "2026-11-16"
            path.contains("archiv") -> "2026-11-03"
            path.contains("gmail") -> "2026-11-10"
            else -> "2026-10-13"
        }
        assertThat(article["datePublished"].asText()).isEqualTo(published)
        assertThat(article["mainEntityOfPage"]["@id"].asText()).isEqualTo("https://workspaceradar.com$path")
        assertThat(article.has("offers") || article.has("aggregateRating")).isFalse()
        assertThat(graph.single { it["@type"].asText() == "Organization" }["@id"].asText()).endsWith("#organization")
        assertThat(graph.count { it["@type"].asText() == "BreadcrumbList" }).isEqualTo(1)
        // The how-to guides are TechArticles; the pricing guides (Workspace and Gmail) are plain Articles.
        val expectedType = if (path !in COMPARISONS && (path.endsWith("pricing") || path.endsWith("preise") || path.contains("gmail"))) "Article" else "TechArticle"
        assertThat(article["@type"].asText()).describedAs(path).isEqualTo(expectedType)

        val main = html.substringAfter("<main>")
        assertThat(main).contains("class=\"dates\"", if (lang == "de") "Veröffentlicht am" else "Published")
    }

    /**
     * 2026-11-16 (docs/SEO-RESEARCH-2026-11-16.md): Bing showed a dozen "remove license from user" queries at positions 3
     * to 9 on the license-management guide; Google Trends put "delete user" and "suspend user" above "archive user", and
     * "google workspace security" at about half of "pricing". Each guide answers its question in the first paragraph,
     * cites Google's Admin Help for it, takes every price from the table, and is reached from the guides that drew the queries.
     */
    @Test
    fun `the admin how-tos answer their question first, cite Google, price from the table, and are linked from the older guides`() {
        val remove = page("/google-workspace-remove-license")
        val delete = page("/google-workspace-delete-user")
        val suspended = page("/google-workspace-suspended-user")
        val security = page("/google-workspace-security-checklist")
        fun lead(html: String) = html.substringAfter("<main>").substringAfter("</h1>").substringAfter("<p>").substringBefore("</p>")
        val standard = prices.of(Edition.STANDARD)

        assertThat(lead(remove)).contains("Directory &gt; Users", "<strong>Licenses</strong>", "More &gt; Remove Licenses", "automatic licensing", "Billing &gt; License settings")
        assertThat(remove).contains("can't remove them", "up to 24 hours", "Cloud Identity", "assign-remove-and-reassign-licenses", "how-licensing-works-for-cloud-identity")
        assertThat(remove).contains(GuideLocale.EN.money(standard.flexibleMinor), GuideLocale.EN.money(standard.annualMinor * 12))
        assertThat(lead(delete)).contains("20 days", "transfer")
        assertThat(delete).contains("Delete user", "Data in other apps", "delete-or-remove-a-user-from-your-organization", "Litigation holds", "wipe")
        assertThat(lead(suspended)).contains("still billed", GuideLocale.EN.money(standard.annualMinor))
        prices.editions.forEach {
            assertThat(suspended).contains(GuideLocale.EN.money(it.annualMinor), GuideLocale.EN.money(it.flexibleMinor), GuideLocale.EN.money(it.annualMinor * 12))
        }
        assertThat(suspended).contains(GuideLocale.EN.money(standard.annualMinor * 12 * 5), "Reactivate", "suspend-a-user-temporarily", "restore-a-suspended-user")
        assertThat(lead(security)).contains("2-step verification", "more than one super admin", "automatic forwarding", "Accounts")
        assertThat(security).contains(
            "security-checklist-for-small-businesses-1-100-users", "security-best-practices-for-administrator-accounts",
            "End User Access", "Manage Third-Party App Access", "User log events", "Password strength",
        )

        listOf(remove, delete, suspended, security).forEach { html ->
            assertThat(html).contains("class=\"cta\"", "Sources: Google Workspace Admin Help").doesNotContain("{{", "no competitor", "hreflang")
        }
        // Each links the guides it hands the reader to, and the older guides send their readers here.
        assertThat(remove).contains("href=\"/google-workspace-delete-user\"", "href=\"/google-workspace-suspended-user\"", "href=\"/google-workspace-archived-user-license\"")
        assertThat(delete).contains("href=\"/google-workspace-suspended-user\"", "href=\"/google-workspace-remove-license\"", "href=\"/google-workspace-security-checklist\"")
        assertThat(suspended).contains("href=\"/google-workspace-delete-user\"", "href=\"/google-workspace-archived-user-license\"")
        assertThat(security).contains("href=\"/unused-google-workspace-licenses\"", "href=\"/google-workspace-delete-user\"")
        assertThat(page("/google-workspace-license-management"))
            .contains("href=\"/google-workspace-remove-license\"", "href=\"/google-workspace-delete-user\"", "href=\"/google-workspace-suspended-user\"")
        assertThat(page("/unused-google-workspace-licenses"))
            .contains("href=\"/google-workspace-remove-license\"", "href=\"/google-workspace-delete-user\"", "href=\"/google-workspace-suspended-user\"")
        assertThat(page("/google-workspace-pricing")).contains("href=\"/google-workspace-suspended-user\"")
        // Every public page's footer reaches them.
        assertThat(mockMvc.get("/privacy").andReturn().response.contentAsString).contains(*ADMIN_HOW_TOS.map { "href=\"$it\"" }.toTypedArray())
    }

    /**
     * The second batch of 2026-11-16 (docs/SEO-RESEARCH-2026-11-16.md §6): Google Trends put "google workspace vs gmail" at a
     * third of "pricing", and the edition and payment-plan comparisons at the level of "delete user". Each answers first,
     * cites Google, prices from the table, and is reached from the guides whose readers ask the question.
     */
    @Test
    fun `the comparisons answer first, cite Google, price from the table, and are linked from the older guides`() {
        val vsGmail = page(GuideController.VS_GMAIL)
        val plans = page(GuideController.PAYMENT_PLANS)
        val editions = page(GuideController.EDITIONS)
        fun lead(html: String) = html.substringAfter("<main>").substringAfter("</h1>").substringAfter("<p>").substringBefore("</p>")
        val starter = prices.of(Edition.STARTER)
        val standard = prices.of(Edition.STANDARD)
        val plus = prices.of(Edition.PLUS)
        val saving = prices.annualSavingPercent(Edition.STANDARD)
        fun eur(minor: Long) = GuideLocale.EN.money(minor)

        assertThat(lead(vsGmail)).contains("15 GB", "own domain", "Admin console", eur(starter.annualMinor))
        assertThat(vsGmail).contains("answer/181692", "answer/9312312", "choose-your-google-workspace-edition", "Data import", "January 2027")
        assertThat(lead(plans)).contains("$saving%", eur(standard.annualMinor), eur(standard.flexibleMinor), "renewal")
        assertThat(plans).contains(
            "compare-flexible-and-annual-fixed-term-payment-plans", "renew-your-annual-fixed-term-plan-contract",
            "Auto-renew my contract with fewer licenses", "Switch to the flexible payment plan", "30 days and 3 days",
        )
        assertThat(lead(editions)).contains(eur(starter.annualMinor), eur(standard.annualMinor), eur(plus.annualMinor), "Vault", "same edition")
        assertThat(editions).contains("compare-business-editions", "switch-to-business-starter-edition", "More &gt; Downgrade", "51 days")
        listOf(plans, editions).forEach { html -> prices.editions.forEach { assertThat(html).contains(eur(it.annualMinor), eur(it.flexibleMinor)) } }

        // The break-even table says ten committed annual licenses cost less than ten or nine Flexible users all year, and more
        // than eight. A repricing that breaks that order has to rewrite the paragraph under the table, not leave it wrong.
        val annualTen = standard.annualMinor * 10 * 12
        assertThat(annualTen).isLessThan(standard.flexibleMinor * 9 * 12).isGreaterThan(standard.flexibleMinor * 8 * 12)
        assertThat(plans).contains(eur(annualTen), eur(standard.flexibleMinor * 9 * 12), eur(standard.flexibleMinor * 8 * 12))

        listOf(vsGmail, plans, editions).forEach { html ->
            assertThat(html).contains("class=\"cta\"", "Sources:").doesNotContain("{{", "no competitor", "hreflang")
        }
        // The comparisons link each other where a reader moves on, and the older guides send their readers here.
        assertThat(vsGmail).contains("href=\"/gmail-for-business-pricing\"", "href=\"/google-workspace-starter-vs-standard-vs-plus\"", "href=\"/google-workspace-delete-user\"")
        assertThat(plans).contains("href=\"/google-workspace-starter-vs-standard-vs-plus\"", "href=\"/google-workspace-license-management\"", "href=\"/unused-google-workspace-licenses\"")
        assertThat(editions).contains("href=\"/google-workspace-flexible-vs-annual-plan\"", "href=\"/google-workspace-pricing\"")
        assertThat(page(GuideController.GMAIL)).contains("href=\"/google-workspace-vs-gmail\"")
        assertThat(page(GuideController.PRICING)).contains(*COMPARISONS.map { "href=\"$it\"" }.toTypedArray())
        assertThat(page(GuideController.LICENSE_MANAGEMENT)).contains("href=\"/google-workspace-flexible-vs-annual-plan\"", "href=\"/google-workspace-starter-vs-standard-vs-plus\"")
        assertThat(page(GuideController.REMOVE_LICENSE)).contains("href=\"/google-workspace-flexible-vs-annual-plan\"")
        assertThat(mockMvc.get("/privacy").andReturn().response.contentAsString).contains(*COMPARISONS.map { "href=\"$it\"" }.toTypedArray())
    }

    /** A guide is an article to a social card, with the dates its structured data states. */
    @Test
    fun `a guide's share card says article, with its published and modified dates`() {
        val head = page("/google-workspace-pricing").substringBefore("</head>")

        assertThat(head).contains("<meta property=\"og:type\" content=\"article\"/>")
        assertThat(head).containsPattern("<meta property=\"article:published_time\" content=\"\\d{4}-\\d{2}-\\d{2}\"/>")
        assertThat(head).containsPattern("<meta property=\"article:modified_time\" content=\"\\d{4}-\\d{2}-\\d{2}\"/>")
        assertThat(head).doesNotContain("og:type\" content=\"website")
    }

    @Test
    fun `the English and German guides name each other as language versions`() {
        listOf("/google-workspace-pricing", "/de/google-workspace-preise").forEach { path ->
            assertThat(page(path)).contains(
                "<link rel=\"alternate\" hreflang=\"en\" href=\"https://workspaceradar.com/google-workspace-pricing\"/>",
                "<link rel=\"alternate\" hreflang=\"de\" href=\"https://workspaceradar.com/de/google-workspace-preise\"/>",
                "<link rel=\"alternate\" hreflang=\"x-default\" href=\"https://workspaceradar.com/google-workspace-pricing\"/>",
            )
        }
        listOf("/google-workspace-license-management", "/de/google-workspace-lizenzmanagement").forEach { path ->
            assertThat(page(path)).contains(
                "<link rel=\"alternate\" hreflang=\"en\" href=\"https://workspaceradar.com/google-workspace-license-management\"/>",
                "<link rel=\"alternate\" hreflang=\"de\" href=\"https://workspaceradar.com/de/google-workspace-lizenzmanagement\"/>",
                "<link rel=\"alternate\" hreflang=\"x-default\" href=\"https://workspaceradar.com/google-workspace-license-management\"/>",
            )
        }
        listOf("/unused-google-workspace-licenses", "/de/ungenutzte-google-workspace-lizenzen").forEach { path ->
            assertThat(page(path)).contains(
                "<link rel=\"alternate\" hreflang=\"en\" href=\"https://workspaceradar.com/unused-google-workspace-licenses\"/>",
                "<link rel=\"alternate\" hreflang=\"de\" href=\"https://workspaceradar.com/de/ungenutzte-google-workspace-lizenzen\"/>",
                "<link rel=\"alternate\" hreflang=\"x-default\" href=\"https://workspaceradar.com/unused-google-workspace-licenses\"/>",
            )
        }
        listOf("/google-workspace-archived-user-license", "/de/google-workspace-archivierte-nutzer-lizenz").forEach { path ->
            assertThat(page(path)).contains(
                "<link rel=\"alternate\" hreflang=\"en\" href=\"https://workspaceradar.com/google-workspace-archived-user-license\"/>",
                "<link rel=\"alternate\" hreflang=\"de\" href=\"https://workspaceradar.com/de/google-workspace-archivierte-nutzer-lizenz\"/>",
                "<link rel=\"alternate\" hreflang=\"x-default\" href=\"https://workspaceradar.com/google-workspace-archived-user-license\"/>",
            )
        }
        listOf("/gmail-for-business-pricing", "/de/gmail-business-kosten").forEach { path ->
            assertThat(page(path)).contains(
                "<link rel=\"alternate\" hreflang=\"en\" href=\"https://workspaceradar.com/gmail-for-business-pricing\"/>",
                "<link rel=\"alternate\" hreflang=\"de\" href=\"https://workspaceradar.com/de/gmail-business-kosten\"/>",
                "<link rel=\"alternate\" hreflang=\"x-default\" href=\"https://workspaceradar.com/gmail-for-business-pricing\"/>",
            )
        }
    }

    /**
     * Search Console, 60 days to 2026-11-10: 16 Gmail-for-business queries, 107 impressions, no click, all on
     * the pricing guide at positions 70 to 92. The Gmail pair answers them with the table's own prices,
     * cites Google for every feature it names, and the pricing guides' Gmail sections send readers to it.
     */
    @Test
    fun `the Gmail guides price a mailbox from the table, cite Google, and are linked from the pricing guides`() {
        val en = page("/gmail-for-business-pricing")
        val de = page("/de/gmail-business-kosten")
        val year = prices.asOf.year.toString()
        val starter = prices.of(Edition.STARTER)
        val standard = prices.of(Edition.STANDARD)

        assertThat(en.substringBefore("</head>")).contains("<title>Gmail for business pricing $year: cost per user — WorkspaceRadar</title>")
        assertThat(de.substringBefore("</head>")).contains("<title>Gmail Business Kosten $year: Geschäftskonto pro Nutzer — WorkspaceRadar</title>")
        assertThat(en).contains(
            GuideLocale.EN.money(starter.annualMinor), GuideLocale.EN.money(starter.flexibleMinor),
            GuideLocale.EN.money(standard.annualMinor * 12), GuideLocale.EN.money(standard.annualMinor * 10),
            "included at no cost", "up to 30 email aliases", "Collaborative Inbox",
        )
        assertThat(de).contains(
            GuideLocale.DE.money(starter.annualMinor), GuideLocale.DE.money(starter.flexibleMinor),
            GuideLocale.DE.money(standard.annualMinor * 12), GuideLocale.DE.money(standard.annualMinor * 10),
            "zählen nicht als Nutzer", "bis zu 30 E-Mail-Aliasse", "gemeinsamer Posteingang",
        )
        assertThat(en.substringBefore("</head>")).contains(
            "\"citation\":[\"https://workspace.google.com/intl/en_ie/pricing.html\"",
            "https://workspace.google.com/intl/en_ie/faq/", "add-or-delete-an-alternate-email-address-email-alias",
        )
        assertThat(de.substringBefore("</head>")).contains("https://workspace.google.com/intl/de/faq/", "how-licensing-works?hl=de")
        assertThat(page("/google-workspace-pricing")).contains("href=\"/gmail-for-business-pricing\"")
        assertThat(page("/de/google-workspace-preise")).contains("href=\"/de/gmail-business-kosten\"")
        assertThat(en).contains("href=\"/google-workspace-pricing\"", "href=\"/unused-google-workspace-licenses\"", "href=\"/google-workspace-archived-user-license\"", "class=\"cta\"")
        assertThat(de).contains("href=\"/de/google-workspace-preise\"", "href=\"/de/ungenutzte-google-workspace-lizenzen\"", "href=\"/de/google-workspace-archivierte-nutzer-lizenz\"", "class=\"cta\"")
        assertThat(en + de).doesNotContain("{{", "no competitor", "kein Wettbewerber")
    }

    /**
     * Search Console, 2026-11-03: "google workspace archive user license cost" reached three pages that
     * only mention the license, none ranking. The Archived User guide is that page, states no price
     * (Google publishes none; Rule 9), and the three pages now send that query to it.
     */
    @Test
    fun `the Archived User guide states no price, says so, and is linked from the pages that drew its queries`() {
        val en = page("/google-workspace-archived-user-license")
        val de = page("/de/google-workspace-archivierte-nutzer-lizenz")

        assertThat(en).contains("Google publishes no price", "Billing &gt; Subscriptions", "within 24 hours", "archive-former-employee-accounts", "add-archived-user-licenses")
        assertThat(de).contains("Google nennt dafür keinen Preis", "Abrechnung &gt; Abos", "archive-former-employee-accounts?hl=de")
        listOf("/google-workspace-pricing", "/unused-google-workspace-licenses", "/google-workspace-license-management").forEach {
            assertThat(page(it)).describedAs(it).contains("href=\"/google-workspace-archived-user-license\"")
        }
        listOf("/de/google-workspace-preise", "/de/ungenutzte-google-workspace-lizenzen", "/de/google-workspace-lizenzmanagement").forEach {
            assertThat(page(it)).describedAs(it).contains("href=\"/de/google-workspace-archivierte-nutzer-lizenz\"")
        }
        assertThat(en).contains("href=\"/unused-google-workspace-licenses\"", "href=\"/google-workspace-license-management\"")
        assertThat(de).contains("href=\"/de/ungenutzte-google-workspace-lizenzen\"", "href=\"/de/google-workspace-lizenzmanagement\"")
    }

    /**
     * Search Console, 4–16 Nov 2026: the Archived User guide sat at position 7 with ~1,000 impressions and a 0.4%
     * click rate; its top queries ask whether archived users cost money. The title carries the year, the first
     * sentence answers the question, and the page offers the scan twice, named for the suspended-user case the
     * scan really prices (DormancyEngine: a suspended seat is dormant, high confidence).
     */
    @Test
    fun `the Archived User guide answers whether archived users cost money and offers the scan for suspended users`() {
        val en = page("/google-workspace-archived-user-license")

        assertThat(en).contains("<title>Google Workspace Archived User license cost (20", "Yes, an archived user still costs money:")
        assertThat(en.split(">Find suspended users still billed in full, free</a>")).hasSize(3)
    }

    /** The German twin ranks for the same question (position 5, 2026-11-17) and gets the same fix. */
    @Test
    fun `the German Archived User guide answers the cost question first and offers the scan for suspended users`() {
        val de = page("/de/google-workspace-archivierte-nutzer-lizenz")

        assertThat(de).contains(
            "<title>Archivierte Nutzer in Google Workspace: Lizenzkosten (20",
            "Ja, ein archivierter Nutzer kostet weiter Geld:",
        )
        assertThat(de.split(">Gesperrte Nutzer mit voller Lizenz kostenlos finden</a>")).hasSize(3)
    }

    /** The suspended-user and security guides offer the scan for what their reader came for, both free (the security view has no plan gate). */
    @Test
    fun `the suspended-user and security guides name what the scan finds on their button`() {
        assertThat(page("/google-workspace-suspended-user")).contains(">Find suspended users still billed in full, free</a>")
        assertThat(page("/google-workspace-security-checklist")).contains(">Check your domain for these security gaps, free</a>")
    }

    /**
     * Search Console, 2026-11-03: the pricing pages drew "cost for a team of 10" and "gmail for business
     * pricing" queries they didn't answer. The worked examples are computed from the price table (never
     * typed), and the year in the title is the year the prices were confirmed.
     */
    @Test
    fun `the pricing guides work the prices out for a team, answer the Gmail question, and carry the prices' year`() {
        val en = page("/google-workspace-pricing")
        val de = page("/de/google-workspace-preise")
        val year = prices.asOf.year.toString()
        val tenStandardAnnual = prices.of(Edition.STANDARD).annualMinor * 10

        assertThat(en.substringBefore("</head>")).contains("<title>Google Workspace pricing $year: cost per user in euros — WorkspaceRadar</title>")
        assertThat(de.substringBefore("</head>")).contains("<title>Google Workspace Preise $year: Kosten pro Nutzer und Team — WorkspaceRadar</title>")
        assertThat(en).contains("for 1, 5, 10 or 25 users", GuideLocale.EN.money(tenStandardAnnual), GuideLocale.EN.money(tenStandardAnnual * 12), "Gmail for business")
        assertThat(de).contains("für 1, 5, 10 oder 25 Nutzer", GuideLocale.DE.money(tenStandardAnnual), GuideLocale.DE.money(tenStandardAnnual * 12), "Gmail für Unternehmen")
        assertThat(en + de).doesNotContain("{{AS_OF_YEAR}}", "{{COST")
    }

    @Test
    fun `every price on the pricing guides is the product's own list price`() {
        val en = page("/google-workspace-pricing")
        val de = page("/de/google-workspace-preise")

        prices.editions.forEach {
            assertThat(en).contains(GuideLocale.EN.money(it.annualMinor), GuideLocale.EN.money(it.flexibleMinor))
            assertThat(de).contains(GuideLocale.DE.money(it.annualMinor), GuideLocale.DE.money(it.flexibleMinor))
        }
        assertThat(en).contains(GuideLocale.EN.date(prices.asOf))
        assertThat(de).contains(GuideLocale.DE.date(prices.asOf))
    }

    @Test
    fun `the calculator answers on the guide's own URL, and its canonical stays the bare one`() {
        val html = mockMvc.get("/google-workspace-pricing?users=25&edition=standard&plan=annual&idle=3")
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        val standard = prices.of(Edition.STANDARD).annualMinor

        assertThat(html).contains("class=\"result\"", GuideLocale.EN.money(25 * standard), GuideLocale.EN.money(3 * standard * 12))
        assertThat(html).contains("<link rel=\"canonical\" href=\"https://workspaceradar.com/google-workspace-pricing\"/>")
    }

    @Test
    fun `a nonsense question gets the form back with the reason, not an error page`() {
        val html = mockMvc.get("/de/google-workspace-preise?users=5000&edition=standard&plan=annual")
            .andExpect { status { isOk() } }.andReturn().response.contentAsString

        assertThat(html).contains("role=\"alert\"", "1 bis 300").doesNotContain("class=\"result\"")
    }

    @Test
    fun `the guides link to each other and to the home page, and every page's nav reaches them`() {
        assertThat(page("/google-workspace-pricing"))
            .contains("href=\"/unused-google-workspace-licenses\"", "href=\"/google-workspace-license-management\"", "href=\"/\"")
        assertThat(page("/unused-google-workspace-licenses")).contains("href=\"/google-workspace-pricing\"", "href=\"/google-workspace-license-management\"")
        assertThat(page("/de/google-workspace-preise")).contains("href=\"/de/google-workspace-lizenzmanagement\"")
        assertThat(page("/de/google-workspace-lizenzmanagement"))
            .contains("href=\"/de/google-workspace-preise\"", "href=\"/de/ungenutzte-google-workspace-lizenzen\"")
        assertThat(page("/de/google-workspace-preise")).contains("href=\"/de/ungenutzte-google-workspace-lizenzen\"")
        assertThat(page("/de/ungenutzte-google-workspace-lizenzen"))
            .contains("href=\"/de/google-workspace-preise\"", "href=\"/de/google-workspace-lizenzmanagement\"")
        assertThat(page("/microsoft-365-license-optimization"))
            .contains("href=\"/unused-google-workspace-licenses\"", "WorkspaceRadar scans Google Workspace, not Microsoft 365")
            .doesNotContain("class=\"cta\"", "hreflang")
        assertThat(page("/google-workspace-license-management"))
            .contains("href=\"/unused-google-workspace-licenses\"", "href=\"/google-workspace-pricing\"")
        assertThat(mockMvc.get("/privacy").andReturn().response.contentAsString)
            .contains(
                "href=\"/google-workspace-pricing\"",
                "href=\"/unused-google-workspace-licenses\"",
                "href=\"/google-workspace-license-management\"",
                "href=\"/microsoft-365-license-optimization\"",
            )
    }

    /** `/de` and `/de/` were 404s (audit 2026-10-16): a German URL trimmed to its prefix lands on the German pricing guide. */
    @Test
    fun `the bare German prefix redirects to the German pricing guide`() {
        for (path in listOf("/de", "/de/")) {
            mockMvc.get(path).andExpect {
                status { isEqualTo(301) }
                header { string("Location", "/de/google-workspace-preise") }
            }
        }
    }

    /**
     * Audit 2026-10-16 (§2): the most-cited claims link their source, the old product name is named
     * once, the German pricing page says what it is not (it drew "Google Business Profile" queries),
     * and no guide speaks of what a person did or of their manager (the copy is about accounts).
     */
    @Test
    fun `the pricing guides link Google's price page, name G Suite once, and cite the annual-plan rule`() {
        val en = page("/google-workspace-pricing")
        val de = page("/de/google-workspace-preise")

        assertThat(en).contains("https://workspace.google.com/intl/en_ie/pricing.html", "formerly G Suite", "reduce-user-licenses", "Annual/Fixed-Term Plan")
        assertThat(de).contains("https://workspace.google.com/intl/de/pricing.html", "früher G Suite", "reduce-user-licenses", "Unternehmensprofil")
        val unused = page("/unused-google-workspace-licenses")
        assertThat(unused).contains("Sources:", "knowledge.workspace.google.com", "Last sign-in or activity")
        // The linked sources are the article's citations in its structured data, on the real page too.
        assertThat(unused.substringBefore("</head>")).contains("\"citation\":[\"https://knowledge.workspace.google.com/admin/reports/user-reports-apps-usage\"")
    }

    @Test
    fun `no guide speaks of what a person did, or of their manager`() {
        GuideController.PATHS.forEach { path ->
            assertThat(page(path)).describedAs(path).doesNotContain("person's manager", "Führungskraft", "each person has actually", "jede Person in den letzten")
        }
    }

    /** Google shows about 60 characters of a title and 160 of a description; longer ones are cut mid-word. */
    @Test
    fun `every guide's title and description fit a search result`() {
        GuideController.PATHS.forEach { path ->
            val head = page(path).substringBefore("</head>")
            val title = Regex("<title>(.*?) — WorkspaceRadar</title>").find(head)!!.groupValues[1]
            val description = Regex("<meta name=\"description\" content=\"([^\"]+)\"/>").find(head)!!.groupValues[1]
            assertThat(title.length).describedAs("$path title: $title").isLessThanOrEqualTo(60)
            assertThat(description.length).describedAs("$path description").isLessThanOrEqualTo(160)
        }
    }

    @Test
    fun `every guide is in the sitemap and in llms txt`() {
        val sitemap = mockMvc.get("/sitemap.xml").andExpect { status { isOk() } }.andReturn().response.contentAsString
        val llms = mockMvc.get("/llms.txt").andExpect { status { isOk() } }.andReturn().response.contentAsString

        GuideController.PATHS.forEach { path ->
            assertThat(sitemap).contains("<loc>https://workspaceradar.com$path</loc>")
            assertThat(llms).contains("(https://workspaceradar.com$path)")
        }
    }

    private companion object {
        /** The English-only admin how-tos added on 2026-11-16. */
        val ADMIN_HOW_TOS = setOf(
            GuideController.REMOVE_LICENSE, GuideController.DELETE_USER, GuideController.SUSPENDED_USER, GuideController.SECURITY_CHECKLIST,
        )

        /** The second batch of 2026-11-16, English only: the comparisons a buyer or an admin makes before paying. */
        val COMPARISONS = setOf(GuideController.VS_GMAIL, GuideController.PAYMENT_PLANS, GuideController.EDITIONS)
    }
}
