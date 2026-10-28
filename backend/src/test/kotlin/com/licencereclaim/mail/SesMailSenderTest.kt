package com.licencereclaim.mail

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.verify
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.sesv2.SesV2Client
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException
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

    private val email = OutgoingEmail("admin@example.test", "s", "t", "<p>h</p>", emptyMap())

    /** DATA-INVENTORY gap 6: SES puts the recipient's address in its error messages, and the
     *  caller logs and stores what it is given. Only the error code and status may leave here. */
    @Test
    fun `a refused send reports the SES error code and status, never SES's message or the address`() {
        val refused = MessageRejectedException.builder()
            .message("Email address is not verified. The following identities failed the check in region EU-WEST-1: admin@example.test")
            .statusCode(400)
            .awsErrorDetails(AwsErrorDetails.builder().errorCode("MessageRejected").errorMessage("... admin@example.test").build())
            .build()
        val client = mock<SesV2Client> { on { sendEmail(any<SendEmailRequest>()) } doThrow refused }

        val thrown = catchThrowable { SesMailSender(client, "changes@app.test").send(email) }

        assertThat(thrown).isInstanceOf(MailSendFailed::class.java).hasNoCause()
        assertThat(thrown.message).isEqualTo("SES MessageRejected (HTTP 400)")
    }

    @Test
    fun `a send that never reaches SES reports the exception type only`() {
        val client = mock<SesV2Client> {
            on { sendEmail(any<SendEmailRequest>()) } doThrow SdkClientException.create("Unable to execute HTTP request for admin@example.test")
        }

        val thrown = catchThrowable { SesMailSender(client, "changes@app.test").send(email) }

        assertThat(thrown).isInstanceOf(MailSendFailed::class.java).hasNoCause()
        assertThat(thrown.message).isEqualTo("SES client SdkClientException")
    }

    /** The contact form sends from its own address, and replies go to the visitor. */
    @Test
    fun `an email can name its own sender and a reply-to address`() {
        val client = mock<SesV2Client> {
            on { sendEmail(any<SendEmailRequest>()) } doReturn SendEmailResponse.builder().messageId("m-2").build()
        }
        SesMailSender(client, "changes@app.test").send(
            OutgoingEmail("owner@example.test", "s", "t", "<p>h</p>", emptyMap(), from = "contact@app.test", replyTo = "visitor@example.org"),
        )

        val request = argumentCaptor<SendEmailRequest>().also { verify(client).sendEmail(it.capture()) }.firstValue
        assertThat(request.fromEmailAddress()).isEqualTo("contact@app.test")
        assertThat(request.replyToAddresses()).containsExactly("visitor@example.org")
    }

    @Test
    fun `without its own sender an email goes from the default, with no reply-to`() {
        val client = mock<SesV2Client> {
            on { sendEmail(any<SendEmailRequest>()) } doReturn SendEmailResponse.builder().messageId("m-3").build()
        }
        SesMailSender(client, "changes@app.test").send(email)

        val request = argumentCaptor<SendEmailRequest>().also { verify(client).sendEmail(it.capture()) }.firstValue
        assertThat(request.fromEmailAddress()).isEqualTo("changes@app.test")
        assertThat(request.replyToAddresses()).isEmpty()
    }

    @Test
    fun `sending email refuses to start outside eu-west-1`() {
        assertThatCode { requireEuWest1ForMail(mapOf("AWS_REGION" to "eu-west-1")) }.doesNotThrowAnyException()
        assertThatThrownBy { requireEuWest1ForMail(mapOf("AWS_REGION" to "us-east-1")) }.hasMessageContaining("eu-west-1")
        assertThatThrownBy { requireEuWest1ForMail(emptyMap()) }.hasMessageContaining("eu-west-1")
    }
}
