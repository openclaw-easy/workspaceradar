package com.licencereclaim.report

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder.FontStyle
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * XHTML to PDF bytes. The only class that knows openhtmltopdf exists.
 *
 * IBM Plex Sans is embedded from the classpath (OFL; `resources/fonts/OFL.txt`) -- the same
 * face the web app self-hosts. Without it the renderer falls back to the PDF base-14 fonts,
 * which have no glyphs outside Latin-1: a Polish or Czech name in the seat table would print
 * as `#`.
 */
@Component
class PdfRenderer {

    fun render(xhtml: String): ByteArray {
        val out = ByteArrayOutputStream()
        PdfRendererBuilder()
            .useFastMode()
            .withHtmlContent(xhtml, null)
            .useFont({ font("IBMPlexSans-Regular.ttf") }, FAMILY, 400, FontStyle.NORMAL, true)
            .useFont({ font("IBMPlexSans-SemiBold.ttf") }, FAMILY, 600, FontStyle.NORMAL, true)
            .toStream(out)
            .run()
        return out.toByteArray()
    }

    private fun font(name: String): InputStream =
        requireNotNull(javaClass.getResourceAsStream("/fonts/$name")) { "font $name missing from the classpath" }

    private companion object {
        const val FAMILY = "IBM Plex Sans"
    }
}
