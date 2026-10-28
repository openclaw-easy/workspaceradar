package com.licencereclaim

import jakarta.servlet.http.Cookie
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpSession
import org.springframework.session.Session
import org.springframework.session.SessionRepository
import org.springframework.test.web.servlet.request.RequestPostProcessor
import org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcConfigurer
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.support.WebApplicationContextUtils
import java.util.Base64

/**
 * Sessions live in Postgres (Spring Session), and Spring Session's filter replaces the request's
 * session with one from the store, so a `MockHttpSession` a test hands to MockMvc (`sessionAttr`,
 * `session = ...`) would otherwise be ignored and every signed-in request would be a 401.
 *
 * This keeps those tests meaning what they meant: a request that carries a `MockHttpSession` with
 * attributes gets a real stored session holding the same attributes, and its cookie. The request
 * still goes through the real filter chain and the real JDBC store.
 * It exists only for `signedIn`-style tests; the real cookie flow (create, read back, rotate on
 * sign-in, 12-hour timeout) is covered by SessionStoreTest.
 */
@Configuration(proxyBeanMethods = false)
class StoredSessionMockMvc {

    @Bean
    fun storedSessionCustomizer(): MockMvcBuilderCustomizer = MockMvcBuilderCustomizer { builder ->
        @Suppress("UNCHECKED_CAST")
        (builder as ConfigurableMockMvcBuilder<ConfigurableMockMvcBuilder<*>>).apply(object : MockMvcConfigurer {
            override fun beforeMockMvcCreated(b: ConfigurableMockMvcBuilder<*>, context: WebApplicationContext): RequestPostProcessor =
                RequestPostProcessor { request -> store(request, context) }
        })
    }

    private fun store(request: MockHttpServletRequest, context: WebApplicationContext): MockHttpServletRequest {
        val mock = request.getSession(false) as? MockHttpSession ?: return request
        val names = mock.attributeNames.toList()
        if (names.isEmpty() || request.cookies?.any { it.name == COOKIE } == true) return request
        @Suppress("UNCHECKED_CAST")
        val repository = WebApplicationContextUtils.getRequiredWebApplicationContext(request.servletContext)
            .getBean(SessionRepository::class.java) as SessionRepository<Session>
        val session = repository.createSession()
        names.forEach { session.setAttribute(it, mock.getAttribute(it)) }
        repository.save(session)
        request.setCookies(*(request.cookies ?: emptyArray()), Cookie(COOKIE, Base64.getEncoder().encodeToString(session.id.toByteArray())))
        return request
    }

    private companion object {
        const val COOKIE = "__Host-SESSION"
    }
}
