package com.licencereclaim.api

import com.licencereclaim.analytics.TrafficSource
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.PendingConnects
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory
import org.springframework.boot.web.server.WebServer
import org.springframework.boot.web.servlet.ServletContextInitializer
import org.springframework.boot.web.servlet.server.Session
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Instant
import java.util.UUID

/**
 * A deploy used to sign every admin out: sessions lived only in the stopping container's memory
 * (2026-10-13). With `server.servlet.session.persistent` Tomcat writes them to the store directory
 * when it stops and reads them back when the next server starts (SessionCookieTest pins the
 * setting; docker-compose.yml puts the directory on the encrypted disk).
 *
 * This runs the real mechanism, an embedded Tomcat stopped and replaced by a new one on the same
 * directory, with every value the app keeps in a session, so a session attribute that cannot be
 * written or read back fails here rather than as a silent sign-out on deploy day.
 */
class SessionPersistenceTest {

    private val http: HttpClient = HttpClient.newHttpClient()
    private val tenant = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val signedInAt = Instant.parse("2026-10-13T20:00:00Z")

    /** Stores the app's session values on `?write`, and reports what it can read on every request. */
    private class SessionServlet(private val tenant: UUID, private val signedInAt: Instant) : HttpServlet() {
        override fun doGet(req: HttpServletRequest, resp: HttpServletResponse) {
            val session = req.getSession(req.getParameter("write") != null) ?: run { resp.writer.write("no-session"); return }
            if (req.getParameter("write") != null) {
                session.setAttribute(OAuthController.TENANT_ATTRIBUTE, tenant)
                session.setAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@example.test")
                session.setAttribute(OAuthController.SIGNED_IN_AT_ATTRIBUTE, signedInAt)
                session.setAttribute(
                    OAuthController.PENDING_CONNECTS_ATTRIBUTE,
                    PendingConnects().apply { add("state-1", "verifier-1", Instant.now()) },
                )
                session.setAttribute(OAuthController.FUNNEL_ATTRIBUTE, OAuthController.FunnelMark(TrafficSource.GOOGLE))
            }
            val pending = session.getAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE) as? PendingConnects
            resp.writer.write(
                listOf(
                    session.getAttribute(OAuthController.TENANT_ATTRIBUTE),
                    session.getAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE),
                    session.getAttribute(OAuthController.SIGNED_IN_AT_ATTRIBUTE),
                    pending?.states,
                    (session.getAttribute(OAuthController.FUNNEL_ATTRIBUTE) as? OAuthController.FunnelMark)?.source,
                ).joinToString("|"),
            )
        }
    }

    private fun server(storeDir: Path): WebServer =
        TomcatServletWebServerFactory(0).apply {
            session = Session().apply {
                isPersistent = true
                this.storeDir = storeDir.toFile()
            }
        }.getWebServer(
            ServletContextInitializer { ctx -> ctx.addServlet("session", SessionServlet(tenant, signedInAt)).addMapping("/") },
        ).also { it.start() }

    /** What the app's shutdown does: [WebServer.stop] only removes the connectors; destroy stops
     *  Tomcat itself, which is when the session manager writes the store. */
    private fun shutDown(server: WebServer) {
        server.stop()
        server.destroy()
    }

    private fun get(server: WebServer, query: String = "", cookie: String? = null): HttpResponse<String> =
        http.send(
            HttpRequest.newBuilder(URI("http://localhost:${server.port}/$query"))
                .apply { if (cookie != null) header("Cookie", cookie) }
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    @Test
    fun `a signed-in session survives the server being stopped and replaced`(@TempDir storeDir: Path) {
        val first = server(storeDir)
        val written = get(first, "?write")
        val cookie = written.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';')
        shutDown(first)

        val second = server(storeDir)
        try {
            val read = get(second, cookie = cookie).body()
            assertThat(read).isEqualTo("$tenant|admin@example.test|$signedInAt|[state-1]|GOOGLE")
            assertThat(written.body()).isEqualTo(read)
        } finally {
            shutDown(second)
        }
    }

    @Test
    fun `without the cookie the restored session is not handed to anyone else`(@TempDir storeDir: Path) {
        val first = server(storeDir)
        get(first, "?write")
        shutDown(first)

        val second = server(storeDir)
        try {
            assertThat(get(second).body()).isEqualTo("no-session")
        } finally {
            shutDown(second)
        }
    }
}
