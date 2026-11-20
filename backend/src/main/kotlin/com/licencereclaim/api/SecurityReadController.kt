package com.licencereclaim.api

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKey
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.api.dto.MissingScopeDto
import com.licencereclaim.api.dto.RoleAssignmentDto
import com.licencereclaim.api.dto.RolesDto
import com.licencereclaim.api.dto.RolesState
import com.licencereclaim.api.dto.SettingCheckDto
import com.licencereclaim.api.dto.SettingRowDto
import com.licencereclaim.api.dto.SettingsAuditDto
import com.licencereclaim.api.dto.SettingsAuditState
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.SecurityReadRepository
import com.licencereclaim.persistence.SecurityReadStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.security.AssigneeKind
import com.licencereclaim.security.OrgUnitTree
import com.licencereclaim.security.RoleText
import com.licencereclaim.security.SettingsAudit
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.util.UUID

/**
 * Settings audit spec §1.7, §2, §4.1: the settings and the admin roles one scan read, for Security. Tenant-scoped like every
 * read: 401 without a session, 404 when the security reads are off for the tenant (Hidden, ruling 389) or the scan is another
 * tenant's, 409 on a FAILED scan. Without `jobId`, the latest finished scan. Stored rows only; nothing here calls Google.
 */
@RestController
class SecurityReadController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val gates: FeatureGates,
    private val credentials: CredentialRepository,
    private val securityReads: SecurityReadRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val proposals: ProposalRepository,
    private val agent: AgentProperties,
    private val billing: com.licencereclaim.billing.BillingService,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val name: String get() = agent.agentName.ifBlank { DEFAULT_NAME }

    @GetMapping("/api/v1/security/settings")
    fun settings(@RequestParam(required = false) jobId: UUID?, http: HttpServletRequest): ResponseEntity<SettingsAuditDto> {
        val (tenant, job) = when (val r = resolve(http, jobId)) {
            is Resolved.Ok -> r.tenant to r.job
            is Resolved.Status -> return ResponseEntity.status(r.code).build()
        }
        val granted = credentials.grantedScopes(tenant.id)
        val missing = missing(granted)
        val view = job?.let { securityReads.forScan(tenant.id, it.id) }
        val settings = view?.scan?.settings
        val state = when {
            settings == null || settings == SecurityReadStatus.NOT_GRANTED || settings == SecurityReadStatus.NOT_ENABLED ->
                if (!OAuthScopes.holds(granted, OAuthScopes.POLICIES_READ)) SettingsAuditState.OFFER else SettingsAuditState.WAITING
            settings == SecurityReadStatus.READ -> SettingsAuditState.READ
            settings == SecurityReadStatus.PARTIAL -> SettingsAuditState.PARTIAL
            settings == SecurityReadStatus.PERMISSION_DENIED -> SettingsAuditState.REFUSED
            // Review fix 3: "grant again" only when the org units were not granted; refused or failed reads say so instead.
            view.scan.orgUnits == SecurityReadStatus.NOT_GRANTED || view.scan.orgUnits == SecurityReadStatus.NOT_ENABLED ->
                if (OAuthScopes.holds(granted, OAuthScopes.ORG_UNITS_READ)) SettingsAuditState.WAITING else SettingsAuditState.NO_OU_ACCESS
            view.scan.orgUnits == SecurityReadStatus.PERMISSION_DENIED -> SettingsAuditState.REFUSED
            else -> SettingsAuditState.FAILED
        }
        val message = when (state) {
            SettingsAuditState.OFFER -> offer()
            // Copy 7 of the Batch 1 review: "the scan now running" only while one runs; a free tenant's next scan may be a while.
            SettingsAuditState.WAITING -> waiting(tenant, "settings")
            SettingsAuditState.READ, SettingsAuditState.PARTIAL -> null
            SettingsAuditState.REFUSED -> refused(credentials.adminEmail(tenant.id))
            SettingsAuditState.FAILED -> failed()
            SettingsAuditState.NO_OU_ACCESS -> noOrgUnits()
        }
        val checks = if (view != null && (state == SettingsAuditState.READ || state == SettingsAuditState.PARTIAL)) {
            val active = results.verdicts(tenant.id, job.id).filter { !it.suspended }.map { it.seatId }.toSet()
            val seatsByUnit = SettingsAudit.activeSeatsByUnit(view.orgUnits, seats.orgUnitPaths(tenant.id), active)
            val tree = OrgUnitTree(view.orgUnits)
            val openKeys = proposals.open(tenant.id, clock.instant(), clock.instant().atZone(tenant.timeZone).toLocalDate())
                .filter { it.kind == ProposalKind.REVIEW }.associateBy { it.key }
            PolicySettings.CHECKS.map { check ->
                val read = SettingsAudit.fullyRead(view.scan, check.id)
                val verdicts = if (read) view.verdicts.filter { it.check == check.id } else emptyList()
                val rows = verdicts.mapNotNull { v ->
                    val unit = tree.unit(v.orgUnitId) ?: return@mapNotNull null
                    val n = seatsByUnit[unit.id].orEmpty().size
                    if (n == 0) null
                    else SettingRowDto(unit.path, n, v.verdict, v.source, v.facts, v.exceptions, v.riskyExceptions, SettingsAudit.viaException(v), v.unknownReason)
                }.sortedBy { it.path }
                val kind = FindingKind.SETTING_CHECKS.entries.firstOrNull { it.value == check.id }?.key
                SettingCheckDto(
                    check.id, CHECK_NAMES.getValue(check.id), check.consoleUrl, read, if (read) null else UNREAD_CHECK, rows,
                    if (read) verdicts.size - rows.size else 0,
                    kind?.let { openKeys[ProposalKey.of(ProposalKind.REVIEW, null, null, it)]?.id },
                )
            }
        } else emptyList()
        val grant = (missing.isNotEmpty() || state == SettingsAuditState.NO_OU_ACCESS).takeIf { it }?.let { GRANT_URL }
        return ResponseEntity.ok(SettingsAuditDto(state, message, job?.id, job?.startedAt, checks, missing, grant))
    }

    @GetMapping("/api/v1/security/roles")
    fun roles(@RequestParam(required = false) jobId: UUID?, http: HttpServletRequest): ResponseEntity<RolesDto> {
        val (tenant, job) = when (val r = resolve(http, jobId)) {
            is Resolved.Ok -> r.tenant to r.job
            is Resolved.Status -> return ResponseEntity.status(r.code).build()
        }
        val granted = credentials.grantedScopes(tenant.id)
        val read = job?.let { securityReads.roles(tenant.id, it.id) }
        val status = read?.status
        val state = when (status) {
            null, SecurityReadStatus.NOT_GRANTED, SecurityReadStatus.NOT_ENABLED -> when {
                OAuthScopes.holds(granted, OAuthScopes.ROLES_READ) -> RolesState.WAITING
                // Ruling 564: a partial grant (another read scope held) names what is missing, never the six-settings offer.
                OAuthScopes.SECURITY_READ.any { OAuthScopes.holds(granted, it) } -> RolesState.NOT_ALLOWED
                else -> RolesState.OFFER
            }
            SecurityReadStatus.READ -> RolesState.READ
            SecurityReadStatus.PERMISSION_DENIED -> RolesState.REFUSED
            else -> RolesState.FAILED
        }
        val message = when (state) {
            RolesState.OFFER -> offer()
            RolesState.NOT_ALLOWED -> notAllowed(OAuthScopes.ROLES_READ)
            RolesState.WAITING -> waiting(tenant, "admin roles")
            RolesState.READ -> null
            RolesState.REFUSED -> rolesRefused()
            RolesState.FAILED -> rolesFailed()
        }
        val rows = if (state == RolesState.READ) read!!.rows else emptyList()
        val emails = if (rows.any { it.assigneeKind == AssigneeKind.SEAT }) seats.emails(tenant.id) else emptyMap()
        val assignments = rows.map { r ->
            RoleAssignmentDto(
                roleName = r.roleName,
                superAdmin = r.superAdminRole,
                assigneeKind = r.assigneeKind,
                assignee = when (r.assigneeKind) {
                    AssigneeKind.SEAT -> r.seatId?.let { emails[it] } ?: RoleText.UNMATCHED
                    AssigneeKind.GROUP -> RoleText.GROUP
                    AssigneeKind.UNMATCHED -> RoleText.UNMATCHED
                },
                seatId = r.seatId,
                scopePath = RoleText.scopePath(r, read!!.pathByUnit),
                conditional = r.conditional,
                expiresOn = r.expiresAt?.atZone(tenant.timeZone)?.toLocalDate(),
                description = RoleText.describe(r, read.pathByUnit, tenant.timeZone),
            )
        }.sortedWith(compareBy<RoleAssignmentDto> { if (it.superAdmin == true) 0 else 1 }.thenBy { it.roleName }.thenBy { it.assignee })
        val grant = (!OAuthScopes.holds(granted, OAuthScopes.ROLES_READ)).takeIf { it }?.let { GRANT_URL }
        return ResponseEntity.ok(RolesDto(state, message, job?.id, assignments, RoleText.groupCount(rows), grant))
    }

    private sealed interface Resolved {
        data class Ok(val tenant: Tenant, val job: ScanJob?) : Resolved
        data class Status(val code: Int) : Resolved
    }

    private fun resolve(http: HttpServletRequest, jobId: UUID?): Resolved {
        val tenantId = http.tenantId() ?: return Resolved.Status(401)
        val tenant = tenants.find(tenantId) ?: return Resolved.Status(401)
        // Hidden (spec §1.7): off for the tenant, the section does not exist, whatever is stored or granted.
        if (!gates.securityReads(tenant)) return Resolved.Status(404)
        val job = if (jobId == null) jobs.latestFinished(tenantId) else jobs.find(tenantId, jobId) ?: return Resolved.Status(404)
        if (job?.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        return Resolved.Ok(tenant, job)
    }

    private fun missing(granted: List<String>): List<MissingScopeDto> =
        OAuthScopes.SECURITY_READ.filter { !OAuthScopes.holds(granted, it) }.map { MissingScopeDto(it, notAllowed(it)) }

    private fun notAllowed(scope: String): String {
        val what = when (scope) {
            OAuthScopes.POLICIES_READ -> "settings"
            OAuthScopes.ORG_UNITS_READ -> "org units"
            else -> "admin roles"
        }
        return "$name was not allowed to see $what."
    }

    // ---- spec §1.7 and §4.1, verbatim ----
    private fun offer() =
        "$name can check six settings that decide how exposed your domain is: 2-step verification, automatic forwarding, mail apps " +
            "(IMAP and POP), third-party app access, Drive sharing and Marketplace apps. Google will ask you to let $name see your settings, " +
            "organisational units and admin roles. $name only reads them and changes nothing."
    /**
     * Ruling 541 (review fix 1): "the scan now running" only when that scan started after the scopes were stored, so its token
     * carries them; a scan begun before the grant reads them in the one it asks for when it finishes, which the free-scan rule
     * may refuse (ruling 538); otherwise the next scan.
     */
    private fun waiting(tenant: Tenant, what: String): String {
        val running = jobs.inFlight(tenant.id)
        return waitingSentence(name, what, running, credentials.updatedAt(tenant.id), running != null && followUpAllowed(tenant, running))
    }

    /** Whether the scan [running] asks for after it finishes would be started: a paid tenant, or a free one whose free scan this is not. */
    private fun followUpAllowed(tenant: Tenant, running: ScanJob): Boolean =
        billing.freeScanBlock(tenant) == null && (billing.isPaid(tenant) || running.trigger != com.licencereclaim.persistence.ScanTrigger.MANUAL)
    private fun refused(email: String?) =
        "Google refused to show $name your settings. Only a super administrator can read them: ${email ?: "the connected account"} may no longer be one. " +
            "Nothing is shown as fine."
    private fun failed() = "$name could not read your settings on this scan. That does not mean they are fine."
    private fun noOrgUnits() = "$name needs to see your organisational units to tell which setting applies where."
    /** Ruling 533: the roles' own states, in the settings' words. */
    private fun rolesRefused() = "Google refused to show $name your admin roles. Nothing is shown as complete."
    private fun rolesFailed() = "$name could not read your admin roles on this scan. That does not mean there are none."

    companion object {
        const val DEFAULT_NAME = "Radar"
        const val GRANT_URL = "/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity%23settings-audit"
        const val UNREAD_CHECK = "Could not read this setting on this scan."

        /**
         * Ruling 541: [running] the scan in flight, [storedAt] when the scopes were last stored, [followUp] whether the scan
         * that [running] asks for when it finishes would be started (the free-scan rule).
         */
        fun waitingSentence(name: String, what: String, running: ScanJob?, storedAt: java.time.Instant?, followUp: Boolean): String {
            val started = running?.startedAt
            return when {
                running == null -> "$name reads your $what on your next scan."
                started != null && storedAt != null && storedAt.isBefore(started) -> "$name reads your $what on the scan now running."
                followUp -> "$name reads your $what once this scan has finished."
                else -> "$name reads your $what on your next scan."
            }
        }

        /** Spec §4.1's names for the six checks. */
        val CHECK_NAMES: Map<SettingCheckId, String> = mapOf(
            SettingCheckId.TWO_SV to "2-step verification",
            SettingCheckId.AUTO_FORWARDING to "Automatic forwarding",
            SettingCheckId.MAIL_APPS to "Mail apps (IMAP and POP)",
            SettingCheckId.THIRD_PARTY_APPS to "Third-party app access",
            SettingCheckId.DRIVE_SHARING to "Drive sharing",
            SettingCheckId.MARKETPLACE to "Marketplace apps",
        )
    }
}
