package com.licencereclaim.contact

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.mail.MailSender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/**
 * The change digest on, the contact form off. A [MailSender] then exists, for the digest, but the
 * form must still refuse a message as unavailable: `contact.enabled` decides, not whether some
 * sender happens to be there. Same configuration as `DigestFlowTest`, so the context is shared.
 */
@TestPropertySource(
    properties = [
        "digest.enabled=true",
        "digest.from=changes@app.test",
        "digest.app-base-url=https://app.test",
        "digest.unsubscribe-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
    ],
)
class ContactFormDigestOnlyTest : ApiTestBase() {

    @MockBean lateinit var mail: MailSender

    @Test
    fun `with only the digest on, a message is refused as unavailable, sends nothing and uses no rate limit`() {
        mockMvc.get("/contact").andExpect { status { isOk() } }

        // More than one address's hourly allowance: every one is "unavailable", never "too many".
        repeat(6) {
            val body = mockMvc.post("/contact") {
                with { it.remoteAddr = "198.51.100.40"; it }
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("name", "Ada"); param("email", "ada@example.org"); param("message", "A message long enough to pass.")
            }.andExpect { status { isServiceUnavailable() } }.andReturn().response.contentAsString
            assertThat(body).contains("isn't available")
        }
        verify(mail, never()).send(any())
    }
}
