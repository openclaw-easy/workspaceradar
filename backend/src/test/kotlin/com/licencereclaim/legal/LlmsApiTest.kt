package com.licencereclaim.legal

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.guides.Edition
import com.licencereclaim.guides.GuideController
import com.licencereclaim.guides.GuideLocale
import com.licencereclaim.guides.GuidePrices
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get

/**
 * `/llms.txt` follows llmstxt.org (an H1, a blockquote, prose, then H2 sections that are link lists;
 * parsers keep only the `- [title](url)` lines, which is why no fact lives under an H2), and
 * `/llms-full.txt` is the guides' text in one fetch, generated from the same source as the pages.
 */
class LlmsApiTest : ApiTestBase() {

    @Autowired private lateinit var guides: GuideController
    private val prices = GuidePrices.load()

    private fun text(path: String): String {
        val response = mockMvc.get(path).andExpect { status { isOk() } }.andReturn().response
        assertThat(response.contentType).describedAs(path).contains("text/plain", "charset=UTF-8")
        return response.contentAsString
    }

    @Test
    fun `llms txt has the spec's shape and names every guide`() {
        val llms = text("/llms.txt")
        val lines = llms.lines()

        assertThat(lines.first()).isEqualTo("# WorkspaceRadar")
        assertThat(lines.drop(1).first { it.isNotBlank() }).startsWith("> ")
        val sections = lines.filter { it.startsWith("## ") }
        assertThat(sections).containsExactly("## Guides", "## Product", "## Optional")
        // Under an H2 only list items and blank lines: anything else is dropped by spec-conformant parsers.
        val afterFirstSection = lines.dropWhile { it != sections.first() }
        afterFirstSection.filterNot { it.startsWith("## ") || it.isBlank() }.forEach {
            assertThat(it).describedAs("line under a section").matches("""- \[[^\]]+]\(https://workspaceradar\.com/[^)]*\): .+""")
        }
        GuideController.PATHS.forEach { assertThat(llms).contains("(https://workspaceradar.com$it)") }
        assertThat(llms).contains("(https://workspaceradar.com/privacy)", "(https://workspaceradar.com/impressum)", "llms-full.txt", "formerly G Suite")
    }

    @Test
    fun `llms-full txt carries every guide's text, with its source, and nothing that isn't text`() {
        val full = text("/llms-full.txt")

        guides.all.forEach { guide ->
            assertThat(full).contains("# ${guide.headline}", "Source: https://workspaceradar.com${guide.path}", "Published: ${guide.published}", "Updated: ${guide.updated}")
        }
        assertThat(full).contains("Source: https://workspaceradar.com/support")
        val standard = prices.of(Edition.STANDARD).annualMinor
        assertThat(full).contains(GuideLocale.EN.money(standard), GuideLocale.DE.money(standard))
        assertThat(full).doesNotContain("<", "{{", "name=\"users\"", "&amp;")
    }
}
