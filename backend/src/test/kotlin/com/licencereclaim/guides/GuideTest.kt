package com.licencereclaim.guides

import com.licencereclaim.pricing.ListPricePlan
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class GuideTest {

    private val prices = GuidePrices.load()

    private fun source(body: String, lang: String = "en-GB") = """
        |---
        |path: /a-guide
        |lang: $lang
        |title: A guide
        |description: What it says.
        |updated: 2026-10-15
        |published: 2026-10-13
        |---
        |
        |# The headline
        |
        |$body
    """.trimMargin()

    @Test
    fun `fills prices from the table, in the guide's language`() {
        val en = Guide.render("en", source("Starter costs {{PRICE:starter:annual}}, or {{PRICE:starter:flexible}}; save {{SAVING:plus}}%."), prices)
        val de = Guide.render("de", source("Starter kostet {{PRICE:starter:annual}}.", lang = "de"), prices)
        val starter = prices.of(Edition.STARTER)

        assertThat(en.body { "" }).contains(
            "Starter costs ${GuideLocale.EN.money(starter.annualMinor)}, or ${GuideLocale.EN.money(starter.flexibleMinor)}; save 16%.",
        )
        assertThat(de.body { "" }).contains("Starter kostet ${GuideLocale.DE.money(starter.annualMinor)}.")
        assertThat(en.headline).isEqualTo("The headline")
    }

    /** The worked examples on the pricing pages multiply the table's own price; a wrong count or period stops the app. */
    @Test
    fun `COST multiplies a list price by users and months, and AS_OF_YEAR is the prices' year`() {
        val guide = Guide.render("g", source("Ten: {{COST:standard:annual:10:month}}; a year: {{COST:standard:flexible:10:year}}; in {{AS_OF_YEAR}}."), prices)
        val standard = prices.of(Edition.STANDARD)

        assertThat(guide.body { "" }).contains(
            "Ten: ${GuideLocale.EN.money(standard.annualMinor * 10)}; a year: ${GuideLocale.EN.money(standard.flexibleMinor * 10 * 12)}; in ${prices.asOf.year}.",
        )
        assertThatThrownBy { Guide.render("g", source("{{COST:standard:annual:0:month}}"), prices) }.hasMessageContaining("1 to 300")
        assertThatThrownBy { Guide.render("g", source("{{COST:standard:annual:10:week}}"), prices) }.hasMessageContaining(":month or :year")
        assertThatThrownBy { Guide.render("g", source("{{COST:standard:yearly:10:month}}"), prices) }.hasMessageContaining(":annual or :flexible")
    }

    @Test
    fun `money and dates read the way each language writes them`() {
        assertThat(GuideLocale.EN.money(123_456)).isEqualTo("€1,234.56")
        assertThat(GuideLocale.DE.money(123_456)).isEqualTo("1.234,56 €")
        assertThat(GuideLocale.DE.money(680)).isEqualTo("6,80 €")
        assertThat(GuideLocale.EN.date(java.time.LocalDate.of(2026, 10, 10))).isEqualTo("10 October 2026")
        assertThat(GuideLocale.DE.date(java.time.LocalDate.of(2026, 10, 10))).isEqualTo("10. Oktober 2026")
    }

    @Test
    fun `block placeholders become the table, the call to action, and a calculator filled per request`() {
        val guide = Guide.render("g", source("{{PRICE_TABLE}}\n\n{{CALCULATOR}}\n\n{{CTA}}"), prices)

        assertThat(guide.hasCalculator).isTrue()
        val body = guide.body { "<form>asked</form>\n" }
        assertThat(body).contains("<table>", "Business Plus", "no public price", "<a class=\"cta\" href=\"/\">")
        assertThat(body).contains("<div id=\"calculator\">\n<form>asked</form>")
        assertThat(body).doesNotContain("{{")
    }

    /** A guide can name what the scan finds for its own reader; the text is escaped, and every `{{CTA}}` gets it. */
    @Test
    fun `front matter cta replaces the button text in every call to action, as text`() {
        val custom = Guide.render("g", source("{{CTA}}\n\nMiddle.\n\n{{CTA}}").replace("published:", "cta: Find <b>this</b> & that\npublished:"), prices)
            .body { "" }
        val plain = Guide.render("g", source("{{CTA}}"), prices).body { "" }

        assertThat(custom.split("class=\"cta\" href=\"/\">Find &lt;b&gt;this&lt;/b&gt; &amp; that</a>")).hasSize(3)
        assertThat(custom).doesNotContain("<b>", "Find your unused licenses, free")
        assertThat(plain).contains("class=\"cta\" href=\"/\">Find your unused licenses, free</a>")
    }

    /** Most invoices are annual, and "cost per user" searches want a yearly figure: the table carries it, computed, never typed. */
    @Test
    fun `the price table shows the annual plan per user per year, in the guide's language`() {
        val en = Guide.render("en", source("{{PRICE_TABLE}}"), prices).body { "" }
        val de = Guide.render("de", source("{{PRICE_TABLE}}", lang = "de"), prices).body { "" }
        val standard = prices.of(Edition.STANDARD)

        assertThat(en).contains("per user per year", GuideLocale.EN.money(standard.annualMinor * 12))
        assertThat(de).contains("pro Nutzer und Jahr", GuideLocale.DE.money(standard.annualMinor * 12))
    }

    @Test
    fun `an unknown or misplaced placeholder stops the app, it never reaches a reader`() {
        assertThatThrownBy { Guide.render("g", source("{{PRICE_LIST}}"), prices) }.hasMessageContaining("PRICE_LIST")
        assertThatThrownBy { Guide.render("g", source("Inline {{CTA}} here."), prices) }.hasMessageContaining("CTA")
        assertThatThrownBy { Guide.render("g", source("{{PRICE:enterprise:annual}}"), prices) }.hasMessageContaining("enterprise")
        assertThatThrownBy { Guide.render("g", source("{{PRICE:starter}}"), prices) }.hasMessageContaining(":annual or :flexible")
    }

    @Test
    fun `a guide without its front matter, or with an unknown language, doesn't start`() {
        assertThatThrownBy { Guide.render("g", "# Just markdown", prices) }.hasMessageContaining("front-matter")
        assertThatThrownBy { Guide.render("g", source("x").replace("description: What it says.\n", ""), prices) }
            .hasMessageContaining("description")
        assertThatThrownBy { Guide.render("g", source("x", lang = "fr"), prices) }.hasMessageContaining("lang")
        assertThatThrownBy { Guide.render("g", source("x").replace("published: 2026-10-13\n", ""), prices) }
            .hasMessageContaining("published")
    }

    @Test
    fun `raw HTML in a guide is shown as text, and script links are dropped`() {
        val guide = Guide.render("g", source("<script>alert(1)</script>\n\nA [link](javascript:alert(1)) and [one](/support)."), prices)
        val body = guide.body { "" }

        assertThat(body).doesNotContain("<script>", "href=\"javascript:")
        assertThat(body).contains("&lt;script&gt;", "<a href=\"/support\">one</a>")
    }

    @Test
    fun `the structured data is an Article that can't close its own script element`() {
        val guide = Guide.render("g", source("x").replace("title: A guide", "title: A </script> guide"), prices)
        val ld = guide.jsonLd()

        assertThat(ld).startsWith("<script type=\"application/ld+json\">").endsWith("</script>")
        assertThat(ld.removePrefix("<script type=\"application/ld+json\">").removeSuffix("</script>")).doesNotContain("</")
        assertThat(ld).contains("\"@type\":\"Article\"", "\"inLanguage\":\"en-GB\"", "\"dateModified\":\"2026-10-15\"", "\"datePublished\":\"2026-10-13\"")
    }

    /** A graph: the organisation once with an id, the site, the trail, and the article pointing at them. */
    @Test
    fun `the structured data links the article to one organisation and one site by id, and lists its breadcrumb`() {
        val ld = Guide.render("g", source("x"), prices).jsonLd()

        assertThat(ld).contains("\"@graph\"", "\"@id\":\"https://workspaceradar.com/#organization\"", "\"alternateName\":\"Workspace Radar\"")
        assertThat(ld).contains("\"@type\":\"WebSite\"", "\"@type\":\"BreadcrumbList\"", "\"name\":\"The headline\",\"item\":\"https://workspaceradar.com/a-guide\"")
        assertThat(ld).contains("\"author\":{\"@id\":\"https://workspaceradar.com/#organization\"}", "\"isAccessibleForFree\":true", "\"speakable\"")
        assertThat(ld).contains("\"sameAs\":[\"https://findly.tools/workspaceradar\",\"https://github.com/OWNER/workspaceradar-open-data\",\"https://huggingface.co/datasets/OWNER/google-workspace-list-prices-eur\",\"https://doi.org/10.5281/zenodo.23625450\",\"https://www.kaggle.com/datasets/OWNER/google-workspace-list-prices-in-eur-2026\",\"https://www.wikidata.org/wiki/Q141841196\",\"https://www.saashub.com/workspaceradar\",\"https://workspace.google.com/marketplace/app/workspaceradar/914438602226\",\"https://www.crunchbase.com/organization/workspaceradar\",\"https://www.linkedin.com/company/workspaceradar/\",\"https://www.g2.com/products/workspaceradar/reviews\",\"https://www.capterra.com/p/10285715/WorkspaceRadar/\",\"https://www.producthunt.com/products/workspaceradar\"]")
        assertThat(ld).doesNotContain("\"offers\"")
    }

    /**
     * The start page (frontend/index.html) carries the same Organization node, by the same id;
     * two different `sameAs` lists would describe one entity two ways. The frontend copy is the
     * one a person edits when a listing goes live, so this reads it and pins the backend's to it.
     */
    @Test
    fun `the organisation's sameAs list is the one frontend index html carries`() {
        val html = java.io.File("../frontend/index.html").readText()
        val block = Regex("\"sameAs\":\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
            ?: error("frontend/index.html has no sameAs list")
        val frontend = Regex("\"(https://[^\"]+)\"").findAll(block).map { it.groupValues[1] }.toList()

        assertThat(frontend).isNotEmpty().doesNotHaveDuplicates()
        assertThat(Guide.SAME_AS).containsExactlyElementsOf(frontend)
        assertThat(Guide.render("g", source("x"), prices).jsonLd()).contains("\"sameAs\":" + com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Guide.SAME_AS))
    }

    @Test
    fun `a how-to guide may declare itself a TechArticle, and an unknown type doesn't start`() {
        val tech = Guide.render("g", source("x").replace("lang: en-GB", "lang: en-GB\ntype: TechArticle"), prices)
        assertThat(tech.jsonLd()).contains("\"@type\":\"TechArticle\"").doesNotContain("\"@type\":\"Article\"")

        assertThatThrownBy { Guide.render("g", source("x").replace("lang: en-GB", "lang: en-GB\ntype: BlogPosting"), prices) }
            .hasMessageContaining("type")
    }

    /** The sources a guide links are cited in its structured data; our own pages are not citations. */
    @Test
    fun `external links become citations, in order, once each`() {
        val body = "See [help](https://knowledge.workspace.google.com/admin/x) and [ours](/support), then [help](https://knowledge.workspace.google.com/admin/x) again and [MS](https://learn.microsoft.com/y)."
        val guide = Guide.render("g", source(body), prices)

        assertThat(guide.citations).containsExactly("https://knowledge.workspace.google.com/admin/x", "https://learn.microsoft.com/y")
        assertThat(guide.jsonLd()).contains("\"citation\":[\"https://knowledge.workspace.google.com/admin/x\",\"https://learn.microsoft.com/y\"]")
        assertThat(Guide.render("g", source("No links."), prices).jsonLd()).doesNotContain("citation")
    }

    @Test
    fun `the page shows when it was published and last updated, under the headline, in its language`() {
        val en = Guide.render("en", source("Body."), prices).body { "" }
        val de = Guide.render("de", source("Text.", lang = "de"), prices).body { "" }
        val sameDay = Guide.render("en", source("Body.").replace("updated: 2026-10-15", "updated: 2026-10-13"), prices).body { "" }

        assertThat(en).contains("</h1>\n<div class=\"dates\">Published 13 October 2026 · Updated 15 October 2026</div>")
        assertThat(de).contains("<div class=\"dates\">Veröffentlicht am 13. Oktober 2026 · Aktualisiert am 15. Oktober 2026</div>")
        assertThat(sameDay).contains("<div class=\"dates\">Published 13 October 2026</div>").doesNotContain("Updated")
    }

    @Test
    fun `the calculator's answer on an annual plan says renewal, never this month`() {
        val parsed = Calculator.Parsed.Valid(Calculator.Input(20, Edition.STANDARD, ListPricePlan.ANNUAL, 4))
        val en = GuideLocale.EN.calculator("/p", parsed, prices)
        val de = GuideLocale.DE.calculator("/p", parsed, prices)

        assertThat(en).contains("at renewal", "a year").doesNotContain("remove them now")
        assertThat(de).contains("zur Verlängerung").doesNotContain("sofort")
        assertThat(en).contains(GuideLocale.EN.money(4 * prices.of(Edition.STANDARD).annualMinor * 12))
    }

    @Test
    fun `the calculator on Flexible says the saving is immediate, and what annual would save`() {
        val parsed = Calculator.Parsed.Valid(Calculator.Input(10, Edition.STARTER, ListPricePlan.FLEXIBLE, 2))
        val en = GuideLocale.EN.calculator("/p", parsed, prices)

        assertThat(en).contains("remove them now", "on an annual plan would cost")
        assertThat(en).contains("<option value=\"starter\" selected>", "<option value=\"flexible\" selected>", "value=\"10\"", "value=\"2\"")
    }

    @Test
    fun `an invalid question shows the form again with the reason`() {
        val en = GuideLocale.EN.calculator("/p", Calculator.Parsed.Invalid(Calculator.Error.USERS), prices)

        assertThat(en).contains("role=\"alert\"", "between 1 and 300").doesNotContain("class=\"result\"")
    }
}
