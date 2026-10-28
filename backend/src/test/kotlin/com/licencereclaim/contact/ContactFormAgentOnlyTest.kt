package com.licencereclaim.contact

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.mail.MailSender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/**
 * The agent on, the contact form off. A [MailSender] then exists, for the agent, but the form
 * must still refuse a message as unavailable: `contact.enabled` decides, not whether some sender
 * happens to be there. Shares the agent tests' context.
 */
class ContactFormAgentOnlyTest : AgentTestBase() {

    @Test
    fun `with only the agent on, a message is refused as unavailable, sends nothing and uses no rate limit`() {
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
        assertThat(mail.sent).isEmpty()
    }
}
