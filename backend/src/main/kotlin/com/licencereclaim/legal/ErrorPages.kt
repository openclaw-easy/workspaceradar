package com.licencereclaim.legal

import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorViewResolver
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.View

/**
 * The page a browser sees for an error, in place of Spring's "Whitelabel Error Page" (found on the
 * live site, 2026-10-13: a mistyped address showed Spring's fallback, which looks broken and names
 * the framework). Spring Boot asks this only for requests that accept HTML; an API client still
 * gets the JSON error body.
 *
 * Says nothing about the request or the failure beyond its kind: no path, no exception, no trace.
 * `noindex`, and no canonical link, so a search engine never takes it for a page.
 */
@Component
class ErrorPages : ErrorViewResolver {

    override fun resolveErrorView(request: HttpServletRequest, status: HttpStatus, model: Map<String, Any>): ModelAndView =
        ModelAndView(page(status)).also { it.status = status }

    companion object {
        fun html(status: HttpStatus): String {
            val (title, text) = when (status) {
                HttpStatus.NOT_FOUND ->
                    "Page not found" to "There is no page at this address. It may have moved, or the link may have a typo."
                else ->
                    "Something went wrong" to "This page couldn't be shown just now. Please try again in a minute."
            }
            val body = "<h1>$title</h1>\n<p>$text</p>\n<p><a href=\"/\">Go to the home page</a> or see the " +
                "<a href=\"/google-workspace-pricing\">Google Workspace pricing guide</a>.</p>\n"
            return PublicPage.html(title, body, "/", text, noindex = true, canonical = false)
        }

        private fun page(status: HttpStatus) = View { _, _, response ->
            response.status = status.value()
            response.contentType = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8"
            response.writer.write(html(status))
        }
    }
}
