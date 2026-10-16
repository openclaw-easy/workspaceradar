package com.licencereclaim.contact

import com.licencereclaim.legal.OperatorDetails
import com.licencereclaim.legal.PublicPage
import com.licencereclaim.legal.PublicPage.esc
import com.licencereclaim.mail.MailSendFailed
import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.OutgoingEmail
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The public contact form: the second contact channel § 5 DDG asks for besides email, so the
 * Impressum needs no phone number.
 *
 *  - **Nothing is stored.** Each message is forwarded by email (SES) to the operator's mailbox,
 *    with Reply-To set to the visitor, and is gone from the app once sent.
 *  - **Nothing personal is logged:** not the visitor's address, not the message. A failure is
 *    logged by type only (DATA-INVENTORY).
 *  - **Spam:** a hidden honeypot field and per-address and per-day caps ([ContactRateLimiter]), so
 *    no third-party CAPTCHA sees the visitor. Cross-site posts are refused by SameOriginWriteFilter.
 *  - **No session** is created: the form needs none.
 */
@RestController
class ContactController(
    private val props: ContactProperties,
    private val limiter: ContactRateLimiter,
    private val mailSender: ObjectProvider<MailSender>,
    private val operator: OperatorDetails,
) {
    private val log = LoggerFactory.getLogger(ContactController::class.java)

    @GetMapping("/contact", produces = [MediaType.TEXT_HTML_VALUE])
    fun form(): ResponseEntity<String> = page(HttpStatus.OK, formHtml(Input("", "", ""), emptyList()))

    @PostMapping("/contact", produces = [MediaType.TEXT_HTML_VALUE])
    fun submit(
        @RequestParam(defaultValue = "") name: String,
        @RequestParam(defaultValue = "") email: String,
        @RequestParam(defaultValue = "") message: String,
        @RequestParam(defaultValue = "") website: String,
        request: HttpServletRequest,
    ): ResponseEntity<String> {
        val input = Input(name.trim(), email.trim(), message.trim())
        val errors = validate(input)
        if (errors.isNotEmpty()) return page(HttpStatus.BAD_REQUEST, formHtml(input, errors))

        // A bot that fills the hidden field is told it worked, so it learns nothing.
        if (website.isNotBlank()) return page(HttpStatus.OK, thanksHtml(null))

        // `contact.enabled` decides: the digest alone also creates a sender, whose contact
        // settings were never checked. Asked before the limiter, so a refusal costs no allowance.
        val sender = mailSender.ifAvailable?.takeIf { props.enabled }
            ?: return page(HttpStatus.SERVICE_UNAVAILABLE, notice("The contact form isn't available yet", "Please try again later."))
        if (!limiter.tryAcquire(request.remoteAddr ?: "unknown")) {
            return page(
                HttpStatus.TOO_MANY_REQUESTS,
                notice("Too many messages", "We've received several messages from you in a short time. Please try again in an hour."),
            )
        }

        return try {
            sender.send(email(input))
            log.info("contact message forwarded")
            page(HttpStatus.OK, thanksHtml(input.email))
        } catch (e: Exception) {
            // The type only: a message could repeat the visitor's address or text.
            val reason = if (e is MailSendFailed) "MailSendFailed: ${e.message}" else e.javaClass.simpleName
            log.warn("contact message could not be forwarded: {}", reason)
            page(HttpStatus.SERVICE_UNAVAILABLE, notice("Your message couldn't be sent", "Nothing was lost on your side: please try again in a few minutes."))
        }
    }

    private data class Input(val name: String, val email: String, val message: String)

    private fun validate(input: Input): List<String> = buildList {
        if (input.name.isEmpty() || input.name.length > MAX_NAME) add("Please enter your name (up to $MAX_NAME characters).")
        if (!EMAIL.matches(input.email) || input.email.length > MAX_EMAIL) add("Please enter a valid email address, so we can reply.")
        if (input.message.length < MIN_MESSAGE) add("Please write a message of at least $MIN_MESSAGE characters.")
        if (input.message.length > MAX_MESSAGE) add("Please keep the message under $MAX_MESSAGE characters.")
    }

    private fun email(input: Input): OutgoingEmail {
        val product = operator.productName
        // One line, so nothing in the name can start a new header (header injection).
        val oneLineName = input.name.replace(Regex("[\\r\\n\\t]+"), " ").take(80)
        val text = buildString {
            append("New message via the $product contact form\n\n")
            append("Name: ${input.name}\n")
            append("Email: ${input.email}\n\n")
            append(input.message)
            append("\n\n--\nReply to this email to answer. $product does not store the message.\n")
        }
        val html = "<p>New message via the ${esc(product)} contact form</p>" +
            "<p><strong>Name:</strong> ${esc(input.name)}<br/><strong>Email:</strong> ${esc(input.email)}</p>" +
            "<pre style=\"white-space:pre-wrap;font-family:inherit\">${esc(input.message)}</pre>" +
            "<p style=\"color:#666;font-size:12px\">Reply to this email to answer. ${esc(product)} does not store the message.</p>"
        return OutgoingEmail(
            to = props.forwardTo,
            subject = "[$product] Contact from $oneLineName",
            text = text,
            html = html,
            from = props.from,
            replyTo = input.email,
        )
    }

    private fun formHtml(input: Input, errors: List<String>): String = buildString {
        append("<h1>Contact</h1>\n")
        append("<p>Questions about ${esc(operator.productName)}, a problem, or feedback? Write to us and we'll reply by email.</p>\n")
        if (errors.isNotEmpty()) {
            append("<div class=\"error\" role=\"alert\"><ul>")
            errors.forEach { append("<li>${esc(it)}</li>") }
            append("</ul></div>\n")
        }
        append("<form method=\"post\" action=\"/contact\">\n")
        append("<label>Name<input name=\"name\" autocomplete=\"name\" required maxlength=\"$MAX_NAME\" value=\"${esc(input.name)}\"/></label>\n")
        append("<label>Email<input name=\"email\" type=\"email\" autocomplete=\"email\" required maxlength=\"$MAX_EMAIL\" value=\"${esc(input.email)}\"/></label>\n")
        append("<label>Message<textarea name=\"message\" required minlength=\"$MIN_MESSAGE\" maxlength=\"$MAX_MESSAGE\">${esc(input.message)}</textarea></label>\n")
        append("<div class=\"hp\" aria-hidden=\"true\"><label>Leave this field empty<input name=\"website\" tabindex=\"-1\" autocomplete=\"off\"/></label></div>\n")
        append("<p class=\"hint\">We use your name, email address and message only to answer you. Please don't send employee lists or other personal data about your users. See the <a href=\"/privacy\">privacy policy</a>.</p>\n")
        append("<button type=\"submit\">Send message</button>\n</form>\n")
    }

    private fun thanksHtml(replyTo: String?): String =
        "<h1>Thank you</h1>\n<p>Your message has been sent." +
            (replyTo?.let { " We'll reply to <strong>${esc(it)}</strong>." } ?: "") + "</p>\n<p><a href=\"/\">Back to the start page</a></p>\n"

    private fun notice(title: String, text: String): String = "<h1>${esc(title)}</h1>\n<p>${esc(text)}</p>\n<p><a href=\"/contact\">Back to the form</a></p>\n"

    private fun page(status: HttpStatus, body: String): ResponseEntity<String> =
        ResponseEntity.status(status).contentType(MediaType(MediaType.TEXT_HTML, Charsets.UTF_8)).body(PublicPage.html("Contact", body, "/contact", DESCRIPTION))

    private companion object {
        const val DESCRIPTION = "Write to WorkspaceRadar: questions about the Google Workspace licence audit, " +
            "your data or billing. We reply by email within two working days."
        const val MAX_NAME = 100
        const val MAX_EMAIL = 254
        const val MIN_MESSAGE = 10
        const val MAX_MESSAGE = 5000

        // Deliberately simple: something@something.tld, no spaces. The reply is the real check.
        val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    }
}
