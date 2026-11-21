package com.licencereclaim.config

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.auth.GrantFeature
import com.licencereclaim.persistence.Tenant
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * Settings audit spec (2026-11-20) §5, rulings 389 and 505: the one place that answers, per tenant, whether a feature that
 * needs a not-yet-verified Google scope may run. Every reader asks here, never the flags themselves (`ArchitectureTest` pins
 * it for suspensions), so none is missed. Off for a tenant, nothing for that feature is offered, granted, requested from
 * Google, proposed, approved or run, even when the scope is already held.
 *
 * - **Security reads** (`licencereclaim.security-reads.enabled`, default off): the settings, org-unit and admin-role reads,
 *   their grant and their findings. `licencereclaim.security-reads.preview-customer-ids` turns them on for the listed Google
 *   customer ids only (comma-separated, trimmed), so the owner's own domain can be filmed before Google verifies the scopes.
 * - **Drive sharing** (`licencereclaim.drive-sharing.enabled`, default off): the Drive log read and everything built on it.
 * - **Token log** (`licencereclaim.token-log.enabled`, default off): the token log read and its Security section.
 * - **Data transfer** (`licencereclaim.data-transfer.enabled`, default off, and only with approvals on): the leaver's Drive and
 *   calendar transfer, its grant and its status reads; `licencereclaim.data-transfer.preview-customer-ids` as for the security reads.
 * - **Suspensions** (`agent.suspensions-enabled`, default off, ruling 91): unchanged in meaning. The archive action and the
 *   write preview list of the spec are not built (ruling 513, ruling 515).
 */
@Component
class FeatureGates(
    private val agent: AgentProperties,
    @Value("\${licencereclaim.security-reads.enabled:false}") private val securityReadsEnabled: Boolean = false,
    @Value("\${licencereclaim.security-reads.preview-customer-ids:}") securityReadsPreviewCustomerIds: String = "",
    @Value("\${licencereclaim.drive-sharing.enabled:false}") private val driveSharingEnabled: Boolean = false,
    @Value("\${licencereclaim.token-log.enabled:false}") private val tokenLogEnabled: Boolean = false,
    @Value("\${licencereclaim.data-transfer.enabled:false}") private val dataTransferEnabled: Boolean = false,
    @Value("\${licencereclaim.data-transfer.preview-customer-ids:}") dataTransferPreviewCustomerIds: String = "",
) {
    /** The Google customer ids data transfers are previewed for while their flag is off (data transfer spec §6). */
    val dataTransferPreview: Set<String> = idSet(dataTransferPreviewCustomerIds)

    /**
     * Data transfer spec (2026-11-21) §6, ruling 1070: moving a suspended leaver's Drive (and calendar) to a colleague, the fourth
     * Google write. Only while approvals can run at all (`agent.actions-enabled`), and then for every tenant with
     * `licencereclaim.data-transfer.enabled`, or for the Google customer ids in `licencereclaim.data-transfer.preview-customer-ids`.
     * Off: nothing is offered, approved, granted, requested from Google, run or read back, even with the scope held.
     */
    fun dataTransfer(t: Tenant): Boolean = agent.actionsEnabled && (dataTransferEnabled || t.googleCustomerId in dataTransferPreview)

    /** N-9: whether data transfers can be on for any tenant at all; off, the transfer poll reads nothing, not even the database. */
    fun dataTransferAnywhere(): Boolean = agent.actionsEnabled && (dataTransferEnabled || dataTransferPreview.isNotEmpty())

    /** The Google customer ids the security reads are previewed for while the flag is off. */
    val securityReadsPreview: Set<String> = idSet(securityReadsPreviewCustomerIds)

    fun securityReads(t: Tenant): Boolean = securityReadsEnabled || t.googleCustomerId in securityReadsPreview

    /**
     * Drive sharing spec (2026-11-21) §7.2, ruling 676: the `drive` log read, its section, briefing part, Ask chip and finding. No
     * new scope is involved (the held audit scope); the switch exists because the edition answer is unknown until the live checks
     * and the read is the heaviest Radar makes. Off: no request, no row, no surface.
     */
    @Suppress("UNUSED_PARAMETER")
    fun driveSharing(t: Tenant): Boolean = driveSharingEnabled

    /**
     * Token log spec (2026-11-21) §6, ruling 817: the `token` log read and its Security section. No new scope (the held audit
     * scope); the switch exists because the live payload is unseen until the owner's checks. Off: no request, no row, no surface.
     */
    @Suppress("UNUSED_PARAMETER")
    fun tokenLog(t: Tenant): Boolean = tokenLogEnabled

    /**
     * Ruling 542 and spec 2026-11-21 §7.2: the finding kinds (and the reviews about them) a tenant does not see while their gate
     * is off. Neither resolved nor shown: every list, count, lookup and the briefing leave them out, in SQL for a paged list.
     */
    fun hiddenKinds(t: Tenant): Set<com.licencereclaim.agent.FindingKind> =
        com.licencereclaim.agent.SettingsVisibility.hiddenKinds(securityReads(t), driveSharing(t))

    /** Suspending and unsuspending (the only use of `admin.directory.user` today). */
    @Suppress("UNUSED_PARAMETER")
    fun suspensions(t: Tenant): Boolean = agent.suspensionsEnabled

    /**
     * Whether `/oauth2/grant` may ask Google for [feature]'s scopes for this tenant (ruling 509). The write scope only while
     * approvals can run and something uses it; the read scopes only while the security reads are on for the tenant.
     */
    fun grantEnabled(t: Tenant, feature: GrantFeature): Boolean = when (feature) {
        GrantFeature.DIRECTORY_WRITE -> agent.actionsEnabled && suspensions(t)
        GrantFeature.SECURITY_READ -> securityReads(t)
        GrantFeature.DATA_TRANSFER -> dataTransfer(t)
    }

    companion object {
        fun idSet(raw: String): Set<String> = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }
}
