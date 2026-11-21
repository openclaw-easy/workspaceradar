package com.licencereclaim.persistence

import com.licencereclaim.agent.ActionRules
import com.licencereclaim.agent.CreatedVia
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.Proposal
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalRules
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.Schedule
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** `agent_proposal` (spec §2.2). One PROPOSED/APPROVED row per key; a decision is made once, from PROPOSED, and only [withdrawApproval] or [returnApprovalsOfReplacedAdmin] take back an approval. */
@Repository
class ProposalRepository(private val jdbc: JdbcClient) {

    /** Inserts each candidate unless its key is already open; returns the ids actually inserted. */
    @Transactional
    fun insertAll(
        tenantId: UUID, candidates: List<ProposalCandidate>, now: Instant, expiresAt: Instant, createdVia: CreatedVia = CreatedVia.RULES,
    ): List<UUID> =
        candidates.mapNotNull { c ->
            jdbc.sql(
                """insert into agent_proposal (id, tenant_id, kind, subject_type, subject_id, sku_id, proposal_key, finding_ids, monthly_minor,
                                               currency, provenance, realisable, explanation, review_url, created_at, expires_at, created_via)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                   on conflict (tenant_id, proposal_key) where state in ('PROPOSED', 'APPROVED') do nothing
                   returning id""",
            ).params(
                UUID.randomUUID(), tenantId, c.kind.name, c.subjectType.name, c.subjectId, c.skuId, c.key, c.findingIds.toTypedArray(), c.monthlyMinor,
                c.currency?.name, c.provenance?.name, c.realisable.name, c.explanation, c.reviewUrl, Timestamp.from(now), Timestamp.from(expiresAt),
                createdVia.name,
            ).query { rs, _ -> rs.getObject("id", UUID::class.java) }.optional().orElse(null)
        }

    /** PROPOSED, not expired at [now], not snoozed past [today]; biggest figure first. */
    fun open(tenantId: UUID, now: Instant, today: LocalDate): List<Proposal> =
        jdbc.sql(
            """$SELECT where tenant_id = ? and state = 'PROPOSED' and expires_at > ? and (snoozed_until is null or snoozed_until <= ?)
               order by monthly_minor desc nulls last, created_at, id""",
        ).params(tenantId, Timestamp.from(now), today).query { rs, _ -> map(rs) }.list()

    /**
     * One page of the tenant's proposals in [state], for the app. PROPOSED means what [open] means
     * (actionable now: not expired, not snoozed), in the same order; any other state is newest
     * decision first. [page] is zero-based. A REVIEW about one of [hiddenAbout] (its key's fourth part,
     * [com.licencereclaim.agent.ProposalKey.about]) is left out here, before the limit, so a page is as
     * full as the rows allow: Approve all reads a short page as "these are all" (ruling 542). A data transfer is never listed
     * here (ruling 1073): it is decided in its own dialog and followed on the leaver checklist and under Activity's actions.
     */
    fun page(tenantId: UUID, state: ProposalState, now: Instant, today: LocalDate, page: Int, size: Int, hiddenAbout: Set<FindingKind> = emptySet()): List<Proposal> {
        val hidden = hiddenAbout.map { it.name }.toTypedArray()
        return if (state == ProposalState.PROPOSED) {
            jdbc.sql(
                """$SELECT where tenant_id = ? and state = 'PROPOSED' and expires_at > ? and (snoozed_until is null or snoozed_until <= ?)
                     and not (split_part(proposal_key, '|', 4) = any(?::text[])) and kind <> 'TRANSFER_DATA'
                   order by monthly_minor desc nulls last, created_at, id limit ? offset ?""",
            ).params(tenantId, Timestamp.from(now), today, hidden, size, page.toLong() * size).query { rs, _ -> map(rs) }.list()
        } else {
            jdbc.sql(
                """$SELECT where tenant_id = ? and state = ? and not (split_part(proposal_key, '|', 4) = any(?::text[])) and kind <> 'TRANSFER_DATA'
                   order by coalesce(decided_at, created_at) desc, id limit ? offset ?""",
            ).params(tenantId, state.name, hidden, size, page.toLong() * size).query { rs, _ -> map(rs) }.list()
        }
    }

    /** PROPOSED and APPROVED rows about [seatId], whatever their expiry or snooze. */
    fun openForSeat(tenantId: UUID, seatId: UUID): List<Proposal> =
        jdbc.sql("$SELECT where tenant_id = ? and subject_id = ? and state in ('PROPOSED', 'APPROVED') order by created_at, id")
            .params(tenantId, seatId).query { rs, _ -> map(rs) }.list()

    /** PROPOSED and APPROVED rows about any of [seatIds], whatever their expiry or snooze. */
    fun openForSeats(tenantId: UUID, seatIds: Set<UUID>): List<Proposal> =
        if (seatIds.isEmpty()) emptyList()
        else jdbc.sql("$SELECT where tenant_id = ? and subject_id = any(?) and state in ('PROPOSED', 'APPROVED') order by created_at, id")
            .params(tenantId, seatIds.toTypedArray()).query { rs, _ -> map(rs) }.list()

    /** PROPOSED and APPROVED rows resting on any of [findingIds], whatever their expiry or snooze. */
    fun openRestingOn(tenantId: UUID, findingIds: Set<UUID>): List<Proposal> =
        if (findingIds.isEmpty()) emptyList()
        else jdbc.sql("$SELECT where tenant_id = ? and finding_ids && ? and state in ('PROPOSED', 'APPROVED') order by created_at, id")
            .params(tenantId, findingIds.toTypedArray()).query { rs, _ -> map(rs) }.list()

    fun openKeys(tenantId: UUID): Set<String> =
        jdbc.sql("select proposal_key from agent_proposal where tenant_id = ? and state in ('PROPOSED', 'APPROVED')").param(tenantId)
            .query { rs, _ -> rs.getString("proposal_key") }.list().toSet()

