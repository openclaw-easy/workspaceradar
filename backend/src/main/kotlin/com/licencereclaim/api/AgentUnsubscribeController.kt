package com.licencereclaim.api

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.AgentTokens
import com.licencereclaim.legal.PublicPage
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * The unsubscribe link in every agent email (spec §3.3). No session: the signed token is the
 * authority, and it only ever switches emails *off*.
 *
 *  - `GET` shows one button and changes nothing, because mail scanners follow links.
 *  - `POST` is the button and RFC 8058's one-click (`List-Unsubscribe-Post`). It switches off
 *    every routine of the tenant addressed to the recipient the token was issued for, and only
 *    when that recipient still receives them, so an earlier recipient's link cannot stop a newer
 *    recipient's emails. A sample's link (the connected admin, no routine on) is accepted and
 *    changes nothing: the sample was once-only.
 *
 * With the agent off, nothing here is served.
 */
@RestController
class AgentUnsubscribeController(
    private val props: AgentProperties,
    private val routines: AgentRoutineRepository,
    private val credentials: CredentialRepository,
) {
    private val log = LoggerFactory.getLogger(AgentUnsubscribeController::class.java)
    private val tokens by lazy { AgentTokens(props.linkKey) }

    @GetMapping("/agent/unsubscribe", produces = [MediaType.TEXT_HTML_VALUE])
    fun confirm(@RequestParam(name = "t", required = false) token: String?): ResponseEntity<String> {
        if (!props.enabled) return notFound()
        if (token == null || tokens.tenantOf(token) == null) return invalid()
        val action = "/agent/unsubscribe?t=" + URLEncoder.encode(token, StandardCharsets.UTF_8)
        return ResponseEntity.ok(
            page(
                "Stop these emails?",
                "<p>You'll no longer get the weekly briefing or any other email from ${esc(props.agentName)} at this address. " +
                    "You can switch them back on in Settings.</p>" +
                    "<form method=\"post\" action=\"${esc(action)}\"><button type=\"submit\">Stop these emails</button></form>",
            ),
        )
    }

    @PostMapping("/agent/unsubscribe", produces = [MediaType.TEXT_HTML_VALUE])
    fun unsubscribe(@RequestParam(name = "t", required = false) token: String?): ResponseEntity<String> {
        if (!props.enabled) return notFound()
        val tenantId = token?.let(tokens::tenantOf) ?: return invalid()
        val all = routines.list(tenantId)
        val matching = all.map { it.recipient }.distinct().filter { tokens.verify(token, tenantId, it.trim().lowercase()) }
        if (matching.isNotEmpty()) {
            val off = matching.sumOf { routines.disableAllFor(tenantId, it) }
            log.info("tenant {}: {} routine(s) switched off by an unsubscribe link", tenantId, off)
            return done()
        }
        val admin = credentials.adminEmail(tenantId)?.trim()?.lowercase()
        if (all.isEmpty() && admin != null && tokens.verify(token, tenantId, admin)) return done()
        return invalid()
    }

    private fun done() = ResponseEntity.ok(page("Done", "<p>This address won't get emails from ${esc(props.agentName)} any more.</p>"))

    private fun notFound(): ResponseEntity<String> = ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.TEXT_HTML)
        .body(page("Not found", "<p>There is nothing at this address.</p>"))

    private fun invalid(): ResponseEntity<String> =
        ResponseEntity.badRequest().contentType(MediaType.TEXT_HTML).body(
            page(
                "This link doesn't work",
                "<p>It may have been copied incompletely, or these emails now go to another address. " +
                    "Every email carries a fresh link, and you can switch emails off in Settings.</p>",
            ),
        )

    private fun page(title: String, body: String) = """<!DOCTYPE html>
<html lang="en-GB"><head><meta charset="UTF-8"/><meta name="viewport" content="width=device-width, initial-scale=1"/>
<meta name="robots" content="noindex"/><meta name="color-scheme" content="light dark"/><title>${esc(title)}</title>${PublicPage.ICONS}
<style>$STYLE</style></head>
<body>
<h1 style="font-size:1.4rem">${esc(title)}</h1>
$body
</body></html>"""

    /** Light or dark by the system setting, in the public pages' colours ([PublicPage.DARK_GROUND]). */
    private val STYLE = "body{font-family:system-ui,sans-serif;max-width:32rem;margin:3rem auto;padding:0 1rem;line-height:1.5;color:#1a1a1a;background:#fff}" +
        "@media (prefers-color-scheme:dark){:root{color-scheme:dark}body{color:${PublicPage.DARK_TEXT};background:${PublicPage.DARK_GROUND}}}"

    private fun esc(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
