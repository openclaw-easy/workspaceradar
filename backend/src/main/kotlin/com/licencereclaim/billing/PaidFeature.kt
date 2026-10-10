package com.licencereclaim.billing

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.api.tenantId
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * Marks a handler as part of the paid plan (spec §4.3). A new paid endpoint opts in visibly here;
 * PaidFeatureMappingTest fails the build if a History, AI-seats or export handler lacks it.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class PaidFeature

/**
 * Answers 402 `{ "reason": "PAID_FEATURE" }` for a free tenant before a `@PaidFeature` handler
 * runs. No session, or no tenant, passes through: the handler's own 401 is the right answer.
 */
@Component
class PaidFeatureInterceptor(
    private val billing: BillingService,
    private val tenants: TenantRepository,
    private val objectMapper: ObjectMapper,
) : HandlerInterceptor {

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        if (handler !is HandlerMethod || !handler.hasMethodAnnotation(PaidFeature::class.java)) return true
        val tenant = request.tenantId()?.let(tenants::find) ?: return true
        if (billing.isPaid(tenant)) return true
        response.status = 402
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write(objectMapper.writeValueAsString(mapOf("reason" to BillingReasons.PAID_FEATURE)))
        return false
    }
}

@Configuration
class BillingWebConfig(private val paidFeatures: PaidFeatureInterceptor) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(paidFeatures).addPathPatterns("/api/**")
    }
}