    fun declinedKeysSince(tenantId: UUID, since: Instant): Set<String> =
        jdbc.sql("select proposal_key from agent_proposal where tenant_id = ? and state = 'DECLINED' and decided_at >= ?").params(tenantId, Timestamp.from(since))
            .query { rs, _ -> rs.getString("proposal_key") }.list().toSet()

    /**
     * Spec 2026-11-19 (admin log) §4.1: every REVIEW key the tenant has had since [since], in any state, with the findings its
     * rows rested on, so a review is "raised" once per finding, not once per key.
     */
    fun reviewFindingIdsSince(tenantId: UUID, since: Instant): Map<String, Set<UUID>> =
        jdbc.sql("select proposal_key, finding_ids from agent_proposal where tenant_id = ? and kind = 'REVIEW' and created_at >= ?")
            .params(tenantId, Timestamp.from(since))
            .query { rs, _ -> rs.getString("proposal_key") to (rs.getArray("finding_ids").array as Array<*>).map { it as UUID } }.list()
            .groupBy({ it.first }, { it.second }).mapValues { (_, ids) -> ids.flatten().toSet() }

    /** Withdraws the PROPOSED rows of [keys] (a review whose premise a scan has seen go). */
    fun skipProposedByKeys(tenantId: UUID, keys: Set<String>, now: Instant): Int =
        if (keys.isEmpty()) 0
        else jdbc.sql("update agent_proposal set state = 'SKIPPED_CHANGED', decided_at = ? where tenant_id = ? and state = 'PROPOSED' and proposal_key = any(?)")
            .params(Timestamp.from(now), tenantId, keys.toTypedArray()).update()

    /** Ruling 226: an open proposal's words, refreshed from the current facts; nothing else about it changes. Returns the rows rewritten. */
    fun rewriteOpenExplanations(tenantId: UUID, textByKey: Map<String, String>): Int =
        textByKey.entries.sumOf { (key, text) ->
            jdbc.sql("update agent_proposal set explanation = ? where tenant_id = ? and proposal_key = ? and state = 'PROPOSED' and explanation <> ?")
                .params(text, tenantId, key, text).update()
        }

    /** Ruling 482: an open review's words and link, refreshed from the current facts; nothing else about it changes. Returns the rows rewritten. */
    fun rewriteOpenReviews(tenantId: UUID, byKey: Map<String, Pair<String, String?>>): Int =
        byKey.entries.sumOf { (key, v) ->
            val (text, url) = v
            jdbc.sql(
                """update agent_proposal set explanation = ?, review_url = ? where tenant_id = ? and proposal_key = ? and state = 'PROPOSED'
                   and (explanation <> ? or review_url is distinct from ?)""",
            ).params(text, url, tenantId, key, text, url).update()
        }

    fun find(tenantId: UUID, id: UUID): Proposal? =
        jdbc.sql("$SELECT where tenant_id = ? and id = ?").params(tenantId, id).query { rs, _ -> map(rs) }.optional().orElse(null)

    fun byIds(tenantId: UUID, ids: List<UUID>): List<Proposal> =
        if (ids.isEmpty()) emptyList()
        else jdbc.sql("$SELECT where tenant_id = ? and id = any(?) order by created_at, id").params(tenantId, ids.toTypedArray()).query { rs, _ -> map(rs) }.list()

    /**
     * Records a decision on a PROPOSED row not yet expired at [now]; false when it is not this tenant's, was already decided or has expired.
     * An APPROVED row's `decided_at` is the approval time the action row copies as `approved_at`. An approval clears any Run-now
     * moment a returned approval left (ruling 662): an immediate approval was never a date overridden.
     */
    fun decide(
        tenantId: UUID, id: UUID, state: ProposalState, by: String?, via: DecisionChannel, reason: String?, until: LocalDate?, now: Instant,
    ): Boolean {
        require(state == ProposalState.APPROVED || state == ProposalState.DECLINED) { "a decision is APPROVED or DECLINED, not $state" }
        return jdbc.sql(
            """update agent_proposal set state = ?, decided_at = ?, decided_by = ?, decided_via = ?, decline_reason = ?, snoozed_until = ?,
                 run_now_at = case when ? = 'APPROVED' then null else run_now_at end
               where tenant_id = ? and id = ? and state = 'PROPOSED' and expires_at > ?""",
        ).params(state.name, Timestamp.from(now), by, via.name, reason?.take(200), until, state.name, tenantId, id, Timestamp.from(now)).update() > 0
    }

    /**
     * Takes back an approval that is only waiting: held for a scope, the rate or a stale scan, or queued and not yet claimed.
     * False when a call may be under way or may have left: a RUNNING claim, or an unknown outcome, which only the next scan
     * ends. The caller holds the tenant lock, as a claim does, so one of the two wins whole: a row claimed first is refused
     * here and runs; a row withdrawn first is no longer APPROVED when the claim reads it (ruling 36).
     */
    fun withdrawApproval(tenantId: UUID, id: UUID, by: String?, via: DecisionChannel, reason: String?, now: Instant): Boolean =
        jdbc.sql(
            """update agent_proposal p set state = 'DECLINED', decided_at = ?, decided_by = ?, decided_via = ?, decline_reason = ?, snoozed_until = null, hold_reason = null
               where tenant_id = ? and id = ? and $EXPIRABLE_APPROVED""",
        ).params(Timestamp.from(now), by, via.name, reason?.take(200), tenantId, id).update() > 0

