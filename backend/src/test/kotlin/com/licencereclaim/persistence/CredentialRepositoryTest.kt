package com.licencereclaim.persistence

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient

class CredentialRepositoryTest(
    @Autowired val credentials: CredentialRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private val token = "1//0eXaMpLe-refresh-token-value"

    @Test
    fun `round trips a refresh token`() {
        val tenant = tenants.create("C-round", "round.test")
        credentials.save(tenant.id, "admin@round.test", token, listOf("scope-a"))
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo(token)
    }

    @Test
    fun `the stored bytes are not the plaintext token`() {
        val tenant = tenants.create("C-bytes", "bytes.test")
        credentials.save(tenant.id, "admin@bytes.test", token, listOf("scope-a"))
        val stored = jdbc.sql("select refresh_token_encrypted from oauth_credential where tenant_id = ?")
            .param(tenant.id).query(ByteArray::class.java).single()
        assertThat(String(stored, Charsets.ISO_8859_1)).doesNotContain(token)
    }

    @Test
    fun `re-consent replaces the token rather than creating a second row`() {
        val tenant = tenants.create("C-again", "again.test")
        credentials.save(tenant.id, "admin@again.test", token, listOf("scope-a"))
        credentials.save(tenant.id, "admin@again.test", "1//second-token", listOf("scope-a", "scope-b"))
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//second-token")
        val rows = jdbc.sql("select count(*) from oauth_credential where tenant_id = ?")
            .param(tenant.id).query(Int::class.java).single()
        assertThat(rows).isEqualTo(1)
    }

    @Test
    fun `no refresh token reaches a log line`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        // Item 6 of the batch-2 fix wave: logback's default root level is INFO, which the
        // appender never sees past -- a log.debug/trace call carrying the refresh token would
        // pass this guard silently. Forcing TRACE for the duration of the test (restored
        // below) means the guard actually observes every level a log statement could use.
        val originalLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)
        try {
            val tenant = tenants.create("C-log", "log.test")
            credentials.save(tenant.id, "admin@log.test", token, listOf("scope-a"))
            credentials.refreshToken(tenant.id)
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }
        assertThat(appender.list.map { it.formattedMessage + it.throwableProxy?.message.orEmpty() })
            .noneMatch { it.contains(token) }
    }

    @Test
    fun `adminEmail round trips and is null for a tenant with no credential`() {
        val tenant = tenants.create("C-admin-email", "admin-email.test")
        assertThat(credentials.adminEmail(tenant.id)).isNull()
        credentials.save(tenant.id, "admin@admin-email.test", token, listOf("scope-a"))
        assertThat(credentials.adminEmail(tenant.id)).isEqualTo("admin@admin-email.test")
    }
}
