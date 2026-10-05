package com.licencereclaim.api

import com.licencereclaim.digest.DigestProperties
import com.licencereclaim.digest.UnsubscribeTokens
import com.licencereclaim.persistence.TenantRepository
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * The unsubscribe link in every change email (spec §7). No session: the signed token is the
 * authority, and it only ever switches emails *off*.
 *
 *  - `GET` shows one button and changes nothing, because mail scanners follow links.
 *  - `POST` is the button and RFC 8058's one-click (`List-Unsubscribe-Post`). It clears the
 *    tenant's recipient only when the token was issued for exactly that recipient.
 *
 * Every well-formed token gets the same "done" page, whether or not it matched: the endpoint
 * never reveals whether a tenant exists or who receives its emails. That page is true for the
 * address the link was sent to, which either just stopped receiving or already had.
 */
@RestController
class DigestUnsubscribeController(
    private val props: DigestProperties,
    private val tenants: TenantRepository,
) {
    private val tokens: UnsubscribeTokens? by lazy {
        props.unsubscribeKey.takeIf { it.isNotBlank() }?.let(::UnsubscribeTokens)
    }

    @GetMapping("/digest/unsubscribe", produces = [MediaType.TEXT_HTML_VALUE])
    fun confirm(@RequestParam(name = "t", required = false) token: String?): ResponseEntity<String> {
        if (token == null || tokens?.tenantOf(token) == null) return invalid()
        val action = "/digest/unsubscribe?t=" + URLEncoder.encode(token, StandardCharsets.UTF_8)
        return ResponseEntity.ok(
            page(
                "Stop change emails?",
                "<p>You'll no longer get an email when seats become dormant or licences are released. " +
                    "You can switch them back on from the History screen.</p>" +
                    "<form method=\"post\" action=\"${esc(action)}\"><button type=\"submit\">Stop these emails</button></form>",
            ),
        )
    }

    @PostMapping("/digest/unsubscribe", produces = [MediaType.TEXT_HTML_VALUE])
    fun unsubscribe(@RequestParam(name = "t", required = false) token: String?): ResponseEntity<String> {
        val signer = tokens ?: return invalid()
        val tenantId = token?.let(signer::tenantOf) ?: return invalid()
        val recipient = tenants.find(tenantId)?.digestRecipient
        if (recipient != null && signer.verify(token, tenantId, recipient)) {
            tenants.clearDigestIfRecipient(tenantId, recipient)
        }
        return ResponseEntity.ok(page("Done", "<p>This address won't get change emails from us any more.</p>"))
    }

    private fun invalid(): ResponseEntity<String> =
        ResponseEntity.badRequest().contentType(MediaType.TEXT_HTML)
            .body(page("This link doesn't work", "<p>It may have been copied incompletely. Every change email has a fresh one.</p>"))

    private fun page(title: String, body: String) = """<!DOCTYPE html>
<html lang="en-GB"><head><meta charset="UTF-8"/><meta name="viewport" content="width=device-width, initial-scale=1"/>
<meta name="robots" content="noindex"/><title>${esc(title)}</title>${com.licencereclaim.legal.PublicPage.ICONS}</head>
<body style="font-family:system-ui,sans-serif;max-width:32rem;margin:3rem auto;padding:0 1rem;line-height:1.5;color:#1a1a1a">
<h1 style="font-size:1.4rem">${esc(title)}</h1>
$body
</body></html>"""

    private fun esc(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
