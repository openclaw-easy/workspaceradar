package com.licencereclaim.contact

import com.licencereclaim.api.ApiTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** With `contact.enabled=false` (the default, and every local run) no SES client exists. The page
 *  still renders, so it can be reviewed, but a message is never silently dropped. */
class ContactFormDisabledTest : ApiTestBase() {

    @Test
    fun `the form renders, and a message is refused as unavailable rather than lost`() {
        mockMvc.get("/contact").andExpect { status { isOk() } }

        val body = mockMvc.post("/contact") {
            contentType = MediaType.APPLICATION_FORM_URLENCODED
            param("name", "Ada"); param("email", "ada@example.org"); param("message", "A message long enough to pass.")
        }.andExpect { status { isServiceUnavailable() } }.andReturn().response.contentAsString

        assertThat(body).contains("isn't available")
    }
}
