package com.licencereclaim.api

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.web.ServerProperties
import org.springframework.boot.web.server.Cookie.SameSite

/**
 * MockMvc hands every test a `MockHttpSession`, so no API test ever sees the real session
 * cookie's attributes. These are pinned here instead, because each one is load-bearing.
 */
class SessionCookieTest(@Autowired val server: ServerProperties) : PostgresTestBase() {

    private val cookie get() = server.servlet.session.cookie

    @Test
    fun `the session cookie is HttpOnly and Secure`() {
        assertThat(cookie.httpOnly).isTrue()
        assertThat(cookie.secure).isTrue()
    }

    /** Sessions are written to disk on a graceful stop and read back on start, so a deploy keeps
     *  admins signed in (SessionPersistenceTest runs the mechanism). */
    @Test
    fun `sessions persist across a restart`() {
        assertThat(server.servlet.session.isPersistent).isTrue()
    }

    /**
     * Lax, not Strict. The OAuth `state` lives in this session, and Google returns the admin to
     * `/oauth2/callback` with a top-level navigation that starts on accounts.google.com -- a
     * cross-site request, on which a browser never sends a Strict cookie. Under Strict every
     * callback arrived with no session and was refused as a forged state, so no admin could
     * ever connect. Lax still withholds the cookie from every cross-site POST, PUT and DELETE,
     * which is what protects the settings writes, scan starts and disconnect.
     */
    @Test
    fun `the session cookie is SameSite Lax, so it survives the redirect back from Google`() {
        assertThat(cookie.sameSite).isEqualTo(SameSite.LAX)
    }
}
