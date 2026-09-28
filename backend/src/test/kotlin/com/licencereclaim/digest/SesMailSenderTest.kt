package com.licencereclaim.digest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import software.amazon.awssdk.services.sesv2.SesV2Client
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest
import software.amazon.awssdk.services.sesv2.model.SendEmailResponse

class SesMailSenderTest {

    @Test
    fun `builds one SES request with sender, recipient, both bodies in UTF-8, and the unsubscribe headers`() {
        val client = mock<SesV2Client> {
            on { sendEmail(any<SendEmailRequest>()) } doReturn SendEmailResponse.builder().messageId("m-1").build()
        }
        val id = SesMailSender(client, "changes@app.test").send(
            OutgoingEmail(
                to = "admin@example.test",
                subject = "2 licences released on example.test",
                text = "plain — text",
                html = "<p>html</p>",
                headers = mapOf("List-Unsubscribe" to "<https://app.test/u>", "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click"),
            ),
        )

        assertThat(id).isEqualTo("m-1")
        val request = argumentCaptor<SendEmailRequest>().also { verify(client).sendEmail(it.capture()) }.firstValue
        assertThat(request.fromEmailAddress()).isEqualTo("changes@app.test")
        assertThat(request.destination().toAddresses()).containsExactly("admin@example.test")
        val message = request.content().simple()
        assertThat(message.subject().data()).isEqualTo("2 licences released on example.test")
        assertThat(message.body().text().data()).isEqualTo("plain — text")
        assertThat(message.body().text().charset()).isEqualTo("UTF-8")
        assertThat(message.body().html().data()).isEqualTo("<p>html</p>")
        assertThat(message.headers().associate { it.name() to it.value() }).containsExactlyInAnyOrderEntriesOf(
            mapOf("List-Unsubscribe" to "<https://app.test/u>", "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click"),
        )
    }
}
