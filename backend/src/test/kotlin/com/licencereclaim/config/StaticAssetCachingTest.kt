package com.licencereclaim.config

import com.licencereclaim.api.ApiTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/**
 * Audit 2026-10-16 (C6): the hashed bundles and the self-hosted fonts shipped with no Cache-Control,
 * so every return visit revalidated ~10 files before the app painted. The files under test are
 * stand-ins in src/test/resources/static; the real ones are copied in by the build.
 */
class StaticAssetCachingTest : ApiTestBase() {

    @Test
    fun `hashed bundles and fonts may be kept for a year`() {
        for (path in listOf("/assets/test-asset.js", "/fonts/test-font.woff2")) {
            val response = mockMvc.get(path).andExpect { status { isOk() } }.andReturn().response
            assertThat(response.getHeader("Cache-Control")).describedAs(path).isEqualTo("max-age=31536000, public, immutable")
        }
    }

    /** The start page serves two policies at one URL, so it must keep revalidating (SecurityHeadersFilter). */
    @Test
    fun `the start page itself is still never kept without asking`() {
        assertThat(mockMvc.get("/").andReturn().response.getHeader("Cache-Control")).isEqualTo("no-cache")
    }
}
