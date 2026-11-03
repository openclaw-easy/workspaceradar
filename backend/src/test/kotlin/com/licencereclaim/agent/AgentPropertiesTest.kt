package com.licencereclaim.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Base64

class AgentPropertiesTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32))

    @Test
    fun `off needs nothing`() {
        AgentProperties(enabled = false, actionsEnabled = false, from = "", appBaseUrl = "", linkKey = "", agentName = "").requireComplete()
    }

    @Test
    fun `on requires a sender, an https base url, a 32-byte key and a name`() {
        assertThatThrownBy { AgentProperties(true, false, "", "https://x", key, "Radar").requireComplete() }.hasMessageContaining("agent.from")
        assertThatThrownBy { AgentProperties(true, false, "a@x", "http://x", key, "Radar").requireComplete() }.hasMessageContaining("https")
        assertThatThrownBy { AgentProperties(true, false, "a@x", "https://x", "short", "Radar").requireComplete() }.hasMessageContaining("32 bytes")
        assertThatThrownBy { AgentProperties(true, false, "a@x", "https://x", key, " ").requireComplete() }.hasMessageContaining("agent.name")
        AgentProperties(true, false, "a@x", "https://x", key, "Radar").requireComplete()
    }

    @Test
    fun `actions cannot be on while the agent is off`() {
        assertThatThrownBy { AgentProperties(false, true, "", "", "", "").requireComplete() }.hasMessageContaining("agent.enabled")
        assertThat(AgentProperties(true, true, "a@x", "https://x", key, "Radar").actionsEnabled).isTrue()
    }

    @Test
    fun `a non-positive action sweep interval is refused`() {
        assertThatThrownBy {
            AgentProperties(false, false, "", "", "", "", actionSweepIntervalMs = 0).requireComplete()
        }.hasMessageContaining("agent.action-sweep-interval-ms")
    }

    @Test
    fun `suspensions stay off unless switched on, because the write scope is not verified yet`() {
        assertThat(AgentProperties(true, true, "a@x", "https://x", key, "Radar").suspensionsEnabled).isFalse()
    }
}
