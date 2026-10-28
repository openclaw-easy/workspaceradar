package com.licencereclaim.api

import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable

/**
 * The app's client-side routes (`frontend/src/App.tsx`, `BrowserRouter`) served as the SPA, so
 * a reload of `/people` or a briefing email's `/p/{id}` link opens the app instead of a 404.
 *
 * An explicit list, never a catch-all: an unknown path still answers 404, and a new client route
 * needs a line here (`SpaRoutesTest` names every one). [SecurityHeadersFilter][com.licencereclaim.config.SecurityHeadersFilter]
 * gives these paths the start page's headers (they are the same document) plus `X-Robots-Tag:
 * noindex`, since the shared `index.html` cannot carry a robots meta of its own.
 */
@Controller
class SpaRoutesController {

    @GetMapping("/home", "/people", "/people/ai", "/activity", "/security", "/settings")
    fun app(): String = INDEX

    @GetMapping("/p/{id}")
    fun proposal(@PathVariable id: String): String = INDEX

    companion object {
        private const val INDEX = "forward:/index.html"

        /** The fixed app paths; `/p/{id}` is matched by [isAppPath]. */
        val APP_PATHS = setOf("/home", "/people", "/people/ai", "/activity", "/security", "/settings")
        private val PROPOSAL = Regex("^/p/[^/]+$")

        fun isAppPath(uri: String): Boolean = uri in APP_PATHS || PROPOSAL.matches(uri)
    }
}
