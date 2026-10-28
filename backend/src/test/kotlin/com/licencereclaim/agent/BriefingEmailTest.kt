package com.licencereclaim.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

class BriefingEmailTest {
    private val links = BriefingEmail.Links(
        home = "https://app.test/", proposal = { "https://app.test/proposals/$it" },
        unsubscribe = "https://app.test/unsub/abc", settings = "https://app.test/settings",
    )

    private fun render(f: BriefingFacts, labels: Map<UUID, String> = emptyMap()) =
        BriefingEmail.render(f, BriefingTemplate.write(f), labels, links, "Radar", "admin@example.test")

    @Test
    fun `the subject says first look for a sample and weekly otherwise`() {
        val weekly = render(BriefingFixtures.priced())
        assertThat(weekly.subject).isEqualTo("Your weekly briefing for example.test: 916.90 EUR a month on 60 seats nobody has used in 90 days")
        assertThat(render(BriefingFixtures.priced().copy(sample = true)).subject).startsWith("A first look at example.test: ")
    }

    @Test
    fun `each proposal line carries its link and the next step`() {
        val f = BriefingFixtures.everything()
        val mail = render(f)
        for (p in f.proposals) {
            assertThat(mail.text).contains("• ${p.description}").contains("Review in the app: https://app.test/proposals/${p.id}")
            assertThat(mail.html).contains("<a href=\"https://app.test/proposals/${p.id}\">Review in the app</a>")
        }
        assertThat(mail.text).contains("(13.80 EUR a month, at renewal)")
    }

    @Test
    fun `a label leads the line only when given`() {
        val f = BriefingFixtures.everything()
        val id = f.proposals.first().id
        assertThat(render(f, mapOf(id to "Seat 4")).text).contains("• Seat 4: ${f.proposals.first().description}")
        assertThat(render(f).text).doesNotContain("Seat 4").doesNotContain("•  ").doesNotContain(": Release")
    }

    @Test
    fun `without labels the body names nobody and holds no at sign`() {
        val mail = render(BriefingFixtures.everything())
        assertThat(mail.to).isEqualTo("admin@example.test")
        assertThat(mail.text).doesNotContain("@")
        assertThat(mail.html).doesNotContain("@")
    }

    @Test
    fun `unsubscribe headers, footer and no double hyphen`() {
        val mail = render(BriefingFixtures.everything())
        assertThat(mail.headers).containsEntry("List-Unsubscribe", "<https://app.test/unsub/abc>")
            .containsEntry("List-Unsubscribe-Post", "List-Unsubscribe=One-Click")
        assertThat(mail.text).contains("Stop these emails: https://app.test/unsub/abc").contains("Radar changes nothing without your approval")
        assertThat(mail.text).doesNotContain("--")
        assertThat(mail.html).doesNotContain("--")
    }

    @Test
    fun `the sample says why it came and how to get more`() {
        val mail = render(BriefingFixtures.priced().copy(sample = true))
        assertThat(mail.text).contains("the one sample briefing Radar sends").contains("switch it on in Settings")
    }

    @Test
    fun `the estimate note appears only when a list price fed a figure`() {
        assertThat(render(BriefingFixtures.priced()).text).contains("estimated, in whole or in part, from Google's published list price")
        assertThat(render(BriefingFixtures.empty()).text).doesNotContain("list price")
    }

    @Test
    fun `html is escaped`() {
        val mail = render(BriefingFixtures.priced().copy(primaryDomain = "a<b>.test"))
        assertThat(mail.html).contains("a&lt;b&gt;.test").doesNotContain("a<b>")
    }
}
