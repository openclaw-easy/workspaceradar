package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.DataTransferRecord
import com.licencereclaim.persistence.DataTransferRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

/** One account the files may go to. */
data class TransferRecipient(val seatId: UUID, val email: String)

/** What the transfer dialog needs for one leaver (data transfer spec §3.1). */
data class TransferOptions(
    /** Null: a transfer can be approved now. Otherwise why not, as one of the codes in [DataTransferService]'s companion. */
    val unavailable: String?,
    val recipients: List<TransferRecipient>,
    /** The Data Transfer scope is not yet granted: approving sends the admin to Google's consent first. */
    val needsGrant: Boolean,
    val paid: Boolean,
)

/** A leaver's transfer on the checklist: whether one can be approved now, and the newest one. */
data class LeaverTransferView(val offer: Boolean, val latest: TransferView?)

/** A transfer as the app shows it: its row, who it goes to, and the status said on the screen ([DataTransferRules.displayStatus]). */
data class TransferView(
    val record: DataTransferRecord, val recipientEmail: String?, val shown: DataTransferRules.TransferStatus, val proposal: Proposal?,
    /** The action's reason (a refusal's `HTTP_400`, a skip's reason), so the checklist can say why (ruling 1086); null before it ran. */
    val reason: String? = null,
    /** Ruling 1102 (R-1): not over, and its reads cannot run because the Data Transfer permission is not held. */
    val needsGrant: Boolean = false,
)

/**
 * Data transfer spec (2026-11-21) §3: the admin's side of a transfer. [options] says whether a suspended leaver's files can be
 * transferred now and to whom; [request] stores the admin's choice as an APPROVED `TRANSFER_DATA` proposal with its recipient,
 * under the tenant lock, and wakes the runner. Nothing here reaches Google: the [ActionExecutor] does, after its own fresh reads.
 * Every entry point answers the gate first ([FeatureGates.dataTransfer]); off, nothing is offered or stored.
 */
