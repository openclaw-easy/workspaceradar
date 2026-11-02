package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.persistence.CredentialRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * A session belongs to the admin who signed in. When another admin of the domain connects, their grant replaces the first
 * admin's, but the first admin's session lives on for up to [MAX_SESSION_AGE]. Reading is harmless (they could read it this
 * morning); writing is not: they could approve a change on the new admin's grant, undo, delete the tenant, or address the
 * weekly briefing to themselves. So every write under the API by a session whose admin is not the credential's answers
 * 409 `SIGN_IN_AGAIN`, before any handler runs. Every write, not a list: a new endpoint is covered without anyone
 * remembering it (ruling 37).
 *
 * Passes through: no session or no tenant (the handler's own 401, or an endpoint that takes no session, like the Stripe
 * webhook); a tenant with no credential (no one was displaced, and a tenant without a grant must still be able to disconnect);
 * signing out. A session with no admin email cannot be told apart and also passes: the callback always records one, and
 * sessions die within [MAX_SESSION_AGE], so none exists in production. Only the tests' sessions lack it.
 */
@Component
class CurrentAdminGuard(private val credentials: CredentialRepository, private val objectMapper: ObjectMapper) : HandlerInterceptor {
    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        if (request.method !in WRITES) return true
        val tenantId = request.tenantId() ?: return true
        val sessionAdmin = request.adminEmail() ?: return true
        val current = credentials.adminEmail(tenantId) ?: return true
        if (sessionAdmin.trim().equals(current.trim(), ignoreCase = true)) return true
        response.status = HttpStatus.CONFLICT.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write(objectMapper.writeValueAsString(mapOf("reason" to SIGN_IN_AGAIN)))
        return false
    }

    companion object {
        const val SIGN_IN_AGAIN = "SIGN_IN_AGAIN"
        private val WRITES = setOf("POST", "PUT", "PATCH", "DELETE")
    }
}

@Configuration
class CurrentAdminWebConfig(private val guard: CurrentAdminGuard) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        // After the agent's off-switch (404 first), before the paid gate: a replaced admin is told to sign in, not to pay.
        registry.addInterceptor(guard).addPathPatterns("/api/**").excludePathPatterns("/api/v1/session/logout").order(Ordered.HIGHEST_PRECEDENCE + 1)
    }
}
