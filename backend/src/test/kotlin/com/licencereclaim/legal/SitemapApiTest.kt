package com.licencereclaim.legal

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.guides.GuideController
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get

/**
 * The sitemap is generated from the pages' own dates (audit 2026-10-16, C8: the hand-kept XML was
 * wrong on six of fourteen URLs after eleven days, and Google drops `lastmod` for the whole file
 * once it finds it unreliable).
 */
class SitemapApiTest : ApiTestBase() {

    @Autowired private lateinit var guides: GuideController

    private fun sitemap(): String = mockMvc.get("/sitemap.xml").andExpect {
        status { isOk() }
        content { contentTypeCompatibleWith(MediaType.APPLICATION_XML) }
    }.andReturn().response.contentAsString

    @Test
    fun `lists every public page once, each with the date its source last changed`() {
        val xml = sitemap()
        val locs = Regex("<loc>([^<]+)</loc>").findAll(xml).map { it.groupValues[1] }.toList()

        assertThat(locs).doesNotHaveDuplicates().hasSize(18)
        assertThat(locs).contains("https://workspaceradar.com/", "https://workspaceradar.com/privacy", "https://workspaceradar.com/impressum", "https://workspaceradar.com/contact")
        GuideController.PATHS.forEach { assertThat(locs).contains("https://workspaceradar.com$it") }
        assertThat(Regex("<lastmod>([^<]+)</lastmod>").findAll(xml).count()).isEqualTo(18)
        Regex("<lastmod>([^<]+)</lastmod>").findAll(xml).forEach { assertThat(it.groupValues[1]).matches("""\d{4}-\d{2}-\d{2}""") }
        assertThat(xml).doesNotContain("changefreq", "priority", "/api/", "/oauth2/", "/agent/")
    }

    /** A page's "Last updated" is a promise (privacy §11), and the sitemap's date must not say another day. */
    @Test
    fun `a legal page that states when it was last updated states the sitemap's date`() {
        val format = java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.ENGLISH)
        listOf("/privacy", "/terms").forEach { path ->
            val page = mockMvc.get(path).andReturn().response.contentAsString
            assertThat(page).describedAs(path).contains("Last updated: ${format.format(LegalController.FILES.getValue(path).updated)}")
        }
        // The DPA says it in a sentence of its own.
        val dpa = mockMvc.get("/dpa").andReturn().response.contentAsString
        assertThat(dpa).contains("last updated ${format.format(LegalController.FILES.getValue("/dpa").updated)}")
    }

    @Test
    fun `a guide's lastmod is the updated date in its own front matter`() {
        val xml = sitemap()
        guides.all.forEach { guide ->
            assertThat(xml).describedAs(guide.path).contains("<loc>https://workspaceradar.com${guide.path}</loc><lastmod>${guide.updated}</lastmod>")
        }
    }
}
