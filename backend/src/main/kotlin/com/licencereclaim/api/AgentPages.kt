package com.licencereclaim.api

import com.licencereclaim.legal.PublicPage
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import java.nio.charset.StandardCharsets

/**
 * The scaffold of the agent's signed-out pages (the unsubscribe page, the confirm page): rendered
 * by the server, no script, no external resource, `noindex`, light or dark by the system setting
 * in the public pages' colours ([PublicPage.DARK_GROUND]). Every caller passes its text through [esc].
 */
internal object AgentPages {

    /** [head] is extra markup for the `<head>`, already escaped by the caller (the confirm page's refresh). */
    fun page(title: String, body: String, head: String = "") = """<!DOCTYPE html>
<html lang="en-GB"><head><meta charset="UTF-8"/><meta name="viewport" content="width=device-width, initial-scale=1"/>
<meta name="robots" content="noindex"/><meta name="color-scheme" content="light dark"/><title>${esc(title)}</title>${PublicPage.ICONS}$head
<style>$STYLE</style></head>
<body>
<h1 style="font-size:1.4rem">${esc(title)}</h1>
$body
</body></html>"""

    fun notFound(): ResponseEntity<String> = ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(HTML)
        .header("Cache-Control", "no-store").body(page("Not found", "<p>There is nothing at this address.</p>"))

    /** UTF-8 said out loud: the pages' dashes and the seat addresses are not Latin-1. */
    val HTML = MediaType("text", "html", StandardCharsets.UTF_8)

    /** Light or dark by the system setting, in the public pages' colours ([PublicPage.DARK_GROUND]). */
    val STYLE = "body{font-family:system-ui,sans-serif;max-width:32rem;margin:3rem auto;padding:0 1rem;line-height:1.5;color:#1a1a1a;background:#fff}" +
        "@media (prefers-color-scheme:dark){:root{color-scheme:dark}body{color:${PublicPage.DARK_TEXT};background:${PublicPage.DARK_GROUND}}}"

    fun esc(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
