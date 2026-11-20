package com.licencereclaim.billing

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping

/**
 * The architecture test of spec §8, against Spring's real mappings: a History, AI-seats or export
 * handler without `@PaidFeature` fails the build, and so does the annotation on anything else.
 */
class PaidFeatureMappingTest : PostgresTestBase() {

    @Autowired @Qualifier("requestMappingHandlerMapping")
    lateinit var mapping: RequestMappingHandlerMapping

    private fun patterns(paid: Boolean): Set<String> = mapping.handlerMethods
        .filter { (_, method) -> method.hasMethodAnnotation(PaidFeature::class.java) == paid }
        .flatMap { (info, _) -> info.patternValues }.toSet()

    @Test
    fun `exactly the paid endpoints carry PaidFeature`() {
        assertThat(patterns(paid = true)).containsExactlyInAnyOrder(
            "/api/v1/history",
            "/api/v1/scans/{id}/ai-seats",
            "/api/v1/scans/{id}/seats.csv",
            "/api/v1/scans/{id}/renewal-plan.csv",
            "/api/v1/scans/{id}/report.pdf",
        )
    }

    @Test
    fun `every export (a csv or pdf endpoint) is paid, but the domain's own action log`() {
        val unpaidExports = patterns(paid = false).filter { it.endsWith(".csv") || it.endsWith(".pdf") }
        // Ruling 426 (spec 2026-11-20 §5): the record of changes made to the domain is never gated, as undo is not.
        assertThat(unpaidExports).containsExactly("/api/v1/agent/actions.csv")
    }
}
