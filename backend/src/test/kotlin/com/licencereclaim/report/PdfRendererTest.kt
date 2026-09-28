package com.licencereclaim.report

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PdfRendererTest {

    private val renderer = PdfRenderer()

    private fun page(body: String) = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><style>
body { font-family: 'IBM Plex Sans'; }
@page { @bottom-right { content: "page " counter(page) " of " counter(pages); } }
</style></head><body>$body</body></html>"""

    @Test
    fun `renders a PDF whose text can be read back, accents and dashes included`() {
        val bytes = renderer.render(page("<p>José Müller-Łukasz · 4,180.00 EUR — dormant</p>"))

        assertThat(String(bytes, 0, 5)).isEqualTo("%PDF-")
        Loader.loadPDF(bytes).use { doc ->
            val text = PDFTextStripper().getText(doc)
            assertThat(text).contains("José Müller-Łukasz").contains("4,180.00 EUR — dormant")
            assertThat(text).contains("page 1 of 1")
        }
    }

    @Test
    fun `embeds the bundled font rather than falling back to a base-14 font`() {
        val bytes = renderer.render(page("<p>text</p>"))
        Loader.loadPDF(bytes).use { doc ->
            val fonts = doc.getPage(0).resources.fontNames.map { doc.getPage(0).resources.getFont(it).name }
            assertThat(fonts).anySatisfy { assertThat(it).contains("IBMPlexSans") }
        }
    }

    @Test
    fun `a long document flows onto more pages`() {
        val rows = (1..400).joinToString("") { "<p>row $it</p>" }
        Loader.loadPDF(renderer.render(page(rows))).use { doc ->
            assertThat(doc.numberOfPages).isGreaterThan(1)
        }
    }
}
