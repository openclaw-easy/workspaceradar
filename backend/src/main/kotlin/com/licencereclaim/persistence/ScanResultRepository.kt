package com.licencereclaim.persistence

import com.licencereclaim.dormancy.ActivitySignal
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Persists one scan job's pipeline stages. Every save method fully replaces this job's rows
 * for its table (delete-then-insert, in one transaction) rather than merely upserting by key,
 * so a re-run whose result set shrank -- fewer signals, a licence that disappeared -- does not
 * leave stale rows behind. That is what "idempotent for its (scan_job_id, ...) key" means here.
 *
 * [saveActivity] uses [jdbcTemplate] for a real JDBC batch insert -- the fixture-scale row count
 * (seats x sample dates x signals) makes one round-trip per row a critical-path cost the
 * zero-friction onboarding promise cannot afford.
 */
@Repository
class ScanResultRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /**
     * One row per (seat, SKU), however often the Licensing API listed it (audit 2026-10-10,
     * finding 7): its pages are read while the data can change, so the same assignment can come
     * back twice, and a second row would break `seat_licence`'s unique key and fail the scan. A
     * seat holds a SKU or it does not; the first listing is kept.
     */
    @Transactional
    fun saveLicences(
        tenantId: UUID,
        jobId: UUID,
        seatIdByUser: Map<String, UUID>,
        assignments: List<LicenceAssignment>,
    ) {
        // Like every other stage save: nothing is written behind a job the reaper has already
        // failed (2026-10-25 audit; this was the one save without the lock).
        jdbc.lockJobInFlight(tenantId, jobId)
        jdbc.sql("delete from seat_licence where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
        val batchArgs = assignments.map { assignment ->
            val seatId = seatIdByUser[assignment.userId]
                ?: error("no seat for user ${assignment.userId} -- roster must be saved before licences")
            seatId to assignment
        }.distinctBy { (seatId, assignment) -> seatId to assignment.skuId }.map { (seatId, assignment) ->
            arrayOf<Any?>(
                UUID.randomUUID(), tenantId, jobId, seatId,
                assignment.productId, assignment.skuId, assignment.skuName,
            )
        }
        if (batchArgs.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into seat_licence
               (id, tenant_id, scan_job_id, seat_id, product_id, sku_id, sku_name)
               values (?, ?, ?, ?, ?, ?, ?)""",
            batchArgs,
        )
    }

    @Transactional
    fun saveActivity(tenantId: UUID, jobId: UUID, signalsBySeat: Map<UUID, List<ActivitySignal>>) {
        jdbc.sql("delete from seat_activity where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
        val batchArgs = signalsBySeat.flatMap { (seatId, signals) ->
            signals.map { signal ->
                arrayOf<Any?>(
                    UUID.randomUUID(), tenantId, jobId, seatId,
                    signal.signalKey, Date.valueOf(signal.reportDate),
                    signal.lastActiveAt?.let(Timestamp::from),
                )
            }
        }
        if (batchArgs.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into seat_activity
               (id, tenant_id, scan_job_id, seat_id, signal_key, report_date, last_active_at)
               values (?, ?, ?, ?, ?, ?, ?)""",
            batchArgs,
        )
    }

    @Transactional
    fun saveVerdicts(tenantId: UUID, jobId: UUID, verdicts: List<DormancyVerdict>) {
        jdbc.sql("delete from dormancy_verdict where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
        if (verdicts.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into dormancy_verdict
               (scan_job_id, seat_id, tenant_id, state, last_activity_at, days_inactive,
                threshold_days, determining_signal, confidence, suspended)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            verdicts.map { verdict ->
                arrayOf<Any?>(
                    jobId, verdict.seatId, tenantId, verdict.state.name,
                    verdict.lastActivityAt?.let(Timestamp::from), verdict.daysInactive,
                    verdict.thresholdDays, verdict.determiningSignal, verdict.confidence.name,
                    verdict.suspended,
                )
            },
        )
        // Audit 2026-10-10, finding 2: the seat row holds the latest roster's last login --
        // every later roster stage overwrites it, even one whose scan then fails -- so
        // LAST_LOGIN_MISLEADING read from it made an older scan's figure drift. Copied in this
        // same transaction, it is the value this scan's own roster wrote moments earlier: one
        // scan runs per tenant at a time.
        jdbc.sql(
            """update dormancy_verdict dv set last_login_time = s.last_login_time, last_login_captured = true,
                      agreed_to_terms = s.agreed_to_terms, change_password_at_next_login = s.change_password_at_next_login
               from seat s
               where s.id = dv.seat_id and s.tenant_id = dv.tenant_id and dv.tenant_id = ? and dv.scan_job_id = ?""",
        ).params(tenantId, jobId).update()
    }

    /**
     * `realisableNow` is a plan-level fact, not a per-licence one -- see the batch's ruling on
     * `savings_line.realisable_now`: it means "the tenant's plan permits realising now"
     * (planType != ANNUAL_COMMITMENT), decided once by the caller and applied to every line.
     * Currency is not read off [PricedLicence] -- an UNPRICED line carries no [Money] at all --
     * so it is taken from the tenant's own record instead, which every priced line must agree
     * with anyway (PricingEngine never returns a price outside the tenant's currency). That
     * holds because the currency cannot change while the job is in flight, and every repricing
     * reads the tenant under the same lock ([ScanJobRepository.lockTenant]; audit 2026-10-10,
     * finding 3).
     *
     * One line per (seat, SKU), like [saveLicences] and for the same reason (finding 7).
     */
    @Transactional
    fun saveSavingsLines(tenantId: UUID, jobId: UUID, pricedLines: List<PricedLicence>, realisableNow: Boolean) {
        jdbc.sql("delete from savings_line where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
        val lines = pricedLines.distinctBy { it.seatId to it.skuId }
        if (lines.isEmpty()) return
        val currency = jdbc.sql("select currency from tenant where id = ?")
            .param(tenantId).query(String::class.java).single().trim()
        jdbcTemplate.batchUpdate(
            """insert into savings_line
               (scan_job_id, seat_id, tenant_id, sku_id, monthly_amount_minor, currency,
                price_provenance, realisable_now)
               values (?, ?, ?, ?, ?, ?, ?, ?)""",
            lines.map { line ->
                arrayOf<Any?>(
                    jobId, line.seatId, tenantId, line.skuId, line.monthlyAmount?.minorUnits,
                    currency, line.provenance.name, realisableNow,
                )
            },
        )
    }

    /**
     * The single transactional boundary for all of stage 2's writes ([saveActivity],
     * [saveVerdicts], [saveSavingsLines], [saveSampleDates]): either all four commit, or none
     * do (Task 15 fix round 3, finding 2 -- corrected round 2's mistake of putting this
     * boundary on `DormancyStage.run` instead, which pinned a pooled DB connection open for the
     * entire Google fetch that method also performs; a scan's HTTP round trips can run tens of
     * seconds, and with HikariCP's default pool of 10, ten concurrent scans would exhaust the
     * pool and block every other request in the application behind them -- including the
     * status polling the two-stage paint depends on).
     *
     * [sampledDates]/[fetchedDates] joined this call in Task 19 fix round 3. An earlier round
     * of that fix wrote them via a separate `ScanJobRepository` mutator, called from
     * `ScanOrchestrator` *after* this method had already committed -- a second, later,
     * independent transaction. That reopened the exact bug the fix was meant to close, in a
     * narrower window: `GET /api/v1/seats/{id}/signals` resolves a seat's job purely by
     * whether a `dormancy_verdict` row exists (see
     * [com.licencereclaim.persistence.ScanResultRepository.latestJobIdForSeat]), not by status
     * -- so a request landing between the two commits saw committed verdicts sitting behind
     * still-null date columns, silently took the pre-fix fallback, and re-inferred `fetched`
     * from row presence for that request. Folding the write into this same transaction removes
     * that window entirely: the dates are part of what stage 2 learned, exactly as much as the
     * verdicts they describe, so they commit or roll back with them.
     *
     * This method is the transactional entry point; [saveActivity]/[saveVerdicts]/
     * [saveSavingsLines]/[saveSampleDates] each still carry their own `@Transactional`, but
     * Spring's default `REQUIRED` propagation means a call arriving already inside a
     * transaction (as these do, called from here) joins it rather than starting a new one --
     * so calling all four from this method produces exactly one physical transaction, not
     * four. That only holds because Spring's transactional advice is a proxy around the
     * *bean*: a call from outside this class into `saveScanResults` goes through the proxy and
     * opens the transaction; calls this method then makes to `saveActivity` etc. are plain
     * Kotlin method calls on `this` (self-invocation), which never go through the proxy and
     * would normally bypass transactional advice entirely -- they only participate here
     * because the OUTER call already opened a transaction before reaching them, and JDBC
     * operations join whatever transaction is already active on the current thread regardless
     * of how they were invoked. [DormancyStageAtomicityTest] proves this empirically: it stubs
     * [saveSavingsLines] (and, since fix round 3, [saveSampleDates]) to throw and asserts the
     * job ends up with zero rows across every table this method writes, which is only possible
     * if the transaction opened by this method's own annotation is what's rolling everything
     * back.
     */
    @Transactional
    fun saveScanResults(
        tenantId: UUID,
        jobId: UUID,
        signalsBySeat: Map<UUID, List<ActivitySignal>>,
        verdicts: List<DormancyVerdict>,
        lines: List<PricedLicence>,
        realisableNow: Boolean,
        sampledDates: List<LocalDate>,
        fetchedDates: List<LocalDate>,
        partialDates: List<LocalDate>,
        optionalSignalsDropped: Boolean = false,
    ) {
        // Row-locks the job for the rest of this transaction, so the reaper's mark-and-clear
        // and this save serialise: either the reaper failed the job first and nothing is
        // written here, or this commits first and the reaper's clear removes it with the mark.
        jdbc.lockJobInFlight(tenantId, jobId)
        saveActivity(tenantId, jobId, signalsBySeat)
        saveVerdicts(tenantId, jobId, verdicts)
        saveSavingsLines(tenantId, jobId, lines, realisableNow)
        saveSampleDates(tenantId, jobId, sampledDates, fetchedDates, partialDates)
        saveSignalSet(tenantId, jobId, optionalSignalsDropped)
    }

    /**
     * Spec 2026-11-19 §1: whether [jobId] read the optional signals, and whether that differs from the finished scan that
     * started before it (ruling 165). Called from [saveScanResults], in its transaction.
     */
    @Transactional
    fun saveSignalSet(tenantId: UUID, jobId: UUID, optionalSignalsDropped: Boolean) {
        val updated = jdbc.sql(
            """update scan_job j set optional_signals_dropped = ?,
                 signal_set_changed = coalesce((
                   select coalesce(p.optional_signals_dropped, true) <> ? from scan_job p
                   where p.tenant_id = j.tenant_id and p.id <> j.id and p.status in ('COMPLETE', 'PARTIAL') and p.started_at < j.started_at
                   order by p.started_at desc limit 1), false)
               where j.id = ? and j.tenant_id = ?""",
        ).params(optionalSignalsDropped, optionalSignalsDropped, jobId, tenantId).update()
        if (updated != 1) throw TenantMismatchException(jobId, tenantId)
    }

    /** Spec 2026-11-19 §2: per seat [jobId] judged, the two booleans its roster read; a seat Google sent neither for is absent. */
    fun signInFacts(tenantId: UUID, jobId: UUID): Map<UUID, SignInFact> =
        jdbc.sql(
            """select dv.seat_id, dv.agreed_to_terms, dv.change_password_at_next_login, $ANY_USE_SIGNAL_ON_SCAN as any_use
               from dormancy_verdict dv
               where dv.tenant_id = ? and dv.scan_job_id = ?
                 and (dv.agreed_to_terms is not null or dv.change_password_at_next_login is not null)""",
        ).params(tenantId, jobId).query { rs, _ ->
            rs.getObject("seat_id", UUID::class.java) to SignInFact(
                rs.getObject("agreed_to_terms") as Boolean?, rs.getObject("change_password_at_next_login") as Boolean?, rs.getBoolean("any_use"),
            )
        }.list().toMap()

    /**
     * Seats [jobId] judged ACTIVE only through a mail-app signal (spec 2026-11-19 §1): at least one inside the window, and
     * no other use signal inside it. The window is the engine's: from the snapshot date minus the verdict's threshold, at
     * UTC midnight. A seat ACTIVE because it is newer than the window is not one: the keys did not decide it.
     */
    fun mailAppOnlyActiveSeats(tenantId: UUID, jobId: UUID): Set<UUID> {
        val mailApp = ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS.toTypedArray()
        val passive = ActivitySignalMapper.PASSIVE_SIGNAL_KEYS.toTypedArray()
        val windowStart = "((j.usage_snapshot_date - dv.threshold_days)::timestamp at time zone 'UTC')"
        return jdbc.sql(
            """select dv.seat_id from dormancy_verdict dv
               join scan_job j on j.id = dv.scan_job_id and j.tenant_id = dv.tenant_id
               where dv.tenant_id = ? and dv.scan_job_id = ? and dv.state = 'ACTIVE' and j.usage_snapshot_date is not null
                 and dv.determining_signal is distinct from 'accounts:creation_time'
                 and exists (select 1 from seat_activity a where a.tenant_id = dv.tenant_id and a.scan_job_id = dv.scan_job_id
                             and a.seat_id = dv.seat_id and a.signal_key = any(?::text[]) and a.last_active_at >= $windowStart)
                 and not exists (select 1 from seat_activity a where a.tenant_id = dv.tenant_id and a.scan_job_id = dv.scan_job_id
                                 and a.seat_id = dv.seat_id and a.signal_key <> all(?::text[]) and a.signal_key <> all(?::text[])
                                 and a.last_active_at >= $windowStart)""",
        ).params(tenantId, jobId, mailApp, mailApp, passive).query(UUID::class.java).list().toSet()
    }

    /**
     * Task 19 fix round 3: persists the facts
     * [com.licencereclaim.scan.ReclamationCalculator.calculate] actually computed for this job
     * -- every date it intended to sample, and every one of those it actually fetched. Called
     * last from [saveScanResults], inside that method's transaction, deliberately -- see
     * [saveScanResults]'s own KDoc for why an earlier version calling this from a separate,
     * later transaction was a bug, not a simplification.
     *
     * `GET /api/v1/seats/{id}/signals` ([com.licencereclaim.api.SeatController.signalsForSeat])
     * reads these instead of re-deriving [sampledDates] from
     * [com.licencereclaim.scan.ReclamationCalculator.sampleDates] (which only stays correct
     * for a historical job as long as that formula never changes) or inferring [fetchedDates]
     * from `seat_activity` row presence (which is wrong for a seat a fetched report simply
     * said nothing about).
     *
     * [partialDates] (V22) are the fetched dates Google flagged as only partly landed: real
     * activity, but no proof of idleness (see [com.licencereclaim.google.UsageAvailability]).
     *
     * [require] guards the invariants this data must hold -- `partialDates ⊆ fetchedDates ⊆
     * sampledDates`. A job is [com.licencereclaim.persistence.ScanStatus.PARTIAL] exactly when
     * some sampled date is missing from `fetchedDates` or present in `partialDates` (see
     * [com.licencereclaim.dormancy.DormancyEngine]'s own `completeDates.containsAll(sampledDates)`
     * check). They hold today only because [com.licencereclaim.scan.DormancyStage] is this
     * method's one caller and always passes subsets; the guard exists so a future second
     * caller cannot violate them silently.
     *
     * Carries no status predicate of its own (unlike [markFinished][ScanJobRepository.markFinished]/
     * [markRosterReady][ScanJobRepository.markRosterReady]/[markFailed][ScanJobRepository.markFailed]
     * on [ScanJobRepository]) because it only ever needs to happen once, as part of
     * [saveScanResults], with no lost-race case to ignore the way a status transition has. An
     * affected-row count other than 1 is therefore unambiguous -- the row does not belong to
     * [tenantId] at all -- so this throws [TenantMismatchException] directly.
     */
    @Transactional
    fun saveSampleDates(
        tenantId: UUID,
        jobId: UUID,
        sampledDates: List<LocalDate>,
        fetchedDates: List<LocalDate>,
        partialDates: List<LocalDate>,
    ) {
        require(sampledDates.containsAll(fetchedDates)) {
            "fetchedDates must be a subset of sampledDates -- fetchedDates contained " +
                "${fetchedDates - sampledDates.toSet()} which sampledDates did not"
        }
        require(fetchedDates.containsAll(partialDates)) {
            "partialDates must be a subset of fetchedDates -- partialDates contained " +
                "${partialDates - fetchedDates.toSet()} which fetchedDates did not"
        }
        val updated = jdbc.sql(
            """update scan_job set sampled_dates = ?, fetched_dates = ?, partial_dates = ?
               where id = ? and tenant_id = ?""",
        ).params(
            sampledDates.map(Date::valueOf).toTypedArray(),
            fetchedDates.map(Date::valueOf).toTypedArray(),
            partialDates.map(Date::valueOf).toTypedArray(),
            jobId, tenantId,
        ).update()
        if (updated != 1) throw TenantMismatchException(jobId, tenantId)
    }

    /**
     * Clears stage 2's result rows for one job, in one transaction. The counterpart to
     * [saveActivity]/[saveVerdicts]/[saveSavingsLines] for the failure path: `ScanOrchestrator`
     * calls this before `markFailed` so a job the system calls FAILED never has a complete
     * result set sitting behind it, regardless of whether the failure happened mid-save (a
     * DormancyStage transaction rollback already handles that case) or afterwards, in the
     * orchestrator's own status transition (`markFinished` throwing after a fully successful
     * save does not -- this is the case this method exists for).
     *
     * Deliberately scoped to stage 2's tables and the optional stages' -- `seat_licence` and
     * `scan_job`'s roster figures are stage 1's, and a stage-1-complete, stage-2-failed job
     * legitimately keeps them: the committed-spend figure they represent was correctly computed,
     * and Rule 8 (no change without the admin's approval) governs the customer's Google licences, not our own stale result
     * rows. `scan_evidence` stays too: it is the record of what Google answered, failure or not.
     * Every optional stage's rows go (audit 2026-10-10, finding 5): forwarding and edition rows
     * used to survive a FAILED job.
     */
    @Transactional
    fun deleteResults(tenantId: UUID, jobId: UUID) {
        // Spec 2026-11-19 (admin log) §1.3: the scan's read goes; its events stay, being Google's facts, not the scan's judgement.
        jdbc.sql("delete from admin_log_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        // Spec 2026-11-20: the admin-account, mail DNS and customer-report reads are the scan's results too.
        jdbc.sql("delete from admin_account_fact where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from admin_account_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from mail_dns_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from authorized_app where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from customer_report_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        // Settings audit spec §1.6: the security reads are the scan's results too.
        SecurityReadRepository.deleteRows(jdbc, tenantId, jobId)
        // Drive sharing spec §4.5: the Drive read and its per-owner counts are the scan's results too.
        DriveSharingRepository.deleteRows(jdbc, tenantId, jobId)
        // Token log spec §4: the token read and its per-app counts are the scan's results too.
        TokenLogRepository.deleteRows(jdbc, tenantId, jobId)
        // Alert center spec §4: the alert read and its alerts are the scan's results too.
        AlertCenterRepository.deleteRows(jdbc, tenantId, jobId)
        // Mobile devices spec §4: the device read and its rows are the scan's results too.
        MobileDeviceRepository.deleteRows(jdbc, tenantId, jobId)
        // Groups audit spec §3: the groups read and its per-group rows are the scan's results too.
        GroupsAuditRepository.deleteRows(jdbc, tenantId, jobId)
        jdbc.sql("delete from mail_forwarding where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from forwarding_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from edition_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        // The AI seat view is a result of the scan too: a FAILED job must not keep one behind it.
        jdbc.sql("delete from ai_seat where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
        jdbc.sql("delete from seat_hygiene where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from hygiene_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from seat_leaver_storage where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from addon_licence where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from addon_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from ai_scan where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
        jdbc.sql("delete from seat_activity where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
        jdbc.sql("delete from dormancy_verdict where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
        jdbc.sql("delete from savings_line where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).update()
    }

    /**
     * How many seats this scan judged **ACTIVE** that a last-login-only tool would have called
     * dormant and told the admin to reclaim.
     *
     * **This is the product's central claim, expressed as a number instead of a slogan.**
     * CLAUDE.md Rule 2 says dormancy is Reports API activity, not last-login; every competitor
     * checked (G License Manager, Reach Seats, Inactive User Inventory) decides from
     * `lastLoginTime` alone. That difference is invisible in a savings total -- a rival can
     * always claim a bigger one -- but it is perfectly visible here: these are seats their
     * method gets **wrong**, and reclaiming one takes a working account away from someone who
     * is using it.
     *
     * **The definition, deliberately conservative.** A seat counts only when *both* hold:
     * - this scan's verdict is [com.licencereclaim.dormancy.DormancyState.ACTIVE] **and it has
     *   a recorded `last_activity_at`** -- i.e. we hold an actual signal showing use, not merely
     *   an absence of grounds to call it dormant; and
     * - its `last_login_time` is null, or older than its own verdict's threshold measured back
     *   from the usage snapshot date -- i.e. last-login alone would have placed it outside the
     *   window.
     *
     * A null `last_login_time` counts because that is the strongest form of the case: a seat
     * with no recorded login at all, kept alive by a phone that never signs out again, is one
     * a last-login tool cannot help but flag.
     *
     * **Two categories are deliberately excluded, and both exclusions cost us a bigger number.**
     * - `UNKNOWN` seats: absence of data. We do not know they are in use, and calling a rival
     *   wrong about a seat we cannot judge is the same dishonesty in reverse.
     * - **Too-new seats** -- ACTIVE only because they are younger than the window, with no
     *   activity signal at all. A last-login tool genuinely would flag a ten-day-old new hire
     *   who has not signed in yet, and that is a real harm, but "this seat is in use" is not a
     *   claim we can evidence for them (Rule 9). In the fixture this is the difference between
     *   7 and 4; the honest number is 4. If the new-hire case is worth surfacing, it deserves
     *   its own line with its own wording, not a quiet inflation of this one.
     *
     * Returns 0 for a job with no `usage_snapshot_date` -- one that has not reached stage 2
     * has no verdicts to compare, and 0 there means "nothing to say yet", which the dashboard
     * renders as absent rather than as a claim of zero divergence.
     *
     * The predicate itself lives in [LAST_LOGIN_MISLEADING] and is shared, verbatim, with
     * [seatRows]/[seatRowCount]'s filter and per-row flag. That is the point: the dashboard's
     * "4 seats" and the seat list's filtered rows are the same SQL, so they cannot drift apart
     * the way this project's cross-screen rules have twice before.
     */
    fun lastLoginMisleadingCount(tenantId: UUID, jobId: UUID): Int =
        jdbc.sql(
            """select count(*)
               from dormancy_verdict dv
               join seat s on s.id = dv.seat_id and s.tenant_id = dv.tenant_id
               join scan_job j on j.id = dv.scan_job_id and j.tenant_id = dv.tenant_id
               where dv.tenant_id = ? and dv.scan_job_id = ? and $LAST_LOGIN_MISLEADING""",
        ).params(tenantId, jobId).query(Int::class.java).single()

    fun verdicts(tenantId: UUID, jobId: UUID): List<DormancyVerdict> =
        jdbc.sql(
            """select seat_id, state, last_activity_at, days_inactive, threshold_days,
                      determining_signal, confidence, suspended
               from dormancy_verdict
               where tenant_id = ? and scan_job_id = ?
               order by seat_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            DormancyVerdict(
                seatId = rs.getObject("seat_id", UUID::class.java),
                state = DormancyState.valueOf(rs.getString("state")),
                lastActivityAt = rs.getTimestamp("last_activity_at")?.toInstant(),
                daysInactive = rs.getInt("days_inactive").let { if (rs.wasNull()) null else it },
                thresholdDays = rs.getInt("threshold_days"),
                determiningSignal = rs.getString("determining_signal"),
                confidence = Confidence.valueOf(rs.getString("confidence")),
                suspended = rs.getBoolean("suspended"),
            )
        }.list()

    fun savingsLines(tenantId: UUID, jobId: UUID): List<PricedLicence> =
        jdbc.sql(
            """select seat_id, sku_id, monthly_amount_minor, currency, price_provenance
               from savings_line
               where tenant_id = ? and scan_job_id = ?
               order by seat_id, sku_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            val minor = rs.getLong("monthly_amount_minor").let { if (rs.wasNull()) null else it }
            PricedLicence(
                seatId = rs.getObject("seat_id", UUID::class.java),
                skuId = rs.getString("sku_id"),
                monthlyAmount = minor?.let { Money(it, Currency.valueOf(rs.getString("currency").trim())) },
                provenance = PriceProvenance.valueOf(rs.getString("price_provenance")),
            )
        }.list()

    /** Most recent `priced_at` across [jobId]'s `savings_line` rows -- null when the job has
     *  none yet (QUEUED/ROSTER_READY, or a COMPLETE/PARTIAL job whose dormant seats produced
     *  zero savings lines). Surfaces on [com.licencereclaim.api.dto.SavingsDto.pricedAt] so a
     *  dashboard left open across a price override
     *  ([com.licencereclaim.scan.SavingsRecomputeService]) can tell a recomputed figure from a
     *  stale one. Every recompute replaces the job's entire `savings_line` set (delete-then-
     *  insert -- see [saveSavingsLines]), so every row's `priced_at` -- and therefore this max
     *  -- moves forward on every override, whether or not it touched the seat/SKU in question. */
    /** Google's own name for every SKU held in this scan, by SKU id -- for surfaces a reader
     *  outside the app sees (the PDF report), where a bare `1010020028` means nothing. */
    fun skuNames(tenantId: UUID, jobId: UUID): Map<String, String> =
        jdbc.sql(
            """select distinct sku_id, sku_name from seat_licence where tenant_id = ? and scan_job_id = ?
               union select distinct sku_id, sku_name from addon_licence where tenant_id = ? and scan_job_id = ?""",
        )
            .params(tenantId, jobId, tenantId, jobId)
            .query { rs, _ -> rs.getString("sku_id") to rs.getString("sku_name") }
            .list()
            .toMap()

    /** Google's name for every SKU this tenant's scans have seen, the most recent scan's wording winning. */
    fun skuNamesForTenant(tenantId: UUID): Map<String, String> =
        jdbc.sql(
            """select distinct on (sl.sku_id) sl.sku_id, sl.sku_name
               from (select sku_id, sku_name, scan_job_id from seat_licence where tenant_id = ?
                     union all select sku_id, sku_name, scan_job_id from addon_licence where tenant_id = ?) sl
               join scan_job j on j.id = sl.scan_job_id
               order by sl.sku_id, j.started_at desc nulls last""",
        )
            .params(tenantId, tenantId)
            .query { rs, _ -> rs.getString("sku_id") to rs.getString("sku_name") }
            .list()
            .toMap()

    fun maxPricedAt(tenantId: UUID, jobId: UUID): Instant? =
        jdbc.sql("select max(priced_at) as max_priced_at from savings_line where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId)
            .query { rs, _ -> rs.getTimestamp("max_priced_at")?.toInstant() }
            .list()
            .firstOrNull()

    /**
     * This seat's own `seat_activity` rows for [jobId] -- the reader behind
     * `GET /api/v1/seats/{id}/signals` (Rule 9's evidence drawer, Task 19). Batch 2 left
     * `seat_activity` write-only; this is what ends that.
     *
     * Joined to `dormancy_verdict` so a row is only ever returned for a seat this job actually
     * judged -- [saveScanResults] writes both tables in the same transaction, so in practice
     * the two never diverge, but the join makes that invariant explicit rather than assumed.
     *
     * `seat_activity` holds a row only for a `(seat, date)` pair the pipeline actually fetched
     * and where the seat appeared in that report (see
     * [com.licencereclaim.scan.ReclamationCalculator]'s `fetched` set and
     * [com.licencereclaim.google.ActivitySignalMapper.map]) -- a sampled date with no rows here
     * is therefore never fetched, or fetched but this seat was absent from it. Reconciling that
     * against the job's full sample-date set, and rendering the gap honestly as `fetched =
     * false` rather than as a fetched-but-empty date, is
     * [com.licencereclaim.api.SeatController.signalsForSeat]'s job, not this method's -- it
     * returns exactly the rows that exist, ordered by `report_date, signal_key`.
     */
    fun signalsForSeat(tenantId: UUID, seatId: UUID, jobId: UUID): List<SeatSignalRow> =
        jdbc.sql(
            """select sa.signal_key, sa.report_date, sa.last_active_at
               from seat_activity sa
               join dormancy_verdict dv
                 on dv.tenant_id = sa.tenant_id and dv.scan_job_id = sa.scan_job_id and dv.seat_id = sa.seat_id
               where sa.tenant_id = ? and sa.scan_job_id = ? and sa.seat_id = ?
               order by sa.report_date, sa.signal_key""",
        ).params(tenantId, jobId, seatId).query { rs, _ ->
            SeatSignalRow(
                signalKey = rs.getString("signal_key"),
                reportDate = rs.getDate("report_date").toLocalDate(),
                lastActiveAt = rs.getTimestamp("last_active_at")?.toInstant(),
            )
        }.list()

    /**
     * The most recent job for which this seat carries a dormancy verdict -- i.e. the run that
     * actually judged this seat, as opposed to [ScanJobRepository.latest] which is the most
     * recent job for the tenant regardless of whether that job ever reached stage 2. Used by
     * `GET /api/v1/seats/{id}/evidence` (Rule 9): a seat scanned by an older job whose more
     * recent rescan is still only ROSTER_READY must still resolve to the job that produced its
     * current verdict, not to no evidence at all.
     */
    /**
     * [jobId] when it belongs to [tenantId] and judged [seatId], else null. What the evidence
     * drawer asks for (audit B4): the scan the table row came from, which must not silently
     * become the latest one when a rescan finishes while the screen is open.
     */
    fun jobIdIfItJudgedSeat(tenantId: UUID, seatId: UUID, jobId: UUID): UUID? =
        jdbc.sql("select scan_job_id from dormancy_verdict where tenant_id = ? and seat_id = ? and scan_job_id = ?")
            .params(tenantId, seatId, jobId).query(UUID::class.java).optional().orElse(null)

    /** Seats with at least one never-used licence (AI insights spec §2.3): the keys of
     *  [neverUsedSeatSkus], so the count and the seat list's `neverUsed` filter agree. */
    fun neverUsedSeatIds(tenantId: UUID, jobId: UUID): Set<UUID> = neverUsedSeatSkus(tenantId, jobId).keys

    /** The never-used (seat, SKU) pairs themselves (spec §2.3), grouped by seat. A seat's other
     *  licences, still inside their grace period, are not included: only these are priced. */
    fun neverUsedSeatSkus(tenantId: UUID, jobId: UUID): Map<UUID, Set<String>> =
        jdbc.sql(
            """select dv.seat_id, sl.sku_id from dormancy_verdict dv
               join scan_job j on j.id = dv.scan_job_id and j.tenant_id = dv.tenant_id
               join seat_licence sl on sl.scan_job_id = dv.scan_job_id and sl.seat_id = dv.seat_id
               where dv.tenant_id = ? and dv.scan_job_id = ? and $NEVER_USED_SEAT and $NEVER_USED_LICENCE""",
        ).params(tenantId, jobId)
            .query { rs, _ -> rs.getObject("seat_id", UUID::class.java) to rs.getString("sku_id") }
            .list()
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet() }

    /** Whether [jobId] holds the whole usage window, the condition [neverUsedSeatSkus] claims "never used" on. */
    fun usageEvidenceComplete(tenantId: UUID, jobId: UUID): Boolean =
        jdbc.sql("select $EVIDENCE_COMPLETE from scan_job j where j.tenant_id = ? and j.id = ?").params(tenantId, jobId)
            .query { rs, _ -> rs.getBoolean(1) }.optional().orElse(false)

    /**
     * Spec 2026-11-20 §1.2 (`NEVER_USED`): each (seat, SKU) [jobId] holds, with when it was first seen ([LICENCE_FIRST_SEEN], the
     * licence half of never-used), so the answer's "not yet" and "licensed since" use the very bound the filter does.
     */
    fun licenceFirstSeen(tenantId: UUID, jobId: UUID): Map<Pair<UUID, String>, Instant> =
        jdbc.sql("select sl.seat_id, sl.sku_id, $LICENCE_FIRST_SEEN as first_seen from seat_licence sl where sl.tenant_id = ? and sl.scan_job_id = ?")
            .params(tenantId, jobId)
            // A scan with no start time never qualifies in NEVER_USED_LICENCE either (null compares as unknown): left out, never a guess.
            .query { rs, _ -> rs.getTimestamp("first_seen")?.let { (rs.getObject("seat_id", UUID::class.java) to rs.getString("sku_id")) to it.toInstant() } }
            .list().filterNotNull().toMap()

    fun latestJobIdForSeat(tenantId: UUID, seatId: UUID): UUID? =
        jdbc.sql(
            """select dv.scan_job_id
               from dormancy_verdict dv
               join scan_job sj on sj.id = dv.scan_job_id and sj.tenant_id = dv.tenant_id
               where dv.tenant_id = ? and dv.seat_id = ?
               order by sj.started_at desc
               limit 1""",
        ).params(tenantId, seatId).query(UUID::class.java).optional().orElse(null)

    /**
     * One row per seat judged by [jobId], joined to the seat's identity columns -- the reader
     * [GET /api/v1/scans/{id}/seats] needs and that neither [verdicts] (no email/org unit) nor
     * [SeatRepository] (no per-job state) can answer alone.
     *
     * Deterministically ordered by `primary_email, seat_id` -- an unordered paginated list
     * would repeat and drop rows across pages under Postgres' undefined ordering guarantee for
     * an ORDER-BY-less query.
     *
     * [skuIds] and the savings figure are looked up separately, scoped to [jobId] but not to
     * the page's seat ids, and merged here in Kotlin rather than joined in one aggregating SQL
     * query -- at this product's scale (a few hundred seats, the whole point of the
     * zero-friction promise) that is one cheap extra read per page, not a query plan the admin
     * would ever notice, and it avoids binding a Postgres array parameter through JdbcClient
     * for a page-scoped `= any(?)` filter.
     */
    fun seatRows(
        tenantId: UUID,
        jobId: UUID,
        state: DormancyState?,
        limit: Int,
        offset: Int,
        lastLoginMisleadingOnly: Boolean = false,
        atRiskOnly: Boolean = false,
        neverUsedOnly: Boolean = false,
        suspended: Boolean? = null,
        atRiskBy: LocalDate? = null,
        licensed: Boolean? = null,
        neverSignedInOnly: Boolean = false,
    ): List<SeatRow> {
        val filter = SeatFilter(state, lastLoginMisleadingOnly, atRiskOnly, neverUsedOnly, suspended, atRiskBy, licensed, neverSignedInOnly)
        val params = listOf(tenantId, jobId) + filter.params + listOf(limit, offset)
        // Filtered on never-used, every row already passed [NEVER_USED]: not evaluated a second time.
        val neverUsedColumn = if (neverUsedOnly) "true" else "coalesce($NEVER_USED, false)"
        val base = jdbc.sql(
            """select s.id as seat_id, s.primary_email, s.org_unit_path,
                      dv.state, dv.confidence, dv.suspended, dv.days_inactive, dv.last_activity_at,
                      dv.determining_signal,
                      coalesce($LAST_LOGIN_MISLEADING, false) as last_login_misleading,
                      $neverUsedColumn as never_used,
                      coalesce($NEVER_SIGNED_IN, false) as never_signed_in
               from dormancy_verdict dv
               join seat s on s.id = dv.seat_id and s.tenant_id = dv.tenant_id
               join scan_job j on j.id = dv.scan_job_id and j.tenant_id = dv.tenant_id
               where dv.tenant_id = ? and dv.scan_job_id = ?${filter.where}
               order by s.primary_email, s.id
               limit ? offset ?""",
        ).params(*params.toTypedArray()).query { rs, _ ->
            BaseSeatRow(
                seatId = rs.getObject("seat_id", UUID::class.java),
                primaryEmail = rs.getString("primary_email"),
                orgUnitPath = rs.getString("org_unit_path"),
                state = DormancyState.valueOf(rs.getString("state")),
                confidence = Confidence.valueOf(rs.getString("confidence")),
                suspended = rs.getBoolean("suspended"),
                daysInactive = rs.getInt("days_inactive").let { if (rs.wasNull()) null else it },
                lastActivityAt = rs.getTimestamp("last_activity_at")?.toInstant(),
                determiningSignal = rs.getString("determining_signal"),
                lastLoginMisleading = rs.getBoolean("last_login_misleading"),
                neverUsed = rs.getBoolean("never_used"),
                neverSignedIn = rs.getBoolean("never_signed_in"),
            )
        }.list()
        if (base.isEmpty()) return emptyList()

        val skusBySeat = skuIdsByJob(tenantId, jobId)
        val savingsBySeat = savingsAggByJob(tenantId, jobId)
        return base.map { row ->
            val savings = savingsBySeat[row.seatId]
            SeatRow(
                seatId = row.seatId,
                primaryEmail = row.primaryEmail,
                orgUnitPath = row.orgUnitPath,
                state = row.state,
                confidence = row.confidence,
                suspended = row.suspended,
                daysInactive = row.daysInactive,
                lastActivityAt = row.lastActivityAt,
                determiningSignal = row.determiningSignal,
                skuIds = skusBySeat[row.seatId].orEmpty(),
                monthlyAmountMinor = savings?.totalMinor,
                provenance = savings?.provenance,
                // A seat with no savings_line rows at all (ACTIVE/UNKNOWN -- see this method's
                // own KDoc) has nothing omitted to report, same as monthlyAmountMinor/
                // provenance above being null for that case: 0, not a fabricated signal.
                unpricedSkuCount = savings?.unpricedCount ?: 0,
                lastLoginMisleading = row.lastLoginMisleading,
                neverUsed = row.neverUsed,
                neverSignedIn = row.neverSignedIn,
            )
        }
    }

    fun seatRowCount(
        tenantId: UUID,
        jobId: UUID,
        state: DormancyState?,
        lastLoginMisleadingOnly: Boolean = false,
        atRiskOnly: Boolean = false,
        neverUsedOnly: Boolean = false,
        suspended: Boolean? = null,
        atRiskBy: LocalDate? = null,
        licensed: Boolean? = null,
        neverSignedInOnly: Boolean = false,
    ): Int {
        val filter = SeatFilter(state, lastLoginMisleadingOnly, atRiskOnly, neverUsedOnly, suspended, atRiskBy, licensed, neverSignedInOnly)
        val params = arrayOf(tenantId, jobId, *filter.params.toTypedArray())
        return jdbc.sql(
            """select count(*)
               from dormancy_verdict dv
               join seat s on s.id = dv.seat_id and s.tenant_id = dv.tenant_id
               join scan_job j on j.id = dv.scan_job_id and j.tenant_id = dv.tenant_id
               where dv.tenant_id = ? and dv.scan_job_id = ?${filter.where}""",
        ).params(*params).query(Int::class.java).single()
    }

    /**
     * The seat-list filters as one `and ...` clause plus its bind parameters, in order, so
     * [seatRows] and [seatRowCount] can never filter differently. [suspended] narrows to
     * `dv.suspended = ?` (the brief's suspended/enabled split of DORMANT); [licensed] to seats
     * holding at least one licence in this scan, or none ([HOLDS_LICENCE]: the brief's
     * "suspended, still licensed" action counts only those with something to release);
     * [atRiskBy] narrows to at-risk seats projected dormant on or before that date
     * ([AT_RISK_BY], the SQL twin of [com.licencereclaim.insight.AtRisk.beforeRenewal]).
     */
    private class SeatFilter(
        state: DormancyState?, lastLoginMisleadingOnly: Boolean, atRiskOnly: Boolean, neverUsedOnly: Boolean,
        suspended: Boolean?, atRiskBy: LocalDate?, licensed: Boolean? = null, neverSignedInOnly: Boolean = false,
    ) {
        val where: String = buildString {
            if (state != null) append(" and dv.state = ?")
            if (suspended != null) append(" and dv.suspended = ?")
            if (licensed == true) append(" and $HOLDS_LICENCE")
            if (licensed == false) append(" and not $HOLDS_LICENCE")
            if (lastLoginMisleadingOnly) append(" and $LAST_LOGIN_MISLEADING")
            if (atRiskOnly) append(" and $AT_RISK")
            if (atRiskBy != null) append(" and $AT_RISK_BY")
            if (neverUsedOnly) append(" and $NEVER_USED")
            if (neverSignedInOnly) append(" and $NEVER_SIGNED_IN")
        }
        val params: List<Any> = listOfNotNull(state?.name, suspended, atRiskBy)
    }

    /** Whether [seatId] held at least one licence in [jobId] -- the same [HOLDS_LICENCE] predicate
     *  the seat list's `licensed` filter uses, so a seat's "why" and the list cannot disagree. */
    fun holdsLicence(tenantId: UUID, jobId: UUID, seatId: UUID): Boolean =
        jdbc.sql(
            """select exists (select 1 from seat_licence sl
                              where sl.tenant_id = ? and sl.scan_job_id = ? and sl.seat_id = ?)""",
        ).params(tenantId, jobId, seatId).query(Boolean::class.java).single()

    /** The Licensing product the scan saw [skuId] under for [seatId]: the write path needs both ids. */
    fun licenceProductId(tenantId: UUID, jobId: UUID, seatId: UUID, skuId: String): String? =
        jdbc.sql("select product_id from seat_licence where tenant_id = ? and scan_job_id = ? and seat_id = ? and sku_id = ?")
            .params(tenantId, jobId, seatId, skuId).query(String::class.java).optional().orElse(null)

    /** Whether one seat is one [lastLoginMisleadingCount] counts for [jobId] -- the same shared
     *  [LAST_LOGIN_MISLEADING] predicate the seat list uses, so the evidence panel's "why" and
     *  the list's flag cannot disagree. False for a seat [jobId] did not judge. */
    fun isLastLoginMisleading(tenantId: UUID, jobId: UUID, seatId: UUID): Boolean =
        jdbc.sql(
            """select coalesce($LAST_LOGIN_MISLEADING, false)
               from dormancy_verdict dv
               join seat s on s.id = dv.seat_id and s.tenant_id = dv.tenant_id
               join scan_job j on j.id = dv.scan_job_id and j.tenant_id = dv.tenant_id
               where dv.tenant_id = ? and dv.scan_job_id = ? and dv.seat_id = ?""",
        ).params(tenantId, jobId, seatId).query(Boolean::class.java).optional().orElse(false)

    private data class BaseSeatRow(
        val seatId: UUID, val primaryEmail: String, val orgUnitPath: String,
        val state: DormancyState, val confidence: Confidence, val suspended: Boolean,
        val daysInactive: Int?, val lastActivityAt: Instant?, val determiningSignal: String?,
        val lastLoginMisleading: Boolean, val neverUsed: Boolean, val neverSignedIn: Boolean,
    )

    /**
     * Public entry point onto [skuIdsByJob] for
     * [com.licencereclaim.savings.SavingsRecomputeService]: seat -> licensed SKU ids for
     * [jobId], covering every seat on the job's roster (not just dormant ones -- the caller
     * filters to dormant seats itself, same as [DormancyStage][com.licencereclaim.scan.DormancyStage]
     * did when it first wrote these `savings_line` rows). Reused rather than re-fetched from
     * Google, because a price override must not cost another round trip to Directory/Licensing
     * to take effect.
     */
    fun seatLicenceSkus(tenantId: UUID, jobId: UUID): Map<UUID, List<String>> = skuIdsByJob(tenantId, jobId)

    /**
     * Licensed users in [jobId]: distinct seats holding at least one licence, suspended ones
     * included, since Google bills them too. What billing's tier is decided on (spec §3).
     */
    fun licensedUserCount(tenantId: UUID, jobId: UUID): Int =
        jdbc.sql("select count(distinct seat_id) from seat_licence where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).query(Int::class.java).single()

    /**
     * Per seat, which of [keys] were read on a fully landed sampled date of [jobId] (first set) and
     * which showed activity on at least one date (second set) -- the shared-mailbox check's
     * evidence. A key read only on a partly landed date is not "read": its zero may be data not
     * yet published (live scan, 2026-10-13). Its activity, when it shows some, still counts.
     */
    fun signalPresence(tenantId: UUID, jobId: UUID, keys: Collection<String>): Map<UUID, Pair<Set<String>, Set<String>>> {
        if (keys.isEmpty()) return emptyMap()
        val rows = jdbc.sql(
            """select a.seat_id, a.signal_key, bool_or(a.last_active_at is not null) as active,
                      bool_or(not (a.report_date = any(coalesce(j.partial_dates, '{}'::date[])))) as read_complete
               from seat_activity a
               join scan_job j on j.id = a.scan_job_id and j.tenant_id = a.tenant_id
               where a.tenant_id = ? and a.scan_job_id = ? and a.signal_key in (${keys.joinToString(",") { "?" }})
               group by a.seat_id, a.signal_key""",
        ).params(listOf<Any>(tenantId, jobId) + keys)
            .query { rs, _ ->
                PresenceRow(rs.getObject("seat_id", UUID::class.java), rs.getString("signal_key"), rs.getBoolean("active"), rs.getBoolean("read_complete"))
            }
            .list()
        return rows.groupBy { it.seatId }.mapValues { (_, rs) ->
            rs.filter { it.readComplete }.map { it.key }.toSet() to rs.filter { it.active }.map { it.key }.toSet()
        }
    }

    private data class PresenceRow(val seatId: UUID, val key: String, val active: Boolean, val readComplete: Boolean)

    private fun skuIdsByJob(tenantId: UUID, jobId: UUID): Map<UUID, List<String>> =
        jdbc.sql(
            """select seat_id, sku_id from seat_licence
               where tenant_id = ? and scan_job_id = ?
               order by seat_id, sku_id""",
        ).params(tenantId, jobId)
            .query { rs, _ -> rs.getObject("seat_id", UUID::class.java) to rs.getString("sku_id") }
            .list()
            .groupBy({ it.first }, { it.second })

    /** [unpricedCount] is item 10 of the batch-2 fix wave: the count of this seat's licence
     *  lines that resolved to [PriceProvenance.UNPRICED]. Before it existed, a seat with one
     *  priced and one unpriced licence served [totalMinor]/[provenance] from the priced line
     *  alone -- a real number, correctly attributed, but with no signal that a second licence
     *  on the same seat was silently omitted from it. */
    private data class SeatSavingsAgg(val totalMinor: Long?, val provenance: PriceProvenance?, val unpricedCount: Int)

    /** Only lines with a non-null amount ever contribute to [SeatSavingsAgg.totalMinor] -- an
     *  UNPRICED line has none to add. [SeatSavingsAgg.provenance] is reported only when every
     *  priced line on the seat agrees; a seat with mixed provenance is ambiguous as a single
     *  value and is left null rather than picking one arbitrarily. */
    private fun savingsAggByJob(tenantId: UUID, jobId: UUID): Map<UUID, SeatSavingsAgg> =
        savingsLines(tenantId, jobId).groupBy { it.seatId }.mapValues { (_, lines) ->
            val priced = lines.filter { it.monthlyAmount != null }
            val total = priced.map { it.monthlyAmount!!.minorUnits }.fold(0L) { a, b -> a + b }.takeIf { priced.isNotEmpty() }
            val provenance = priced.map { it.provenance }.distinct().singleOrNull()
            val unpricedCount = lines.size - priced.size
            SeatSavingsAgg(total, provenance, unpricedCount)
        }

    private companion object {
        /**
         * Over alias `a` (seat_activity): the row's key is not a passive one (receiving mail is not use), from
         * [ActivitySignalMapper.PASSIVE_SIGNAL_KEYS], so [ANY_USE_SIGNAL_ON_SCAN] and [NEVER_USED_SEAT] cannot disagree on it.
         */
        private val NOT_PASSIVE: String =
            ActivitySignalMapper.PASSIVE_SIGNAL_KEYS.joinToString("") { " and a.signal_key <> '${it.replace("'", "''")}'" }

        /**
         * The ONE definition of "this seat showed any use signal on this scan", a SQL boolean expression over alias `dv`
         * (dormancy_verdict): a non-null activity row whose key is not passive (receiving mail is not use). Built from
         * [ActivitySignalMapper.PASSIVE_SIGNAL_KEYS] so a second passive key cannot leave two copies disagreeing. Used by
         * [signInFacts]; Task 8's NEVER_SIGNED_IN filter reuses it.
         */
        private val ANY_USE_SIGNAL_ON_SCAN: String =
            "exists (select 1 from seat_activity a where a.tenant_id = dv.tenant_id and a.scan_job_id = dv.scan_job_id " +
                "and a.seat_id = dv.seat_id and a.last_active_at is not null$NOT_PASSIVE)"

        /**
         * The ONE definition of "a seat a last-login-only tool would have got wrong", as a SQL
         * boolean expression over the aliases `dv` (dormancy_verdict), `s` (seat) and `j`
         * (scan_job). Used verbatim by [lastLoginMisleadingCount], by [seatRows]'s per-row flag
         * and filter, and by [seatRowCount] -- so the dashboard's count and the seat list's
         * filtered length are the same query and cannot disagree. See
         * [lastLoginMisleadingCount]'s KDoc for why each clause is there, including the two
         * deliberate exclusions (UNKNOWN seats, and too-new seats with no activity signal).
         *
         * A job with no snapshot date yields `null` for the date arithmetic; the explicit
         * `is not null` guard keeps that a clean `false` rather than a three-valued `null`.
         *
         * The last login is the one this scan's roster read, snapshotted on the verdict
         * ([saveVerdicts]), not the seat's current value, which later rosters overwrite (audit
         * 2026-10-10, finding 2). A verdict written before V18 has no snapshot and falls back to
         * the seat's value, as before.
         */
        private const val LAST_LOGIN_AT =
            "(case when dv.last_login_captured then dv.last_login_time else s.last_login_time end)"

        /** The last-login day is taken in UTC, as [AT_RISK] takes the activity day, so the
         *  comparison with the snapshot date does not depend on the session time zone. */
        const val LAST_LOGIN_MISLEADING = """(dv.state = 'ACTIVE'
                 and dv.last_activity_at is not null
                 and j.usage_snapshot_date is not null
                 and ($LAST_LOGIN_AT is null
                      or ($LAST_LOGIN_AT at time zone 'UTC')::date < j.usage_snapshot_date - dv.threshold_days))"""

        /**
         * Spec 2026-11-19 §2 (ruling 172), over alias dv: Google says nobody completed a first sign-in, the seat holds a licence
         * in this scan and is not suspended, and no use signal of this scan says otherwise ([ANY_USE_SIGNAL_ON_SCAN], negated).
         * Archived seats have no verdict. Inside the dormancy window too: no finding there, but People shows it.
         */
        val NEVER_SIGNED_IN: String
            get() = "(dv.agreed_to_terms = false and not dv.suspended and $HOLDS_LICENCE and not $ANY_USE_SIGNAL_ON_SCAN)"

        /** Over aliases dv: the seat holds at least one licence in this scan. */
        const val HOLDS_LICENCE = """exists (select 1 from seat_licence sl
                             where sl.tenant_id = dv.tenant_id and sl.scan_job_id = dv.scan_job_id and sl.seat_id = dv.seat_id)"""

        /**
         * Over alias j: every date the scan sampled was fetched, and none only partly landed (live
         * scan, 2026-10-13). Exactly the scans that finish COMPLETE, read from the stored dates so it
         * holds while the job is still being finished. A job from before the dates were stored
         * (null) does not qualify: under-claim rather than guess.
         */
        private const val EVIDENCE_COMPLETE = """(j.sampled_dates is not null and j.fetched_dates @> j.sampled_dates
                 and coalesce(cardinality(j.partial_dates), 0) = 0)"""

        /** SQL twin of [com.licencereclaim.insight.AtRiskProjector]; agreement is tested in SeatApiTest. */
        const val AT_RISK = """(dv.state = 'ACTIVE' and dv.confidence = 'HIGH'
                 and dv.last_activity_at is not null and j.usage_snapshot_date is not null
                 and (dv.last_activity_at at time zone 'UTC')::date < j.usage_snapshot_date - 30)"""

        /** [AT_RISK], projected dormant (last active day + threshold) on or before a bound date
         *  -- the SQL twin of [com.licencereclaim.insight.AtRisk.beforeRenewal]. The caller binds
         *  the renewal date, and only when it is today or later, as the Kotlin twin requires. */
        const val AT_RISK_BY = """($AT_RISK
                 and (dv.last_activity_at at time zone 'UTC')::date + dv.threshold_days <= ?)"""

        /** The seat half of never-used (AI insights spec §2.3), over aliases dv and j. ACTIVE only: a
         *  DORMANT seat is already counted as dormant, and would otherwise be counted twice.
         *  Mail received is not use (2026-10-10 audit), so a passive signal row does not clear it.
         *  "No activity at all" is only evidence when every sampled report was fetched and fully
         *  landed ([EVIDENCE_COMPLETE]): on a partial one it may be activity not yet published. */
        val NEVER_USED_SEAT: String = """(dv.state = 'ACTIVE' and not dv.suspended and dv.last_activity_at is null
                 and $EVIDENCE_COMPLETE
                 and not exists (select 1 from seat_activity a
                                 where a.scan_job_id = dv.scan_job_id and a.seat_id = dv.seat_id and a.last_active_at is not null$NOT_PASSIVE))"""

        /** Over alias sl (seat_licence): when the (seat, SKU) pair was first seen, the start of the oldest kept scan that held it. */
        const val LICENCE_FIRST_SEEN = """(select min(j2.started_at) from seat_licence sl2 join scan_job j2 on j2.id = sl2.scan_job_id
                  where sl2.tenant_id = sl.tenant_id and sl2.seat_id = sl.seat_id and sl2.sku_id = sl.sku_id)"""

        /** The licence half, over aliases sl (seat_licence), dv and j: the (seat, SKU) pair was
         *  first seen at least 30 days (exactly 720 hours: a day interval on a timestamptz would
         *  be stretched or shrunk by a DST change in the session time zone) before this scan started. */
        const val NEVER_USED_LICENCE = """($LICENCE_FIRST_SEEN <= j.started_at - interval '720 hours')"""

        /** A seat holding at least one never-used licence, over aliases dv, j: the seat-list
         *  flag and filter. Built from the same two halves as [neverUsedSeatSkus]. */
        val NEVER_USED: String = """($NEVER_USED_SEAT
                 and exists (select 1 from seat_licence sl
                             where sl.scan_job_id = dv.scan_job_id and sl.seat_id = dv.seat_id and $NEVER_USED_LICENCE))"""
    }
}

data class SeatRow(
    val seatId: UUID, val primaryEmail: String, val orgUnitPath: String,
    val state: DormancyState, val confidence: Confidence, val suspended: Boolean,
    val daysInactive: Int?, val lastActivityAt: Instant?,
    /** The signal that decided the verdict (`dormancy_verdict.determining_signal`); feeds the "why". */
    val determiningSignal: String?,
    val skuIds: List<String>, val monthlyAmountMinor: Long?, val provenance: PriceProvenance?,
    /** Item 10 of the batch-2 fix wave: the count of this seat's licences that resolved to
     *  [PriceProvenance.UNPRICED] and so are NOT included in [monthlyAmountMinor] -- a seat
     *  with one priced and one unpriced licence must be self-describing about the omission,
     *  not present a [monthlyAmountMinor] that reads as the seat's whole cost. Zero for a
     *  seat with no savings_line rows at all (ACTIVE/UNKNOWN), same as [monthlyAmountMinor]/
     *  [provenance] being null for that case -- there is nothing to have omitted. */
    val unpricedSkuCount: Int,
    /** True when this seat is one [ScanResultRepository.lastLoginMisleadingCount] counts --
     *  computed by the same shared predicate, never re-derived. */
    val lastLoginMisleading: Boolean,
    /** [ScanResultRepository.NEVER_USED]. */
    val neverUsed: Boolean,
    /** [ScanResultRepository.NEVER_SIGNED_IN]. */
    val neverSignedIn: Boolean,
)

/** One `seat_activity` row, as [ScanResultRepository.signalsForSeat] reads it back. [lastActiveAt]
 *  null means the report covered this seat but showed no interaction -- see [ActivitySignal]'s
 *  own KDoc; the same meaning carries through unchanged from write to read. */
data class SeatSignalRow(val signalKey: String, val reportDate: LocalDate, val lastActiveAt: Instant?)

/** The job was reaped or otherwise finished while its pipeline was still running. */
class JobNoLongerInFlightException(jobId: UUID) :
    RuntimeException("scan $jobId is no longer in flight; its results were not saved")

/**
 * Row-locks the job for the rest of the caller's transaction, and throws
 * [JobNoLongerInFlightException] unless it is still QUEUED or ROSTER_READY. Every save of a
 * scan's results starts with this, so it serialises with the reaper's and the shutdown hook's
 * mark-and-clear ([com.licencereclaim.scan.ScanFailureWriter]): either the job was failed first
 * and nothing is written, or the save commits first and the clear removes it with the mark.
 * Must run inside a transaction; outside one the lock would end with the statement.
 */
internal fun JdbcClient.lockJobInFlight(tenantId: UUID, jobId: UUID) {
    val inFlight = sql("select 1 from scan_job where id = ? and tenant_id = ? and status in (?, ?) for update")
        .params(jobId, tenantId, ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name)
        .query(Int::class.java).optional().isPresent
    if (!inFlight) throw JobNoLongerInFlightException(jobId)
}

/**
 * Spec 2026-11-19 §2: what one scan read of a seat's first sign-in, and whether the scan saw any use of it. A supporting
 * fact, never a verdict: activity wins ([neverSignedIn] needs none), and a contradiction is only logged.
 */
data class SignInFact(val agreedToTerms: Boolean?, val changePasswordAtNextLogin: Boolean?, val anyUseSignal: Boolean) {
    val neverSignedIn: Boolean get() = agreedToTerms == false && !anyUseSignal
    val firstPasswordNeverSet: Boolean get() = neverSignedIn && changePasswordAtNextLogin == true
    val contradiction: Boolean get() = agreedToTerms == false && anyUseSignal
}
