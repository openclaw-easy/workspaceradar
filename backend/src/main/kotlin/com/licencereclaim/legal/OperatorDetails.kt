package com.licencereclaim.legal

import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import java.util.Properties

/**
 * `docs/legal/operator.properties`: the operator details every public page shares (product name,
 * legal name, address, contact emails), written once. Empty keys are left out, so their
 * placeholders stay visible and the page stays a draft.
 */
@Component
class OperatorDetails {

    val values: Map<String, String> = Properties().apply {
        // A Reader, not an InputStream: Properties would read the stream as ISO-8859-1 and mangle
        // the umlauts in a German address.
        ClassPathResource("legal/operator.properties").inputStream.reader(Charsets.UTF_8).use(::load)
    }.entries.associate { (k, v) -> k.toString() to v.toString().trim() }.filterValues { it.isNotEmpty() }

    val productName: String get() = values["PRODUCT_NAME"] ?: "WorkspaceRadar"
}