    /**
     * Another admin's grant replaced the one these approvals were given on (ruling 38). Every approval that is only waiting and
     * was decided by anyone but [newAdmin] goes back to PROPOSED with its decision cleared, for the new admin to decide; an
     * undo, which has no life as an open proposal, is skipped instead, and its action stays undoable; so is a data transfer (ruling
     * 1065), whose recipient only the admin who approved it chose. A RUNNING claim or an
     * unknown outcome is left: that call was made on the old grant, and the scan settles it. The caller holds the tenant lock,
     * in the transaction that swaps the credential. Returns how many.
     *
     * A scheduled approval loses its schedule, and one returned to PROPOSED lives 14 days from [now]: the new admin never chose
     * that date, and its expiry was counted from the end of a window that no longer exists (scheduled actions spec §4.3, ruling
     * 614). An approval without a schedule keeps its expiry, as before.
     */
    fun returnApprovalsOfReplacedAdmin(tenantId: UUID, newAdmin: String, now: Instant): Int =
        jdbc.sql(
            """update agent_proposal p set
                 state = case when undo_of_action_id is null and kind <> 'TRANSFER_DATA' then 'PROPOSED' else 'SKIPPED_CHANGED' end,
                 decided_at = case when undo_of_action_id is null and kind <> 'TRANSFER_DATA' then null else ?::timestamptz end,
                 decided_by = case when undo_of_action_id is null and kind <> 'TRANSFER_DATA' then null else decided_by end,
                 decided_via = case when undo_of_action_id is null and kind <> 'TRANSFER_DATA' then null else decided_via end,
                 decline_reason = null, snoozed_until = null, hold_reason = null,
                 expires_at = case when scheduled_for is not null then ?::timestamptz else expires_at end,
                 $NO_SCHEDULE, run_now_at = null
               where tenant_id = ? and lower(trim(coalesce(decided_by, ''))) <> lower(trim(?)) and $EXPIRABLE_APPROVED""",
        ).params(Timestamp.from(now), Timestamp.from(now.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS))), tenantId, newAdmin).update()

    /**
     * Hides a PROPOSED row until [until]; the state stays PROPOSED. The expiry moves to at least
     * [expiresAt] (the caller passes the wake-up day plus the usual lifetime): a snooze longer
     * than the row's remaining life would otherwise let it expire while hidden, and the next scan
     * would propose it again at once, ending the snooze early.
     */
    fun snooze(tenantId: UUID, id: UUID, until: LocalDate, expiresAt: Instant, now: Instant): Boolean =
        // Not one that has already expired and only waits for the next scan's expire(): a snooze must not revive it.
        jdbc.sql("update agent_proposal set snoozed_until = ?, expires_at = greatest(expires_at, ?) where tenant_id = ? and id = ? and state = 'PROPOSED' and expires_at > ?")
            .params(until, Timestamp.from(expiresAt), tenantId, id, Timestamp.from(now)).update() > 0

    /**
     * Expires every PROPOSED row past its time, and every APPROVED row past its time that is only waiting (held for a
     * scope, the rate or a stale scan, or never started): left alone it would hold its key in the open-key index forever.
     * Never an APPROVED row whose outcome is unknown (the next scan settles it) or that has a call in flight.
     */
    fun expire(tenantId: UUID, now: Instant): Int =
        // An APPROVED row with an unknown action but no hold (left by a reap from an older release) is held instead, so the
        // settleUnknown that follows in the scan hook ends it; expired, nothing would (pendingApprovals skips expired rows).
        jdbc.sql(
            """with rehold as (
                 update agent_proposal p set hold_reason = 'UNKNOWN_OUTCOME'
                 where tenant_id = ? and state = 'APPROVED' and hold_reason is distinct from 'UNKNOWN_OUTCOME' and $HAS_UNKNOWN returning id
               )
               update agent_proposal p set state = 'EXPIRED' where tenant_id = ? and expires_at <= ? and (state = 'PROPOSED' or ($EXPIRABLE_APPROVED))""",
        ).params(tenantId, tenantId, Timestamp.from(now)).update()

    /**
     * Ruling 1101 (R-2): every TRANSFER_DATA approval of the tenant past its time that is only waiting becomes EXPIRED, at the moment
     * it is read (the runner's sweep, a run, the transfer dialog, the checklist, a grant's return), not at the next scan: a lapsed
     * transfer must neither block a new one nor hold a release. The caller holds the tenant lock. Returns how many.
     */
    fun expireLapsedTransfers(tenantId: UUID, now: Instant): Int =
        jdbc.sql("update agent_proposal p set state = 'EXPIRED' where tenant_id = ? and kind = 'TRANSFER_DATA' and expires_at <= ? and ($EXPIRABLE_APPROVED)")
            .params(tenantId, Timestamp.from(now)).update()

    /** The tenants [expireLapsedTransfers] has something for. */
    fun tenantsWithLapsedTransfers(now: Instant): List<UUID> =
        jdbc.sql("select distinct tenant_id from agent_proposal p where kind = 'TRANSFER_DATA' and expires_at <= ? and ($EXPIRABLE_APPROVED)")
            .param(Timestamp.from(now)).query { rs, _ -> rs.getObject("tenant_id", UUID::class.java) }.list()

    /** [expire] for one APPROVED row: an approval met past its time by the executor. */
    fun expireApproved(tenantId: UUID, id: UUID, now: Instant): Boolean =
        jdbc.sql("update agent_proposal p set state = 'EXPIRED' where tenant_id = ? and id = ? and expires_at <= ? and ($EXPIRABLE_APPROVED)")
            .params(tenantId, id, Timestamp.from(now)).update() > 0

    /** A REVIEW proposal is done when the admin says so, while it has not expired; nothing else can be declared done. */
    fun markDone(tenantId: UUID, id: UUID, now: Instant): Boolean =
        jdbc.sql("update agent_proposal set state = 'EXECUTED', done_declared_at = ? where tenant_id = ? and id = ? and kind = 'REVIEW' and state = 'PROPOSED' and expires_at > ?")
            .params(Timestamp.from(now), tenantId, id, Timestamp.from(now)).update() > 0

    /**
     * Open proposals built on a finding that has since resolved no longer describe the world: they
     * are skipped, not executed. Except a review of a departed user: its USER_GONE finding resolves
     * on the very next scan by design (the user is simply still gone), while the check it asks for
     * (files transferred, mail handled) is still to do. That review runs to its expiry instead.
     * Nor one whose call is in flight (a RUNNING claim): the finding may have resolved because of
     * that very write, and the executor ends the proposal from Google's answer. Nor one held for an
     * unknown outcome: only [settleUnknown] ends those, and it may have deferred this one to the next scan. Nor a scheduled
     * approval: it ends only through the executor, with an evidence row ([com.licencereclaim.agent.ActionExecutor.preflightScheduled], ruling 611).
     */
    fun skipWhoseFindingResolved(tenantId: UUID, resolvedFindingIds: List<UUID>, now: Instant): Int =
        if (resolvedFindingIds.isEmpty()) 0
        else jdbc.sql(
            """update agent_proposal p set state = 'SKIPPED_CHANGED', decided_at = ?
               where tenant_id = ? and state in ('PROPOSED', 'APPROVED') and finding_ids && ?
                 and not (kind = 'REVIEW' and proposal_key like ?)
                 and hold_reason is distinct from 'UNKNOWN_OUTCOME'
                 and scheduled_for is null
                 and not $IN_FLIGHT""",
        ).params(Timestamp.from(now), tenantId, resolvedFindingIds.toTypedArray(), USER_GONE_REVIEW_KEYS).update()

    /**
     * A dormancy finding is per user, so it outlives a licence removed outside the app: an open release of a licence this scan
     * ([jobId]) no longer lists on the seat offers a saving that is gone. Skipped, unless the scan left an assignment of that
     * SKU unmatched: Licensing may still name the seat's old address, so absent proves nothing (ruling 26); nor when it is an
     * add-on whose product the scan could not read (ruling 181). An approved one is left to the executor, whose read finds the licence gone.
     */
    fun skipReleasesOfLicencesGone(tenantId: UUID, jobId: UUID, now: Instant): Int =
        jdbc.sql(
            """update agent_proposal p set state = 'SKIPPED_CHANGED', decided_at = ?
               where p.tenant_id = ? and p.state = 'PROPOSED' and p.kind = 'RELEASE_LICENCE' and p.sku_id is not null and p.subject_id is not null
                 and not $LICENSED_IN_SCAN and not $UNMATCHED_SKU_IN_SCAN and not $ADDON_UNREAD_IN_SCAN""",
        ).params(Timestamp.from(now), tenantId, jobId, jobId, jobId).update()

    /**
     * Open releases and suspensions on [seatIds] that the newest scan rules out: skipped, not declined, so a later scan may propose them again.
     * Never a scheduled row (ruling 611): only PROPOSED rows are touched, and a PROPOSED row has no schedule, but the guard says so.
     */
    fun skipProposedOnSeats(tenantId: UUID, seatIds: Set<UUID>, now: Instant): Int =
        if (seatIds.isEmpty()) 0
        else jdbc.sql(
            """update agent_proposal set state = 'SKIPPED_CHANGED', decided_at = ?
               where tenant_id = ? and state = 'PROPOSED' and kind in ('RELEASE_LICENCE', 'SUSPEND_USER') and subject_id = any(?)
                 and scheduled_for is null""",
        ).params(Timestamp.from(now), tenantId, seatIds.toTypedArray()).update()

    /**
     * Retention: deletes proposals decided before [cutoff], in every state but PROPOSED and
     * APPROVED. An expiry records no decision time, so an EXPIRED row is dated by when it expired.
     * Not while an action row still points at it: `action_evidence` cascades from its proposal, and
     * an action can finish days after the approval (a held one, up to its expiry), so pruning by the
     * decision date would cut the evidence short of its own 365 days (Rule 8). The action rows go
     * first, by their own finish date, and the proposal on a later sweep.
     */
    fun pruneDecidedBefore(cutoff: Instant): Int =
        jdbc.sql(
            """delete from agent_proposal p
               where state not in ('PROPOSED', 'APPROVED') and coalesce(decided_at, expires_at) < ?
                 and not exists (select 1 from action_evidence a where a.tenant_id = p.tenant_id and a.proposal_id = p.id)""",
        ).param(Timestamp.from(cutoff)).update()

    /** Every PROPOSED release, whatever its expiry or snooze: what [com.licencereclaim.agent.OpenProposalFigures] keeps true. */
    fun openReleases(tenantId: UUID): List<Proposal> =
        jdbc.sql("$SELECT where tenant_id = ? and state = 'PROPOSED' and kind = 'RELEASE_LICENCE' and subject_id is not null and sku_id is not null order by created_at, id")
            .param(tenantId).query { rs, _ -> map(rs) }.list()

    /** Rewrites what a PROPOSED row says of its money. Never a decided one: an approval keeps what was approved. */
    fun rewriteOpenFigure(
        tenantId: UUID, id: UUID, monthlyMinor: Long?, currency: Currency?, provenance: PriceProvenance?, realisable: Realisable, explanation: String,
    ): Boolean =
        jdbc.sql("update agent_proposal set monthly_minor = ?, currency = ?, provenance = ?, realisable = ?, explanation = ? where tenant_id = ? and id = ? and state = 'PROPOSED'")
            .params(monthlyMinor, currency?.name, provenance?.name, realisable.name, explanation, tenantId, id).update() > 0

    /**
     * Rewrites what an APPROVED row says of its money (ruling 659): only when the admin decides its date again after a plan change,
     * so the approval records the figure that decision was made on. Never a row with a call in flight or an unknown outcome.
     */
    fun rewriteApprovedFigure(
        tenantId: UUID, id: UUID, monthlyMinor: Long?, currency: Currency?, provenance: PriceProvenance?, realisable: Realisable, explanation: String,
    ): Boolean =
        jdbc.sql("update agent_proposal p set monthly_minor = ?, currency = ?, provenance = ?, realisable = ?, explanation = ? where tenant_id = ? and id = ? and $EXPIRABLE_APPROVED")
            .params(monthlyMinor, currency?.name, provenance?.name, realisable.name, explanation, tenantId, id).update() > 0

    /** Withdraws one PROPOSED row: skipped, not declined, so a later scan may propose it again. */
    fun skipOpen(tenantId: UUID, id: UUID, now: Instant): Boolean =
        jdbc.sql("update agent_proposal set state = 'SKIPPED_CHANGED', decided_at = ? where tenant_id = ? and id = ? and state = 'PROPOSED'")
            .params(Timestamp.from(now), tenantId, id).update() > 0

    /** Records or clears why an APPROVED proposal is waiting; false when it is not this tenant's APPROVED row. */
    fun setHold(tenantId: UUID, id: UUID, reason: HoldReason?): Boolean =
        jdbc.sql("update agent_proposal set hold_reason = ? where tenant_id = ? and id = ? and state = 'APPROVED'")
            .params(reason?.name, tenantId, id).update() > 0

    /** The end of an execution: APPROVED becomes EXECUTED, FAILED or SKIPPED_CHANGED, and the hold goes. */
    fun finishExecution(tenantId: UUID, id: UUID, state: ProposalState, now: Instant): Boolean {
        require(state == ProposalState.EXECUTED || state == ProposalState.FAILED || state == ProposalState.SKIPPED_CHANGED) { "an execution ends EXECUTED, FAILED or SKIPPED_CHANGED, not $state" }
        return jdbc.sql(
            "update agent_proposal set state = ?, hold_reason = null, done_declared_at = case when ? = 'EXECUTED' then ? else done_declared_at end where tenant_id = ? and id = ? and state = 'APPROVED'",
        ).params(state.name, state.name, Timestamp.from(now), tenantId, id).update() > 0
    }

    /**
     * APPROVED, not expired, due (a scheduled row only from its `due_at`), and not held for a scan to settle an unknown outcome or
     * for the admin ([HoldReason.NOT_RUN_AGAIN], ruling 612); in the order they fall due, then the order approved (scheduled
     * actions spec §3.1). An approval without a date is due when it was approved, so their order among themselves is unchanged.
     */
    fun pendingApprovals(tenantId: UUID, now: Instant): List<Proposal> =
        jdbc.sql(
            """$SELECT where tenant_id = ? and $PENDING order by coalesce(due_at, decided_at), decided_at, id""",
        ).params(tenantId, Timestamp.from(now), Timestamp.from(now)).query { rs, _ -> map(rs) }.list()

    /** The tenants with a row [pendingApprovals] lists: the same condition, so the two never disagree. */
    fun tenantsWithPendingApprovals(now: Instant): List<UUID> =
        jdbc.sql("select distinct tenant_id from agent_proposal where $PENDING")
            .params(Timestamp.from(now), Timestamp.from(now)).query { rs, _ -> rs.getObject("tenant_id", UUID::class.java) }.list()

    /**
     * An approval with a date (scheduled actions spec §1): PROPOSED becomes APPROVED, decided at [now], with [s] and its expiry
     * [expiresAt], in one statement. False when it is not this tenant's PROPOSED row unexpired at [now].
     */
    fun approveScheduled(tenantId: UUID, id: UUID, by: String?, via: DecisionChannel, now: Instant, s: Schedule, expiresAt: Instant): Boolean =
        jdbc.sql(
            """update agent_proposal set state = 'APPROVED', decided_at = ?, decided_by = ?, decided_via = ?, decline_reason = null, snoozed_until = null,
                 hold_reason = null, expires_at = ?, $SET_SCHEDULE, run_now_at = null
               where tenant_id = ? and id = ? and state = 'PROPOSED' and expires_at > ?""",
        ).params(
            Timestamp.from(now), by, via.name, Timestamp.from(expiresAt), *scheduleParams(s),
            tenantId, id, Timestamp.from(now),
        ).update() > 0

    /**
     * A new date for a scheduled approval that is only waiting, or none ([s] null: Run now), with its new expiry (spec §4.1). Only a
     * row that already has a schedule (ruling 618) and has not expired at [now]; never one with a call in flight or an unknown
     * outcome. Every hold goes: the claim judges the row again when it is due (ruling 624). `decided_*` stay the first
     * approval's (ruling 613). A Run now keeps its moment, [now], in `run_now_at` (ruling 657). The caller holds the tenant lock, as
     * the claim does, so one of the two wins whole.
     */
    fun reschedule(tenantId: UUID, id: UUID, s: Schedule?, expiresAt: Instant, now: Instant): Boolean =
        jdbc.sql(
            """update agent_proposal p set hold_reason = null, expires_at = ?, ${if (s == null) "$NO_SCHEDULE, run_now_at = ?" else "$SET_SCHEDULE, run_now_at = null"}
               where tenant_id = ? and id = ? and scheduled_for is not null and expires_at > ? and $EXPIRABLE_APPROVED""",
        ).params(
            *(listOf<Any?>(Timestamp.from(expiresAt)) + (s?.let { scheduleParams(it).toList() } ?: listOf(Timestamp.from(now))) + listOf(tenantId, id, Timestamp.from(now))).toTypedArray(),
        ).update() > 0

    /** Every scheduled approval that is only waiting (held or not), soonest first: what a scan judges again before its date (spec §3.3). */
    fun scheduledWaiting(tenantId: UUID): List<Proposal> =
        jdbc.sql("$SELECT p where tenant_id = ? and scheduled_for is not null and $EXPIRABLE_APPROVED order by due_at, decided_at, id")
            .param(tenantId).query { rs, _ -> map(rs) }.list()

    /** APPROVED rows with a schedule, on [on] or (null) on any date: what the per-date and per-tenant caps count (spec §1.3). */
    fun countScheduled(tenantId: UUID, on: LocalDate?): Int =
        jdbc.sql("select count(*) from agent_proposal where tenant_id = ? and state = 'APPROVED' and scheduled_for is not null and (?::date is null or scheduled_for = ?::date)")
            .params(tenantId, on, on).query(Int::class.java).single()

    /**
     * Holds PLAN_CHANGED every scheduled approval that is only waiting whose plan, or (on an annual plan) renewal date, is no
     * longer [plan] / [renewal] (spec §3.4, ruling 609): the saving it was approved for would not land as approved. A row already
     * held for the admin keeps its hold. Returns how many. The caller holds the tenant lock.
     */
    fun holdPlanChanged(tenantId: UUID, plan: PlanType, renewal: LocalDate?): Int =
        jdbc.sql(
            """update agent_proposal p set hold_reason = 'PLAN_CHANGED'
               where tenant_id = ? and scheduled_for is not null and $EXPIRABLE_APPROVED
                 and hold_reason is distinct from 'SCHEDULE_MISSED' and hold_reason is distinct from 'PLAN_CHANGED'
                 and (scheduled_plan <> ? or (? = 'ANNUAL_COMMITMENT' and scheduled_renewal is distinct from ?::date))""",
        ).params(tenantId, plan.name, plan.name, renewal).update()

    private fun scheduleParams(s: Schedule): Array<Any?> = arrayOf(
        s.scheduledFor, s.zone.id, Timestamp.from(s.dueAt), Timestamp.from(s.runBy), s.plan.name, s.renewal, Timestamp.from(s.scheduledAt),
    )

    /**
     * A finished scan ([jobId], started at [scanStartedAt]) settles the approvals whose write Google never confirmed
     * (spec §4.3): EXECUTED when the scan shows the write landed, else FAILED, so the admin may approve it again.
     * What "landed" means is read from what the write changes, as this scan measured it (ruling 23):
     * - a release: the SKU is no longer assigned to the seat in this scan's `seat_licence` or `addon_licence`; a re-assign: it is
     *   again. Not while the SKU is an add-on whose product this scan could not read: that waits for a scan that reads it (ruling 181).
     *   Not from the finding: the dormancy finding is per user, so a dormant user whose licence is gone keeps it open.
     * - a suspension or unsuspension: the seat's `suspended` flag in this scan's `dormancy_verdict` (read from the
     *   Directory) is the one the write set. A seat with no verdict (gone from the Directory, or archived) falls back:
     * - otherwise, by the findings it rests on: one resolved, in this scan ([resolvedFindingIds]) or already by the
     *   scan that deferred it, while no finding with the same key is open again (a resolved finding never reopens,
     *   so a reappearing key means the user is still as it was; ruling 22).
     * The measured kinds settle whatever the seat's confidence: Licensing and the Directory are read in full by every
     * finished scan, and DEGRADED is about the Reports (ruling 25). Only the finding fallback waits when what it rests on
     * is a finding this scan could not judge ([keepOpenFindingIds], by id or by key). Nothing settles whose unknown action
     * finished at or after [scanStartedAt]: the scan may have read the domain before the write.
     *
     * In the same statement, the newest UNKNOWN_OUTCOME action row of each settled proposal takes the conclusion
     * (ruling 24): DONE / `SETTLED_BY_SCAN` or FAILED / `UNKNOWN_OUTCOME_UNSETTLED`. Only `outcome` and `reason`
     * change; Google's calls, their statuses and `finished_at` stay as recorded (Rule 8). Returns (executed, failed).
     */
    fun settleUnknown(
        tenantId: UUID, jobId: UUID, resolvedFindingIds: List<UUID>, keepOpenFindingIds: Set<UUID>, scanStartedAt: Instant, now: Instant,
    ): Pair<Int, Int> {
        val keepOpen = keepOpenFindingIds.toTypedArray()
        val states = jdbc.sql(
            """with judged as (
                 select p.id, m.measured,
                   -- No verdict and not archived: gone from the Directory (an archived user is still there, with no verdict).
                   p.subject_id is not null and v.seat_id is null
                     and not exists (select 1 from seat s where s.tenant_id = p.tenant_id and s.id = p.subject_id and s.archived) as seat_gone,
                   -- Ambiguous: a missing licence whose assignment the scan left unmatched (ruling 26), or an add-on whose product
                   -- the scan could not read (ruling 181). Neither is settled; the next scan that can tell does.
                   p.kind in ('RELEASE_LICENCE', 'REASSIGN_LICENCE') and m.measured and (
                     (not $LICENSED_IN_SCAN and $UNMATCHED_SKU_IN_SCAN
                      and exists (select 1 from action_evidence u where u.tenant_id = p.tenant_id and u.proposal_id = p.id
                                  and u.outcome = 'UNKNOWN_OUTCOME' and u.finished_at > ?))
                     or $ADDON_UNREAD_IN_SCAN) as ambiguous,
                   case
                   when p.kind = 'RELEASE_LICENCE' and m.measured then not $LICENSED_IN_SCAN
                   when p.kind = 'REASSIGN_LICENCE' and m.measured then $LICENSED_IN_SCAN
                   when m.measured then v.suspended = (p.kind = 'SUSPEND_USER')
                   else (p.finding_ids && ?
                         or exists (select 1 from agent_finding f where f.tenant_id = p.tenant_id and f.id = any(p.finding_ids) and f.resolved_at is not null))
                        and not exists (select 1 from agent_finding o where o.tenant_id = p.tenant_id and o.resolved_at is null and o.finding_key in ($OWN_KEYS))
                 end as landed
                 from agent_proposal p
                 left join dormancy_verdict v on v.tenant_id = p.tenant_id and v.scan_job_id = ? and v.seat_id = p.subject_id
                 cross join lateral (select case
                   when p.kind in ('RELEASE_LICENCE', 'REASSIGN_LICENCE') then p.subject_id is not null and p.sku_id is not null
                   when p.kind in ('SUSPEND_USER', 'UNSUSPEND_USER') then v.suspended is not null
                   else false end as measured) m
                 where p.tenant_id = ? and p.state = 'APPROVED' and p.hold_reason = 'UNKNOWN_OUTCOME' and not $UNKNOWN_SINCE
                   -- Data transfer spec §4.5: a scan measures nothing a transfer changes; Google's transfer list settles it (ruling 1066).
                   and p.kind <> 'TRANSFER_DATA'
               ), settled as (
                 update agent_proposal p
                 set state = case when j.landed then 'EXECUTED' else 'FAILED' end, hold_reason = null,
                     done_declared_at = case when j.landed then ? else p.done_declared_at end
                 from judged j
                 where p.tenant_id = ? and p.id = j.id and not j.ambiguous
                   and (j.landed or j.measured or not (p.finding_ids && ?
                        or exists (select 1 from agent_finding k where k.tenant_id = p.tenant_id and k.id = any(?) and k.finding_key in ($OWN_KEYS))))
                 returning p.tenant_id, p.id, p.state, j.seat_gone
               ), relabelled as (
                 update action_evidence a
                 set outcome = case when s.state = 'EXECUTED' then 'DONE' else 'FAILED' end,
                     reason = case when s.state <> 'EXECUTED' then 'UNKNOWN_OUTCOME_UNSETTLED'
                                   when s.seat_gone then '${ActionRules.SETTLED_SEAT_GONE}' else 'SETTLED_BY_SCAN' end
                 from settled s
                 where a.tenant_id = s.tenant_id and a.id = (
                   select n.id from action_evidence n where n.tenant_id = s.tenant_id and n.proposal_id = s.id and n.outcome = 'UNKNOWN_OUTCOME'
                   order by n.started_at desc, n.id desc limit 1)
                 returning a.id
               )
               select state from settled""",
        ).params(
            jobId, jobId, Timestamp.from(scanStartedAt.minus(ActionRules.UNMATCHED_SKU_WAIT)), jobId,
            jobId, jobId, resolvedFindingIds.toTypedArray(), jobId, tenantId, Timestamp.from(scanStartedAt),
            Timestamp.from(now), tenantId, keepOpen, keepOpen,
        ).query { rs, _ -> rs.getString("state") }.list()
        return states.count { it == ProposalState.EXECUTED.name } to states.count { it == ProposalState.FAILED.name }
    }

    /**
     * Data transfer spec §3.2: a transfer, inserted already APPROVED by the admin who chose the recipient and confirmed it (the
     * approval is that click, as an undo's is). Null when its key (one per leaver) is already open.
     */
    fun insertApprovedTransfer(tenantId: UUID, c: ProposalCandidate, by: String?, now: Instant, expiresAt: Instant): UUID? =
        jdbc.sql(
            """insert into agent_proposal (id, tenant_id, kind, subject_type, subject_id, sku_id, proposal_key, finding_ids, monthly_minor,
                                           currency, provenance, realisable, explanation, review_url, created_at, expires_at, created_via,
                                           state, decided_at, decided_by, decided_via)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ADMIN', 'APPROVED', ?, ?, 'APP')
               on conflict (tenant_id, proposal_key) where state in ('PROPOSED', 'APPROVED') do nothing
               returning id""",
        ).params(
            UUID.randomUUID(), tenantId, c.kind.name, c.subjectType.name, c.subjectId, c.skuId, c.key, c.findingIds.toTypedArray(), c.monthlyMinor,
            c.currency?.name, c.provenance?.name, c.realisable.name, c.explanation, c.reviewUrl, Timestamp.from(now), Timestamp.from(expiresAt),
            Timestamp.from(now), by,
        ).query { rs, _ -> rs.getObject("id", UUID::class.java) }.optional().orElse(null)

    /** An undo (spec §4.4): inserted already APPROVED by the admin who clicked, naming the action it undoes. Null when its key is already open. */
    fun insertUndo(tenantId: UUID, c: ProposalCandidate, undoOfActionId: UUID, by: String?, now: Instant, expiresAt: Instant): UUID? =
        jdbc.sql(
            """insert into agent_proposal (id, tenant_id, kind, subject_type, subject_id, sku_id, proposal_key, finding_ids, monthly_minor,
                                           currency, provenance, realisable, explanation, review_url, created_at, expires_at, created_via,
                                           state, decided_at, decided_by, decided_via, undo_of_action_id)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ADMIN', 'APPROVED', ?, ?, 'APP', ?)
               on conflict (tenant_id, proposal_key) where state in ('PROPOSED', 'APPROVED') do nothing
               returning id""",
        ).params(
            UUID.randomUUID(), tenantId, c.kind.name, c.subjectType.name, c.subjectId, c.skuId, c.key, c.findingIds.toTypedArray(), c.monthlyMinor,
            c.currency?.name, c.provenance?.name, c.realisable.name, c.explanation, c.reviewUrl, Timestamp.from(now), Timestamp.from(expiresAt),
            Timestamp.from(now), by, undoOfActionId,
        ).query { rs, _ -> rs.getObject("id", UUID::class.java) }.optional().orElse(null)

    private fun map(rs: ResultSet): Proposal = Proposal(
        id = rs.getObject("id", UUID::class.java),
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        kind = ProposalKind.valueOf(rs.getString("kind")),
        subjectType = SubjectType.valueOf(rs.getString("subject_type")),
        subjectId = rs.getObject("subject_id", UUID::class.java),
        skuId = rs.getString("sku_id"),
        key = rs.getString("proposal_key"),
        findingIds = (rs.getArray("finding_ids").array as Array<*>).map { it as UUID },
        monthlyMinor = rs.getLong("monthly_minor").let { if (rs.wasNull()) null else it },
        currency = rs.getString("currency")?.let { Currency.valueOf(it.trim()) },
        provenance = rs.getString("provenance")?.let { PriceProvenance.valueOf(it) },
        realisable = Realisable.valueOf(rs.getString("realisable")),
        explanation = rs.getString("explanation"),
        reviewUrl = rs.getString("review_url"),
        state = ProposalState.valueOf(rs.getString("state")),
        createdVia = CreatedVia.valueOf(rs.getString("created_via")),
        createdAt = rs.getTimestamp("created_at").toInstant(),
        expiresAt = rs.getTimestamp("expires_at").toInstant(),
        decidedAt = rs.getTimestamp("decided_at")?.toInstant(),
        decidedBy = rs.getString("decided_by"),
        decidedVia = rs.getString("decided_via")?.let { DecisionChannel.valueOf(it) },
        declineReason = rs.getString("decline_reason"),
        snoozedUntil = rs.getDate("snoozed_until")?.toLocalDate(),
        doneDeclaredAt = rs.getTimestamp("done_declared_at")?.toInstant(),
        holdReason = rs.getString("hold_reason")?.let { HoldReason.valueOf(it) },
        undoOfActionId = rs.getObject("undo_of_action_id", UUID::class.java),
        schedule = rs.getDate("scheduled_for")?.let { date ->
            Schedule(
                scheduledFor = date.toLocalDate(),
                zone = ZoneId.of(rs.getString("scheduled_zone")),
                dueAt = rs.getTimestamp("due_at").toInstant(),
                runBy = rs.getTimestamp("run_by").toInstant(),
                plan = PlanType.valueOf(rs.getString("scheduled_plan")),
                renewal = rs.getDate("scheduled_renewal")?.toLocalDate(),
                scheduledAt = rs.getTimestamp("scheduled_at").toInstant(),
            )
        },
        runNowAt = rs.getTimestamp("run_now_at")?.toInstant(),
    )

    private companion object {
        /** The proposal `p` has a call in flight: a RUNNING claim. */
        const val IN_FLIGHT = """exists (select 1 from action_evidence a where a.tenant_id = p.tenant_id and a.proposal_id = p.id and a.outcome = 'RUNNING')"""
        /** The proposal `p` has an action whose outcome is unknown. */
        const val HAS_UNKNOWN = """exists (select 1 from action_evidence a where a.tenant_id = p.tenant_id and a.proposal_id = p.id and a.outcome = 'UNKNOWN_OUTCOME')"""
        /** An APPROVED row that is only waiting: not unknown-held, no RUNNING claim, no unknown action (ruling 26). */
        const val EXPIRABLE_APPROVED = """state = 'APPROVED' and hold_reason is distinct from 'UNKNOWN_OUTCOME' and not $IN_FLIGHT and not $HAS_UNKNOWN"""
        /**
         * What the runner runs (the two `?` are now): APPROVED, unexpired, due, and not held for a scan or the admin
         * ([HoldReason.NOT_RUN_AGAIN], ruling 612). One string for [pendingApprovals] and [tenantsWithPendingApprovals].
         */
        const val PENDING = """state = 'APPROVED' and expires_at > ? and (due_at is null or due_at <= ?)
               and (hold_reason is null or hold_reason not in ('UNKNOWN_OUTCOME', 'SCHEDULE_MISSED', 'PLAN_CHANGED'))"""
        /** The seven schedule columns set from [scheduleParams]'s seven `?`. */
        const val SET_SCHEDULE = """scheduled_for = ?, scheduled_zone = ?, due_at = ?, run_by = ?, scheduled_plan = ?, scheduled_renewal = ?, scheduled_at = ?"""
        /** The seven schedule columns cleared. */
        const val NO_SCHEDULE = """scheduled_for = null, scheduled_zone = null, due_at = null, run_by = null, scheduled_plan = null, scheduled_renewal = null, scheduled_at = null"""
        /**
         * The proposal `p` has an unknown action that finished at or after the scan's start (the one `?`): the scan
         * may not have seen it. Without such a row (none, or all finished before the scan began) the scan can settle it.
         */
        const val UNKNOWN_SINCE = """exists (select 1 from action_evidence a where a.tenant_id = p.tenant_id and a.proposal_id = p.id
            and a.outcome = 'UNKNOWN_OUTCOME' and (a.finished_at is null or a.finished_at >= ?))"""
        /** The SKU of the proposal `p` is assigned to its seat in the scan named by the one `?`: a Workspace licence or, since spec 2026-11-19 §3, an add-on. */
        const val LICENSED_IN_SCAN = """exists (select 1 from (
                select l.scan_job_id, l.seat_id, l.sku_id from seat_licence l where l.tenant_id = p.tenant_id
                union all select a.scan_job_id, a.seat_id, a.sku_id from addon_licence a where a.tenant_id = p.tenant_id) h
            where h.scan_job_id = ? and h.seat_id = p.subject_id and h.sku_id = p.sku_id)"""
        /**
         * The SKU of the proposal `p` is an add-on some scan saw on its seat, and the scan named by the one `?` could not read its
         * product: no add-on record, a read that did not run, or the product unread or not readable. Its absence there proves
         * nothing (ruling 181). The same set as the findings kept open ([com.licencereclaim.agent.FindingInputs.addOnUnreadProducts]).
         * It knows the SKU is an add-on only from a kept scan's `addon_licence` row: history retention (a year) outlives any open proposal.
         */
        const val ADDON_UNREAD_IN_SCAN = """exists (select 1 from addon_licence o
            left join addon_scan s on s.tenant_id = o.tenant_id and s.scan_job_id = ?
            where o.tenant_id = p.tenant_id and o.seat_id = p.subject_id and o.sku_id = p.sku_id
              and (s.scan_job_id is null or not s.fetched or o.product_id = any(s.unread_products) or o.product_id = any(s.not_readable_products)))"""
        /**
         * The scan named by the one `?` left out a Licensing assignment of the SKU of the proposal `p` because it named no
         * Directory user (a rename or a delete Licensing has not caught up with; RosterStage's `licenseAssignments.unmatched`
         * evidence): the seat's missing licence may be that one, under its old address, so its absence proves nothing (ruling 26).
         */
        const val UNMATCHED_SKU_IN_SCAN = """exists (select 1 from scan_evidence e where e.tenant_id = p.tenant_id and e.scan_job_id = ?
            and e.endpoint = 'licenseAssignments.unmatched' and e.response_body -> 'assignments' @> jsonb_build_array(jsonb_build_object('skuId', p.sku_id)))"""
        /** The keys of the findings the proposal `p` rests on, whatever their state. */
        const val OWN_KEYS = """select r.finding_key from agent_finding r where r.tenant_id = p.tenant_id and r.id = any(p.finding_ids)"""
        const val SELECT = """select id, tenant_id, kind, subject_type, subject_id, sku_id, proposal_key, finding_ids, monthly_minor, currency, provenance,
                              realisable, explanation, review_url, state, created_via, created_at, expires_at, decided_at, decided_by, decided_via,
                              decline_reason, snoozed_until, done_declared_at, hold_reason, undo_of_action_id,
                              scheduled_for, scheduled_zone, due_at, run_by, scheduled_plan, scheduled_renewal, scheduled_at, run_now_at from agent_proposal"""

        /** `REVIEW|<seat>||USER_GONE` ([com.licencereclaim.agent.ProposalKey]), as a LIKE pattern. */
        const val USER_GONE_REVIEW_KEYS = "REVIEW|%|USER_GONE"
    }
}
