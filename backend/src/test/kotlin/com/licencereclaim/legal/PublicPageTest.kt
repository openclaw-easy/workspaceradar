package com.licencereclaim.legal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The public pages' dark scheme (2026-11-07) is the app's, by hand: the guides, the legal pages
 * and the contact form are server-rendered, so they cannot import the frontend's theme. These
 * tests read the theme instead and fail if the colours drift apart.
 */
class PublicPageTest {

    private val page = PublicPage.html("Title", "<p>Body</p>", "/privacy", "A description.")
    private val theme = File("../frontend/src/theme.ts").readText()

    /** theme.ts's `DARK` scheme, from its declaration to the end of its object. */
    private val darkScheme = theme.substringAfter("const DARK: SchemeColours = {").substringBefore("\n};")

    /** The first colour [pattern] captures in [source], lower-cased; fails if there is none. */
    private fun colour(source: String, pattern: Regex): String =
        requireNotNull(pattern.find(source)) { "theme.ts no longer matches $pattern" }.groupValues[1].lowercase()

    /** A `slate[n]` reference in the dark scheme, resolved through theme.ts's `slate` table. */
    private fun darkSlate(role: Regex): String {
        val shade = colour(darkScheme, role)
        return colour(theme, Regex("""\n  $shade: "(#[0-9A-Fa-f]{6})""""))
    }

    @Test
    fun `tells the browser it has a light and a dark scheme`() {
        assertThat(page).contains("<meta name=\"color-scheme\" content=\"light dark\"/>")
        assertThat(page).contains(":root{color-scheme:light dark}")
        assertThat(page).contains("@media (prefers-color-scheme:dark){:root{color-scheme:dark}")
    }

    @Test
    fun `paints the dark scheme in the app's ground, text and link colours`() {
        val dark = page.substringAfter("@media (prefers-color-scheme:dark){")
        assertThat(darkScheme).contains("background: { default: DARK_GROUND")
        assertThat(colour(theme, Regex("""const DARK_GROUND = "(#[0-9A-Fa-f]{6})""""))).isEqualTo(PublicPage.DARK_GROUND)
        assertThat(darkSlate(Regex("""text: \{ primary: slate\[(\d+)]"""))).isEqualTo(PublicPage.DARK_TEXT)
        assertThat(darkSlate(Regex("""text: \{ primary: slate\[\d+], secondary: slate\[(\d+)]"""))).isEqualTo(PublicPage.DARK_MUTED)
        // Links: the dark primary's light shade, which the app also uses where indigo is read as text on a tint.
        assertThat(colour(darkScheme, Regex("""primary: \{[^}]*light: "(#[0-9A-Fa-f]{6})""""))).isEqualTo(PublicPage.DARK_LINK)
        assertThat(dark).contains("body{background:${PublicPage.DARK_GROUND};color:${PublicPage.DARK_TEXT}}")
        assertThat(dark).contains("a{color:${PublicPage.DARK_LINK}}")
    }

    /** The bright indigo glared on the dark ground (owner, 2026-11-12): the form's button and a lone call to action take the app's muted one. */
    @Test
    fun `fills the dark scheme's buttons in the app's muted button indigo, not the bright one`() {
        val dark = page.substringAfter("@media (prefers-color-scheme:dark){")
        val button = colour(theme, Regex("""const DARK_BUTTON = "(#[0-9A-Fa-f]{6})""""))
        val hover = colour(theme, Regex("""const DARK_BUTTON_HOVER = "(#[0-9A-Fa-f]{6})""""))
        assertThat(PublicPage.DARK_BUTTON).isEqualTo(button)
        assertThat(PublicPage.DARK_BUTTON_HOVER).isEqualTo(hover)
        assertThat(dark).contains("button{background:$button}button:hover{background:$hover}")
        assertThat(dark).contains(".cta{background:$button}")
        assertThat(dark).doesNotContain("#4f46e5")
        // The call to action inside the ink panel stays white, as on the landing page.
        assertThat(dark).contains(".cta-box .cta,.cta-box .cta:visited{background:#fff;color:#4338ca}")
    }

    @Test
    fun `paints the light scheme in the app's text colour on white`() {
        assertThat(page).contains("color:#0f172a;background:#fff;")
    }
}
