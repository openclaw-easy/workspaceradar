package com.licencereclaim.api

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKey
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.api.dto.GroupDto
import com.licencereclaim.api.dto.GroupsAuditDto
import com.licencereclaim.api.dto.GroupsAuditState
import com.licencereclaim.api.dto.MissingScopeDto
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.groups.GroupsAuditor
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.GroupsAuditRepository
import com.licencereclaim.persistence.GroupsReadStatus
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.util.UUID

/**
 * Groups audit spec §5.1: the groups one scan read, for Security. Tenant-scoped like every read: 401 without a session, 404 when the
 * groups audit is off for the tenant (the section does not exist) or the scan is another tenant's, 409 on a FAILED scan. Without
 * `jobId`, the latest finished scan. Stored rows only; nothing here calls Google.
 */
@RestController
class GroupsAuditController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val gates: FeatureGates,
    private val credentials: CredentialRepository,
    private val repo: GroupsAuditRepository,
    private val seats: SeatRepository,
    private val proposals: ProposalRepository,
    private val agent: AgentProperties,
    private val billing: com.licencereclaim.billing.BillingService,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val name: String get() = agent.agentName.ifBlank { SecurityReadController.DEFAULT_NAME }

    @GetMapping("/api/v1/security/groups")
    fun groups(@RequestParam(required = false) jobId: UUID?, http: HttpServletRequest): ResponseEntity<GroupsAuditDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        if (!gates.groupsAudit(tenant)) return ResponseEntity.status(404).build()
        val job = if (jobId == null) jobs.latestFinished(tenantId) else jobs.find(tenantId, jobId) ?: return ResponseEntity.status(404).build()
        if (job?.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val granted = credentials.grantedScopes(tenant.id)
        val missing = OAuthScopes.GROUPS_READ.filter { !OAuthScopes.holds(granted, it) }.map { MissingScopeDto(it, notAllowed(it)) }
        val holdsGroups = OAuthScopes.holds(granted, OAuthScopes.GROUPS_DIRECTORY_READ)
        val finished = job != null && (job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL)
        val scan = if (finished) repo.scan(tenant.id, job!!.id) else null
        val state = when (scan?.listStatus) {
            null, GroupsReadStatus.NOT_GRANTED -> if (holdsGroups) GroupsAuditState.WAITING else GroupsAuditState.OFFER
            // Fix wave I-1 (ruling 977): READ only when every part was read; settings not allowed is PARTIAL, never "all clear".
            GroupsReadStatus.READ -> if (scan.everyGroupExamined && scan.membersStatus == GroupsReadStatus.READ &&
                scan.settingsStatus == GroupsReadStatus.READ) GroupsAuditState.READ else GroupsAuditState.PARTIAL
            GroupsReadStatus.PARTIAL -> GroupsAuditState.PARTIAL
            GroupsReadStatus.PERMISSION_DENIED -> GroupsAuditState.REFUSED
            GroupsReadStatus.NOT_ENABLED, GroupsReadStatus.FAILED -> GroupsAuditState.FAILED
        }
        val message = when (state) {
            GroupsAuditState.OFFER -> offer()
            GroupsAuditState.WAITING -> waiting(tenant)
            GroupsAuditState.REFUSED -> "Google refused to show $name your groups. Only an administrator who can see groups can read them. Nothing is shown as fine."
            GroupsAuditState.FAILED -> "$name could not read your groups on this scan. That does not mean they are fine."
            GroupsAuditState.READ, GroupsAuditState.PARTIAL -> null
        }
        val grant = missing.isNotEmpty().takeIf { it }?.let { GRANT_URL }
        if (state != GroupsAuditState.READ && state != GroupsAuditState.PARTIAL) {
            return ResponseEntity.ok(GroupsAuditDto(state, message, job?.id, job?.startedAt, missingScopes = missing, grantUrl = grant))
        }
        val rows = repo.groups(tenant.id, job!!.id)
        val emails = if (rows.any { it.leaverSeatIds.isNotEmpty() }) seats.emails(tenant.id) else emptyMap()
        val dtos = rows.map { r ->
            GroupDto(
                email = r.email, name = r.name, directMembers = r.directMembers, settingsRead = r.settingsRead,
                whoCanJoin = r.whoCanJoin, whoCanViewGroup = r.whoCanViewGroup, whoCanPost = r.whoCanPost, allowExternal = r.allowExternal,
                openToInternet = GroupsAuditor.openToInternet(r), anyoneCanPost = GroupsAuditor.anyoneCanPost(r),
                membersRead = r.membersRead, membersSeen = r.membersSeen, owners = r.owners,
                noOwner = GroupsAuditor.noOwner(r), ownedByLeavers = GroupsAuditor.ownedByLeavers(r),
                outsideMembers = r.outsideMembers, outsideDomains = r.outsideDomains, moreOutsideDomains = r.moreOutsideDomains,
                leavers = r.leaverSeatIds.mapNotNull { emails[it] }.sorted(),
            )
        }.sortedWith(compareBy<GroupDto> { attention(it) }.thenBy { it.email })
        val open = proposals.open(tenant.id, clock.instant(), clock.instant().atZone(tenant.timeZone).toLocalDate())
            .filter { it.kind == ProposalKind.REVIEW }.associateBy { it.key }
        val reviews = FindingKind.GROUPS_KINDS.mapNotNull { k -> open[ProposalKey.of(ProposalKind.REVIEW, null, null, k)]?.let { k.name to it.id } }.toMap()
        return ResponseEntity.ok(
            GroupsAuditDto(
                state, null, job.id, job.startedAt, scan!!.groupsListed, scan.listComplete, scan.groupsExamined, scan.settingsStatus,
                scan.membersStatus, scan.settingsRead, scan.membersRead, dtos, reviews, missing, grant,
            ),
        )
    }

    /** Problems first: open to the internet, owned only by suspended or archived accounts, outside members, such accounts in it, no owner, anyone can post. */
    private fun attention(g: GroupDto): Int = when {
        g.openToInternet -> 0
        g.ownedByLeavers -> 1
        g.outsideMembers > 0 -> 2
        g.leavers.isNotEmpty() -> 3
        g.noOwner -> 4
        g.anyoneCanPost -> 5
        else -> 6
    }

    private fun notAllowed(scope: String): String = when (scope) {
        OAuthScopes.GROUPS_SETTINGS -> "$name was not allowed to see your groups' settings, so it cannot tell which groups are open to the internet."
        else -> "$name was not allowed to see your groups and their members."
    }

    /** Spec §5.3, verbatim: the offer, with Google's wording for the settings permission answered before the admin reaches it. */
    private fun offer() =
        "$name can check your groups: which ones anyone on the internet can join or read, which have members outside your domain, " +
            "and which are owned only by suspended or archived accounts. Google will ask you to let $name see your groups, their members and " +
            "their settings. Google calls the settings permission \"view and manage\", because it has no read-only version. " +
            "$name only reads them and changes nothing."

    private fun waiting(tenant: Tenant): String {
        val running = jobs.inFlight(tenant.id)
        return SecurityReadController.waitingSentence(name, "groups", running, credentials.updatedAt(tenant.id), running != null && followUpAllowed(tenant, running))
    }

    private fun followUpAllowed(tenant: Tenant, running: ScanJob): Boolean =
        billing.freeScanBlock(tenant) == null && (billing.isPaid(tenant) || running.trigger != com.licencereclaim.persistence.ScanTrigger.MANUAL)

    companion object {
        /** Back to Security, marked, so the settings section (whose grant is another) does not take the notice (spec §5.3). */
        const val GRANT_URL = "/oauth2/grant?feature=GROUPS_READ&return=%2Fsecurity%3Fgrant%3DGROUPS_READ%23groups"
    }
}
