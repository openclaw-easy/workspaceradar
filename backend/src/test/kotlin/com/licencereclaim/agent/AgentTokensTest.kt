package com.licencereclaim.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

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
    fun `a token signed for another purpose with the same key does not verify`() {
        // The shape the change digest's links had, and step 3's approval links will share the key.
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(Base64.getDecoder().decode(keyB64), "HmacSHA256")) }
            .doFinal("unsubscribe|$tenant|a@example.test".toByteArray())
        val enc = Base64.getUrlEncoder().withoutPadding()
        val other = "${enc.encodeToString(tenant.toString().toByteArray())}.${enc.encodeToString(mac)}"
        assertThat(tokens.tenantOf(other)).isEqualTo(tenant)
        assertThat(tokens.verify(other, tenant, "a@example.test")).isFalse()
    }
}
