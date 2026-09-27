package com.licencereclaim.config

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class SecurityConfigTest {

    @Test
    fun `retired keys are read as id colon base64, comma-separated, and none is the default`() {
        val config = SecurityConfig()
        assertThat(config.parseRetiredKeys("")).isEmpty()
        assertThat(config.parseRetiredKeys(" 1:AAA= , 2:BB/+== ")).isEqualTo(mapOf(1 to "AAA=", 2 to "BB/+=="))
    }

    @Test
    fun `a retired key without an id is a startup failure, not a silently dropped key`() {
        assertThatThrownBy { SecurityConfig().parseRetiredKeys("AAA=") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}

/** B17: a deploy missing its database or redirect settings must fail at startup, not quietly
 *  connect as postgres/postgres or send Google a localhost redirect. */
class ProductionConfigTest {

    private val yml = checkNotNull(javaClass.getResource("/application.yml")).readText()

    @Test
    fun `the production config has no default for the database credentials or the OAuth redirect`() {
        listOf("DB_URL", "DB_USER", "DB_PASSWORD", "GOOGLE_REDIRECT_URI").forEach { name ->
            assertThat(yml).describedAs(name).contains("\${$name}").doesNotContain("\${$name:")
        }
    }

    @Test
    fun `the local defaults live in the dev profile`() {
        val dev = checkNotNull(javaClass.getResource("/application-dev.yml")).readText()
        assertThat(dev).contains("jdbc:postgresql://localhost").contains("http://localhost:8080/oauth2/callback")
    }
}
