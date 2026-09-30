package com.licencereclaim.config

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.signedIn
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/**
 * SameSite=Lax stops other *sites*, not sibling subdomains of our own. This pins that a
 * browser-sent write from anywhere but this origin is refused before it reaches a handler.
 */
class SameOriginWriteFilterTest : ApiTestBase() {

    @Test
    fun `a write the browser marks same-origin goes through`() {
        mockMvc.post("/api/v1/session/logout") { header("Sec-Fetch-Site", "same-origin") }
            .andExpect { status { isNoContent() } }
    }

    @Test
    fun `a write from a sibling subdomain or another site is refused, and nothing is deleted`() {
        val tenant = tenants.create("C-same-origin", "same-origin.test")
        listOf("same-site", "cross-site").forEach { site ->
            mockMvc.delete("/api/v1/tenant") {
                signedIn(tenant.id)
                header("Sec-Fetch-Site", site)
            }.andExpect { status { isForbidden() } }
        }
        org.assertj.core.api.Assertions.assertThat(tenants.find(tenant.id)).isNotNull()
    }

    @Test
    fun `an older browser without Sec-Fetch-Site is judged by its Origin`() {
        mockMvc.post("/api/v1/session/logout") {
            header("Host", "app.example.com")
            header("Origin", "https://blog.example.com")
        }.andExpect { status { isForbidden() } }
        mockMvc.post("/api/v1/session/logout") {
            header("Host", "app.example.com")
            header("Origin", "https://app.example.com")
        }.andExpect { status { isNoContent() } }
        mockMvc.post("/api/v1/session/logout") {
            header("Host", "app.example.com")
            header("Origin", "null")
        }.andExpect { status { isForbidden() } }
    }

    /** No browser headers: no ambient cookie to abuse. Also a mail provider's one-click unsubscribe. */
    @Test
    fun `a request with neither header is not a browser and is let through`() {
        mockMvc.post("/api/v1/session/logout").andExpect { status { isNoContent() } }
    }

    @Test
    fun `reads are never checked`() {
        mockMvc.get("/api/v1/session") { header("Sec-Fetch-Site", "cross-site") }
            .andExpect { status { isUnauthorized() } }
    }
}
