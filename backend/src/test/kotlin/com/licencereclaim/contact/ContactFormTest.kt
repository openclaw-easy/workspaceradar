package com.licencereclaim.contact

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.mail.MailSendFailed
import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.OutgoingEmail
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.reset
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.slf4j.LoggerFactory
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.RequestPostProcessor

/**
 * The public contact form (§ 5 DDG's second contact channel, instead of a phone number). Messages
 * are not stored: each one is forwarded by email to the operator, with Reply-To set to the visitor.
 * Only the SES client is replaced, by a mock [MailSender].
 */
@TestPropertySource(
    properties = [
        "contact.enabled=true",
        "contact.from=contact@app.test",
        "contact.forward-to=owner@example.test",
    ],
)
class ContactFormTest : ApiTestBase() {

    @MockBean lateinit var mail: MailSender

    @BeforeEach
    fun resetMail() {
        reset(mail)
        whenever(mail.send(any())).thenReturn("ses-1")
    }

    private fun from(ip: String) = RequestPostProcessor { it.remoteAddr = ip; it }

    private fun send(
        ip: String,
        name: String = "Ada Admin",
        email: String = "ada@example.org",
        message: String = "We have 40 seats and want to know how the scan works.",
        website: String = "",
    ) = mockMvc.post("/contact") {
        with(from(ip))
        contentType = MediaType.APPLICATION_FORM_URLENCODED
        param("name", name)
        param("email", email)
        param("message", message)
        param("website", website)
    }

    private fun sent(): OutgoingEmail = argumentCaptor<OutgoingEmail>().also { verify(mail).send(it.capture()) }.firstValue

    @Test
    fun `the form is a plain HTML page that posts to itself and creates no session`() {
        val response = mockMvc.get("/contact").andExpect {
            status { isOk() }
            content { contentTypeCompatibleWith(MediaType.TEXT_HTML) }
        }.andReturn().response

        val body = response.contentAsString
        assertThat(body).contains("<form method=\"post\" action=\"/contact\"")
        assertThat(body).contains("name=\"name\"", "name=\"email\"", "name=\"message\"", "name=\"website\"")
        assertThat(body).contains("href=\"/privacy\"")
        assertThat(response.getHeader("Set-Cookie")).isNull()
    }

    @Test
    fun `a message is forwarded to the operator, from the contact address, with replies going to the visitor`() {
        send("198.51.100.1").andExpect { status { isOk() } }

        val email = sent()
        assertThat(email.to).isEqualTo("owner@example.test")
        assertThat(email.from).isEqualTo("contact@app.test")
        assertThat(email.replyTo).isEqualTo("ada@example.org")
        assertThat(email.subject).contains("WorkspaceRadar", "Ada Admin")
        assertThat(email.text).contains("We have 40 seats", "ada@example.org")
    }

    @Test
    fun `the thank-you page names the address the reply will go to`() {
        val body = send("198.51.100.2").andReturn().response.contentAsString

        assertThat(body).contains("Thank you", "ada@example.org")
    }

    @Test
    fun `invalid input is shown again with the problem named, escaped, and nothing is sent`() {
        val body = send("198.51.100.3", name = "<script>x</script>", email = "not-an-email", message = "hi")
            .andExpect { status { isBadRequest() } }.andReturn().response.contentAsString

        assertThat(body).contains("valid email address", "at least")
        assertThat(body).doesNotContain("<script>x</script>").contains("&lt;script&gt;x&lt;/script&gt;")
        verify(mail, never()).send(any())
    }

    @Test
    fun `a filled honeypot looks like success to the bot, and nothing is sent`() {
        send("198.51.100.4", website = "https://spam.example").andExpect { status { isOk() } }

        verify(mail, never()).send(any())
    }

    @Test
    fun `line breaks in the name cannot reach the subject line`() {
        send("198.51.100.5", name = "Eve\r\nBcc: victim@example.org")

        assertThat(sent().subject).doesNotContain("\r", "\n")
    }

    @Test
    fun `one address can send five messages an hour, then is refused without sending`() {
        repeat(5) { send("198.51.100.6").andExpect { status { isOk() } } }

        send("198.51.100.6").andExpect { status { isTooManyRequests() } }
        verify(mail, org.mockito.kotlin.times(5)).send(any())
        // Another visitor is not affected.
        send("198.51.100.7").andExpect { status { isOk() } }
    }

    @Test
    fun `a send that fails says so, and neither the visitor's address nor the message reaches a log`() {
        whenever(mail.send(any())).thenThrow(MailSendFailed("SES MessageRejected (HTTP 400)"))
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val originalLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)

        val body = try {
            send("198.51.100.8", email = "private.person@example.org", message = "My secret question about licences")
                .andExpect { status { isServiceUnavailable() } }.andReturn().response.contentAsString
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }

        assertThat(body).contains("couldn't be sent")
        val logged = appender.list.joinToString("\n") { it.formattedMessage + it.throwableProxy?.message.orEmpty() }
        assertThat(logged).doesNotContain("private.person@example.org", "My secret question")
    }

    @Test
    fun `a post from another site is refused before it is read`() {
        mockMvc.post("/contact") {
            with(from("198.51.100.9"))
            header("Sec-Fetch-Site", "cross-site")
            contentType = MediaType.APPLICATION_FORM_URLENCODED
            param("name", "x"); param("email", "x@example.org"); param("message", "a cross-site message")
        }.andExpect { status { isForbidden() } }
        verify(mail, never()).send(any())
    }

    @Test
    fun `the Impressum and the support page link the form`() {
        for (path in listOf("/impressum", "/support")) {
            assertThat(mockMvc.get(path).andReturn().response.contentAsString).describedAs(path).contains("href=\"/contact\"")
        }
    }
}