@Service
class DataTransferService(
    private val props: AgentProperties,
    private val gates: FeatureGates,
    private val jobs: ScanJobRepository,
    private val seats: SeatRepository,
    private val proposals: ProposalRepository,
    private val transfers: DataTransferRepository,
    private val actions: com.licencereclaim.persistence.ActionRepository,
    private val credentials: CredentialRepository,
    private val entitlement: Entitlement,
    private val runner: ActionRunner,
    private val decisions: ProposalDecisionService,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun enabled(tenant: Tenant): Boolean = gates.dataTransfer(tenant)

    /** Whether [seatId] is one of the tenant's seats. */
    fun isSeat(tenant: Tenant, seatId: UUID): Boolean = seats.find(tenant.id, seatId) != null

    /** Ruling 1101 (R-2): lapsed transfer approvals are expired where they are read, under the tenant lock. */
    private fun expireLapsed(tenant: Tenant) {
        jobs.inTenantLock(tenant.id) { proposals.expireLapsedTransfers(tenant.id, clock.instant()) }
    }

    /** Whether [v] still blocks another transfer of its leaver and holds the leaver's release (rulings 1088, 1100). */
    fun blocks(v: TransferView): Boolean =
        DataTransferRules.blocksAnother(v.shown, v.record.nextCheckAt, v.record.requestedAt ?: v.record.createdAt, clock.instant())

    /**
     * Ruling 1052: the recipients are every account the newest finished scan listed as neither suspended nor archived, but the
     * leaver; Radar suggests none (ruling 1051). Unavailable when the gate is off, no scan has finished, the leaver is not
     * suspended on it, or a transfer of theirs is not over.
     */
    fun options(tenant: Tenant, sourceSeatId: UUID): TransferOptions {
        val needsGrant = !OAuthScopes.hasDataTransfer(credentials.grantedScopes(tenant.id))
        val paid = entitlement.isPaid(tenant)
        fun none(code: String) = TransferOptions(code, emptyList(), needsGrant, paid)
        if (!gates.dataTransfer(tenant)) return none(UNAVAILABLE)
        val seat = seats.find(tenant.id, sourceSeatId) ?: return none(NOT_FOUND)
        expireLapsed(tenant)
        val job = jobs.latestFinished(tenant.id) ?: return none(NO_SCAN)
        if (transfers.suspendedOnScan(tenant.id, job.id, setOf(seat.id))[seat.id] != true) return none(NOT_A_LEAVER)
        if (transfers.unfinishedForSource(tenant.id, seat.id) != null) return none(IN_PROGRESS)
        val recipients = transfers.activeOnScan(tenant.id, job.id).filter { it.first != seat.id }.map { TransferRecipient(it.first, it.second) }
        return TransferOptions(null, recipients, needsGrant, paid)
    }

    /**
     * The approval (spec §3.2): the gates in approve's order (actions and the gate, a replaced admin, paid), then the newest scan
     * judged as the claim will judge it ([DataTransferRules.standing]), then one open transfer per leaver. The proposal and its
     * recipient row are stored together under the tenant lock; the run starts after they commit.
     */
    fun request(tenant: Tenant, sourceSeatId: UUID, recipientSeatId: UUID, includeCalendar: Boolean, by: String?): ApproveOutcome {
        val stored: ApproveOutcome = jobs.inTenantLock(tenant.id) {
            if (!props.actionsEnabled || !gates.dataTransfer(tenant)) return@inTenantLock ApproveOutcome.Refused(ProposalDecisionService.ACTIONS_UNAVAILABLE)
            if (decisions.isReplaced(tenant, by)) return@inTenantLock ApproveOutcome.Refused(ProposalDecisionService.SIGN_IN_AGAIN)
            if (!entitlement.isPaid(tenant)) return@inTenantLock ApproveOutcome.PaidFeature
            // Ruling 1101: a lapsed approval of this leaver no longer stands in the way (it is EXPIRED now, not at the next scan).
            proposals.expireLapsedTransfers(tenant.id, clock.instant())
            val source = seats.find(tenant.id, sourceSeatId) ?: return@inTenantLock ApproveOutcome.NotFound
            val recipient = seats.find(tenant.id, recipientSeatId) ?: return@inTenantLock ApproveOutcome.Refused(RECIPIENT_NOT_ELIGIBLE)
            if (recipient.id == source.id) return@inTenantLock ApproveOutcome.Refused(RECIPIENT_NOT_ELIGIBLE)
            val job = jobs.latestFinished(tenant.id) ?: return@inTenantLock ApproveOutcome.Refused(NO_SCAN)
            val onScan = transfers.suspendedOnScan(tenant.id, job.id, setOf(source.id, recipient.id))
            when (DataTransferRules.standing(onScan[source.id], onScan[recipient.id])) {
                DataTransferRules.SOURCE_NOT_SUSPENDED -> return@inTenantLock ApproveOutcome.Refused(NOT_A_LEAVER)
                DataTransferRules.RECIPIENT_NOT_ACTIVE -> return@inTenantLock ApproveOutcome.Refused(RECIPIENT_NOT_ELIGIBLE)
            }
            if (transfers.unfinishedForSource(tenant.id, source.id) != null) return@inTenantLock ApproveOutcome.Refused(IN_PROGRESS)
            val now = clock.instant()
            val candidate = ProposalCandidate(
                ProposalKind.TRANSFER_DATA, SubjectType.SEAT, source.id, null, emptyList(), null, null, null, Realisable.NONE,
                ProposalText.transfer(includeCalendar),
            )
            val id = proposals.insertApprovedTransfer(tenant.id, candidate, by, now, now.plus(DataTransferRules.APPROVAL_LIFETIME))
                ?: return@inTenantLock ApproveOutcome.Refused(IN_PROGRESS)
            transfers.insert(tenant.id, id, source.id, recipient.id, includeCalendar, now)
            ApproveOutcome.Approved(id, needsGrant = !OAuthScopes.hasDataTransfer(credentials.grantedScopes(tenant.id)))
        }
        if (stored is ApproveOutcome.Approved) runner.runSoon(tenant.id)
        return stored
    }

    /** Each transfer among [proposalIds], as the app shows it; none while the gate is off. */
    fun views(tenant: Tenant, proposalIds: Collection<UUID>): Map<UUID, TransferView> {
        if (!gates.dataTransfer(tenant) || proposalIds.isEmpty()) return emptyMap()
        return viewsOf(tenant, transfers.byProposals(tenant.id, proposalIds).values)
    }

    /** The newest transfer of each leaver among [seatIds]; none while the gate is off. */
    fun latestForSeats(tenant: Tenant, seatIds: Collection<UUID>): Map<UUID, TransferView> {
        if (!gates.dataTransfer(tenant) || seatIds.isEmpty()) return emptyMap()
        expireLapsed(tenant)
        return viewsOf(tenant, transfers.latestBySource(tenant.id, seatIds).values).values.associateBy { it.record.sourceSeatId }
    }

    /**
     * Data transfer spec §7.2: one suspended leaver's transfer on the checklist: whether one can be approved now (ruling 1088: none
     * stands in the way) and the newest one. Null while the gate is off.
     */
    fun leaverTransfer(tenant: Tenant, seatId: UUID): LeaverTransferView? {
        if (!gates.dataTransfer(tenant)) return null
        val last = latestForSeats(tenant, listOf(seatId))[seatId]
        return LeaverTransferView(last == null || !blocks(last), last)
    }

    /** Ruling 1100: seats among [seatIds] whose newest transfer was closed with no word from Google; none while the gate is off. */
    fun unresolvedSeats(tenant: Tenant, seatIds: Collection<UUID>): Set<UUID> =
        if (!gates.dataTransfer(tenant) || seatIds.isEmpty()) emptySet() else transfers.seatsUnresolved(tenant.id, seatIds)

    /** Ruling 1071: seats among [seatIds] whose transfer is not over, for the release warning; none while the gate is off. */
    fun unfinishedSeats(tenant: Tenant, seatIds: Collection<UUID>): Set<UUID> =
        if (!gates.dataTransfer(tenant)) emptySet() else transfers.seatsWithUnfinished(tenant.id, seatIds)

    private fun viewsOf(tenant: Tenant, rows: Collection<DataTransferRecord>): Map<UUID, TransferView> {
        if (rows.isEmpty()) return emptyMap()
        val emails = seats.emails(tenant.id)
        val byId = proposals.byIds(tenant.id, rows.map { it.proposalId }).associateBy { it.id }
        val latest = actions.latestForProposals(tenant.id, rows.map { it.proposalId })
        val scopeHeld = OAuthScopes.hasDataTransfer(credentials.grantedScopes(tenant.id))
        return rows.associate { r ->
            val p = byId[r.proposalId]
            val shown = DataTransferRules.displayStatus(r.status, p?.state, p?.holdReason)
            // Ruling 1101: an approval that lapsed before it ran says so.
            val reason = latest[r.proposalId]?.reason ?: if (p?.state == ProposalState.EXPIRED && r.actionId == null) LAPSED else null
            r.proposalId to TransferView(r, emails[r.recipientSeatId], shown, p, reason, needsGrant = !scopeHeld && !shown.final)
        }
    }

    companion object {
        const val UNAVAILABLE = "UNAVAILABLE"
        const val NOT_FOUND = "NOT_FOUND"
        const val NO_SCAN = "NO_SCAN"
        /** The leaver is not suspended on the newest scan (spec §3.1). */
        const val NOT_A_LEAVER = "NOT_A_LEAVER"
        /** A transfer of this leaver is waiting, asked for or under way (ruling 1055). */
        const val IN_PROGRESS = "IN_PROGRESS"
        /** The chosen account is not on the newest scan as an active one, or is the leaver. */
        const val RECIPIENT_NOT_ELIGIBLE = "RECIPIENT_NOT_ELIGIBLE"
        /** The approval lapsed before it reached Google (ruling 1101). */
        const val LAPSED = "LAPSED"
    }
}
