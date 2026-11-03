package com.licencereclaim.agent

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.util.Base64

/**
 * `agent.*` settings (spec §9). Off by default: nothing is produced, scheduled, queued or served.
 * On, the sender, base URL, link key and persona are required at startup.
 */
@Component
class AgentProperties(
    @Value("\${agent.enabled:false}") val enabled: Boolean,
    /** Step 2: approvals execute; off, approve is refused and no runner sweeps. */
    @Value("\${agent.actions-enabled:false}") val actionsEnabled: Boolean,
    /** The verified SES sender, e.g. `radar@<product domain>`. */
    @Value("\${agent.from:}") val from: String,
    @Value("\${agent.app-base-url:}") val appBaseUrl: String,
    /** Base64 HMAC key for unsubscribe links (and, from step 3, approval links). */
    @Value("\${agent.link-key:}") val linkKey: String,
    /** The persona's display name; the owner chooses it (spec §3.3). */
    @Value("\${agent.name:}") val agentName: String,
    /** How often [RoutineScheduler] looks for due routines; its `@Scheduled` reads the same key. */
    @Value("\${agent.sweep-interval-ms:900000}") val sweepIntervalMs: Long = 900_000,
    /** How often the action runner looks for approved proposals to execute. */
    @Value("\${agent.action-sweep-interval-ms:60000}") val actionSweepIntervalMs: Long = 60_000,
    /**
     * Suspending and unsuspending users, the only use of the write scope `admin.directory.user`.
     * Off until Google has verified that scope (docs/OAUTH-VERIFICATION.md): off, nothing proposes,
     * approves or runs a suspension, and the app never asks Google for the scope.
     */
    @Value("\${agent.suspensions-enabled:false}") val suspensionsEnabled: Boolean = false,
) {
    init { requireComplete() }

    fun requireComplete() {
        require(enabled || !actionsEnabled) { "agent.actions-enabled=true requires agent.enabled=true" }
        require(sweepIntervalMs > 0) { "agent.sweep-interval-ms must be positive" }
        require(actionSweepIntervalMs > 0) { "agent.action-sweep-interval-ms must be positive" }
        if (!enabled) return
        require(from.isNotBlank()) { "agent.enabled=true requires agent.from" }
        require(appBaseUrl.startsWith("https://")) { "agent.enabled=true requires an https agent.app-base-url" }
        val keyBytes = runCatching { Base64.getDecoder().decode(linkKey.trim()) }.getOrNull()
        require(keyBytes != null && keyBytes.size >= 32) { "agent.link-key must be base64 of at least 32 bytes" }
        require(agentName.isNotBlank()) { "agent.enabled=true requires agent.name" }
    }
}
