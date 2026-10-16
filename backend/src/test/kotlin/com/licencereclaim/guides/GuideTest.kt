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
        assertThat(ld).contains("\"@type\":\"Article\"", "\"inLanguage\":\"en-GB\"", "\"dateModified\":\"2026-10-15\"")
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
