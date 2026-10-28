package com.licencereclaim.agent

import com.licencereclaim.digest.UnsubscribeTokens
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID

class AgentTokensTest {

    private val keyB64 = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
    private val tokens = AgentTokens(keyB64)
    private val tenant = UUID.randomUUID()

    @Test
    fun `a token verifies for the tenant and recipient it was issued for`() {
        val token = tokens.issue(tenant, "a@example.test")
        assertThat(tokens.tenantOf(token)).isEqualTo(tenant)
        assertThat(tokens.verify(token, tenant, "a@example.test")).isTrue()
    }

    @Test
    fun `an earlier recipient's link does not verify for a newer recipient`() {
        val token = tokens.issue(tenant, "old@example.test")
        assertThat(tokens.verify(token, tenant, "new@example.test")).isFalse()
    }

    @Test
    fun `a token moved to another tenant, re-signed with another key, or mangled does not verify`() {
        val token = tokens.issue(tenant, "a@example.test")
        val other = UUID.randomUUID()
        val moved = Base64.getUrlEncoder().withoutPadding().encodeToString(other.toString().toByteArray()) + "." + token.substringAfter('.')
        assertThat(tokens.verify(moved, other, "a@example.test")).isFalse()

        val otherKey = AgentTokens(Base64.getEncoder().encodeToString(ByteArray(32) { 7 }))
        assertThat(tokens.verify(otherKey.issue(tenant, "a@example.test"), tenant, "a@example.test")).isFalse()

        assertThat(tokens.verify(token.dropLast(2), tenant, "a@example.test")).isFalse()
        assertThat(tokens.verify("no-dot-at-all", tenant, "a@example.test")).isFalse()
        assertThat(tokens.verify("x.!!!", tenant, "a@example.test")).isFalse()
        assertThat(tokens.tenantOf("garbage")).isNull()
    }

    @Test
    fun `a key with surrounding whitespace works the same as the trimmed key`() {
        val token = tokens.issue(tenant, "admin@example.com")
        assertThat(AgentTokens("$keyB64\n").verify(token, tenant, "admin@example.com")).isTrue()
    }

    @Test
    fun `a digest token does not verify as an agent token, nor the other way round`() {
        val digest = UnsubscribeTokens(keyB64)
        assertThat(tokens.verify(digest.issue(tenant, "a@example.test"), tenant, "a@example.test")).isFalse()
        assertThat(digest.verify(tokens.issue(tenant, "a@example.test"), tenant, "a@example.test")).isFalse()
    }
}
