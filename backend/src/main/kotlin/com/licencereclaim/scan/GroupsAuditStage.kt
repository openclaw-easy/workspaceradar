package com.licencereclaim.scan

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.drive.DriveAggregator
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.GroupsRead
import com.licencereclaim.groups.GroupSeat
import com.licencereclaim.groups.GroupsAuditor
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.GroupsAuditRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.temporal.ChronoUnit

/**
 * Groups audit spec (2026-11-21) §2, §6: the groups read, after the token log and before the Drive read, isolated like every
 * optional stage ([ScanOrchestrator] calls it in its own try/catch), so it never fails a scan. It reads the roster and writes only
 * its two tables: never a verdict, a savings line or a price, and nothing in dormancy, pricing or the totals reads what it stores
 * (Rules 2 and 3).
 *
 * Off for the tenant ([FeatureGates.groupsAudit]), the stage asks Google nothing and stores nothing (ruling 950). Without the group
 * scope on this scan's token nothing is asked and the row says NOT_GRANTED; without the settings scope the settings are not asked.
 * Its one log line holds states, counts and codes: never an address, a domain or a group name.
 */
@Component
class GroupsAuditStage(
    private val repo: GroupsAuditRepository,
    private val gates: FeatureGates,
    private val credentials: CredentialRepository,
    private val clock: Clock = Clock.systemUTC(),
    /** Ruling 994: the open groups findings, so a group they name that the complete list no longer has is recorded as absent. */
    private val findings: com.licencereclaim.persistence.FindingRepository? = null,
) {
    fun enabled(tenant: Tenant): Boolean = gates.groupsAudit(tenant)

    /** The scopes this scan's token can carry, read before its first request (as the security reads, ruling 538); null with the gate off. */
    fun scopesAtStart(tenant: Tenant): List<String>? = if (enabled(tenant)) credentials.grantedScopes(tenant.id) else null

    /** Whether a groups scope was granted after [atStart]: this scan could not use it, so one more scan should. */
    fun grantedSince(tenant: Tenant, atStart: Collection<String>): Boolean {
        if (!enabled(tenant)) return false
        val now = credentials.grantedScopes(tenant.id)
        return OAuthScopes.GROUPS_READ.any { OAuthScopes.holds(now, it) && !OAuthScopes.holds(atStart, it) }
    }

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, roster: Roster, granted: Collection<String> = credentials.grantedScopes(tenant.id)) {
        if (!enabled(tenant)) return
        val groupsGranted = OAuthScopes.holds(granted, OAuthScopes.GROUPS_DIRECTORY_READ)
        val settingsGranted = OAuthScopes.holds(granted, OAuthScopes.GROUPS_SETTINGS)
        val listing = if (groupsGranted) client.getGroupsAudit(GroupsRead.BUDGET, settingsGranted) else null
        val seats = roster.users.associate { it.id to GroupSeat(ReclamationCalculator.seatIdFor(tenant.id, it.id), it.suspended || it.archived) }
        val own = DriveAggregator.ownDomains(tenant.primaryDomain, roster.users.map { it.primaryEmail })
        val (reduced, rows) = GroupsAuditor.reduce(listing, seats, own, groupsGranted, settingsGranted, clock.instant().truncatedTo(ChronoUnit.SECONDS))
        // Ruling 994: only a list that ended can say a group is gone; the names compared are the findings' own, never a member's.
        val absent = if (listing != null && listing.fetched && listing.listComplete && findings != null) {
            com.licencereclaim.agent.FindingKind.GROUPS_KINDS.flatMap { k -> findings.openOfKind(tenant.id, k) }
                .flatMap(com.licencereclaim.groups.GroupsFindings::named).toSet() - listing.listedEmails
        } else emptySet()
        val scan = reduced.copy(absentGroups = absent)
        repo.save(tenant.id, job.id, scan, rows)
        log.info(
            "groups audit for scan {} tenant {}: list={} settings={} members={} listed={} complete={} examined={} settingsRead={} membersRead={} partial={} reason={} open={} outside={} leaverOwned={}",
            job.id, tenant.id, scan.listStatus, scan.settingsStatus, scan.membersStatus, scan.groupsListed, scan.listComplete, scan.groupsExamined,
            scan.settingsRead, scan.membersRead, scan.membersPartial, scan.reason,
            rows.count(GroupsAuditor::openToInternet), rows.count { it.outsideMembers > 0 }, rows.count(GroupsAuditor::ownedByLeavers),
        )
    }

    /** The stage threw: every part unknown on this scan, never "no group open". Nothing with the gate off. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, granted: Collection<String>?) {
        if (!enabled(tenant)) return
        val settings = granted?.let { OAuthScopes.holds(it, OAuthScopes.GROUPS_SETTINGS) } ?: true
        repo.save(tenant.id, job.id, GroupsAuditor.failed(clock.instant().truncatedTo(ChronoUnit.SECONDS), settings, STAGE_ERROR), emptyList())
    }

    companion object {
        private val log = LoggerFactory.getLogger(GroupsAuditStage::class.java)
        const val STAGE_ERROR = "GROUPS_AUDIT_STAGE_ERROR"
    }
}
