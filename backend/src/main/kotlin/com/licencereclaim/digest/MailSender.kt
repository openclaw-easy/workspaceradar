package com.licencereclaim.digest

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sesv2.SesV2Client
import software.amazon.awssdk.services.sesv2.model.Body
import software.amazon.awssdk.services.sesv2.model.Content
import software.amazon.awssdk.services.sesv2.model.Destination
import software.amazon.awssdk.services.sesv2.model.EmailContent
import software.amazon.awssdk.services.sesv2.model.Message
import software.amazon.awssdk.services.sesv2.model.MessageHeader
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest

/** One email, ready to send. [headers] are extra headers such as `List-Unsubscribe`. */
data class OutgoingEmail(
    val to: String,
    val subject: String,
    val text: String,
    val html: String,
    val headers: Map<String, String>,
)

/** Sends one email and returns the provider's message id. Throws on failure. */
fun interface MailSender {
    fun send(email: OutgoingEmail): String?
}

/** AWS SES v2, pinned to eu-west-1. The only class allowed to use the SES SDK (ArchitectureTest). */
class SesMailSender(private val client: SesV2Client, private val from: String) : MailSender, AutoCloseable {

    override fun send(email: OutgoingEmail): String? {
        val utf8 = { data: String -> Content.builder().data(data).charset("UTF-8").build() }
        val request = SendEmailRequest.builder()
            .fromEmailAddress(from)
            .destination(Destination.builder().toAddresses(email.to).build())
            .content(
                EmailContent.builder().simple(
                    Message.builder()
                        .subject(utf8(email.subject))
                        .body(Body.builder().text(utf8(email.text)).html(utf8(email.html)).build())
                        .headers(email.headers.map { (name, value) -> MessageHeader.builder().name(name).value(value).build() })
                        .build(),
                ).build(),
            )
            .build()
        return client.sendEmail(request).messageId()
    }

    override fun close() = client.close()
}

/**
 * Refuses to send from anywhere but eu-west-1, the same residency rule the AI brief follows.
 * The client is pinned in code as well; this makes a misconfigured environment loud.
 */
internal fun requireEuWest1ForDigest(env: Map<String, String>) {
    require(env["AWS_REGION"] == "eu-west-1") {
        "digest.enabled=true requires AWS_REGION=eu-west-1 (found ${env["AWS_REGION"]}); refusing to send data elsewhere"
    }
}

@Configuration
class DigestConfig {
    /** Only exists with `digest.enabled=true`. Credentials come from the standard AWS chain
     *  (the ECS task role in production). Spring closes it at shutdown. */
    @Bean
    @ConditionalOnProperty(name = ["digest.enabled"], havingValue = "true")
    fun mailSender(props: DigestProperties): MailSender {
        props.requireComplete()
        requireEuWest1ForDigest(System.getenv())
        val client = SesV2Client.builder()
            .region(Region.EU_WEST_1)
            // The JDK-based client: see build.gradle.kts for why no Apache or Netty client is on the classpath.
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .build()
        return SesMailSender(client, props.from)
    }
}
