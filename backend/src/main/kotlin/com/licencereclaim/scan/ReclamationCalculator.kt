package com.licencereclaim.scan

import com.licencereclaim.dormancy.ActivitySignal
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.dormancy.SeatActivityInput
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.NoUsageDataException
import com.licencereclaim.google.RetryableGoogleException
import com.licencereclaim.google.SnapshotDateResolver
import com.licencereclaim.google.UsageAvailability
import com.licencereclaim.google.keyedByDirectoryId
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceOverride
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.pricing.SkuPrice
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsEngine
import com.licencereclaim.savings.SavingsSummary
import com.licencereclaim.savings.SeatSavings
import org.slf4j.LoggerFactory
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

data class ScanConfig(
    val tenantId: UUID,
    val thresholdDays: Int,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val overrides: Map<String, PriceOverride>,
    val listPrices: List<SkuPrice>,
)

data class ReclamationResult(
    val snapshotDate: LocalDate,
    val sampledDates: Set<LocalDate>,
    /** Dates whose report came back with rows, fully or partly landed. */
    val fetchedDates: Set<LocalDate>,
    /** The [fetchedDates] Google flagged as fully landed. A scan is COMPLETE only when this
     *  covers every sampled date; [partialDates] are the rest of [fetchedDates]. */
    val completeDates: Set<LocalDate>,
    val seats: List<SeatSavings>,
    val summary: SavingsSummary,
    /**
     * Per-seat activity signals keyed by seat id (Task 15). [ReclamationCalculator] already
     * builds these internally, keyed by Google user id, to construct each [SeatActivityInput]
     * -- but discarded them once the verdict was produced. The dormancy stage needs to persist
     * `seat_activity` rows, and re-deriving or re-fetching the signals to do so would either
     * duplicate this method's mapping logic or hit Google a second time for data already in
     * hand. Carrying the map that already exists here is the smaller change.
     */
    val signalsBySeat: Map<UUID, List<ActivitySignal>>,
) {
    /** Fetched, but Google said some applications' data had not landed. */
    val partialDates: Set<LocalDate> get() = fetchedDates - completeDates
}

/**
 * The Directory + Licensing roster a scan needs: every user and every licence assignment.
 * Stage 1 ([com.licencereclaim.scan.RosterStage]) already fetches exactly this, so stage 2
 * takes it as an input ([ReclamationCalculator.calculate]'s roster overload) instead of
 * re-fetching -- a scan hits Google for the roster once, not twice, and the committed figure
 * (stage 1) and the savings figure (stage 2) are computed from the same read rather than two
 * reads that could disagree if a licence changed between stages.
 */
data class Roster(val users: List<GoogleUser>, val licences: List<LicenceAssignment>)

/**
 * Drives one complete calculation: resolve a snapshot date, sample usage reports backwards
 * across the threshold, judge dormancy, price each licence, and qualify the total.
 *
 * Each usage report only reports interaction within its own preceding 30 days, so a threshold
 * longer than 30 days requires several sample dates. That sampling is the mechanism behind the
 * product's differentiator -- it is why dormancy here means actual activity rather than last-login.
 */
class ReclamationCalculator(
    private val client: GoogleWorkspaceClient,
    private val resolver: SnapshotDateResolver,
    private val mapper: ActivitySignalMapper,
    private val dormancyEngine: DormancyEngine,
    private val pricingEngine: PricingEngine,
    private val savingsEngine: SavingsEngine,
) {
    private val log = LoggerFactory.getLogger(ReclamationCalculator::class.java)

    /** Self-fetching path: fetches its own roster via [client]. Batch 1's
     *  [com.licencereclaim.EndToEndFixtureTest] drives the calculator directly with no
     *  separate roster stage, so this path stays -- it is the [Roster] overload below with the
     *  roster fetched inline rather than reused from a prior stage. */
    fun calculate(today: LocalDate, config: ScanConfig): ReclamationResult =
        client.listUsers().let { users ->
            calculate(today, config, Roster(users, client.listLicenceAssignments().keyedByDirectoryId(users)))
        }

    fun calculate(today: LocalDate, config: ScanConfig, roster: Roster): ReclamationResult {
        val snapshot = resolver.resolve(today)
        val sampled = sampleDates(snapshot, config.thresholdDays)
        val parameters = mapper.parameterNames()

        // A date whose fetch ultimately fails (retries exhausted -- a persistent 429/5xx, or
        // an unclassified IO failure, both surfacing as RetryableGoogleException) must be
        // DROPPED, not allowed to fail the whole job: it stays in `sampled` but never enters
        // `fetched`, which is exactly what degrades the affected seats' confidence to
        // DEGRADED (see DormancyEngine) and the job to PARTIAL (see ScanOrchestrator) --
        // rather than discarding four-fifths of a scan's evidence over one transient date. The
        // one thing that must never happen is a failed date silently looking like an
        // empty-but-successfully-fetched one: catching here only ever removes a date from
        // `fetched`, it never fabricates a report for it, so `sampled` (unaffected) still
        // proves the gap when DormancyEngine/ScanOrchestrator compare the two sets. A date
        // that plainly has no data (an empty 200, or Google's first-page 404 "not landed") is
        // unaffected by this -- it already comes back as a normal, non-throwing
        // `UsageReport(date, emptyList())` with availability NONE.
        //
        // A PARTIAL date (rows, plus Google's warning that some application has not landed) is
        // kept (live scan 2026-10-13): its activity is real and counts, but it is left out of
        // `complete`, so DormancyEngine never reads a missing activity on it as idleness and
        // the job cannot finish COMPLETE. Dropping it instead failed every scan of a domain
        // whose Gmail stayed partial for a week.
        //
        // Only RetryableGoogleException is caught -- deliberately narrower than a blanket
        // `runCatching`, which would also swallow a raw Error and a genuine parser bug
        // surfacing as PermanentGoogleException (thrown by HttpGoogleWorkspaceClient.parsePage
        // for a malformed body, or for a non-retryable 4xx such as a revoked scope mid-scan).
        // Neither of those is "Google was briefly unavailable" -- degrading confidence and
        // moving on would hide a real bug or a real permission problem behind what looks like
        // an ordinary transient blip. Both now propagate out of calculate() uncaught, which
        // ScanOrchestrator's catch-all still turns into SCAN_ERROR -- the honest outcome for a
        // failure that isn't "retry and it'll probably work".
        //
        // This must not be confused with SnapshotDateResolver.resolve's own probe above,
        // which is deliberately NOT wrapped: if not even one recent date can be resolved at
        // all, that is NoUsageDataException, and it must keep propagating to fail the whole
        // job outright -- reporting mass dormancy from a domain nothing could be fetched for
        // is the single most dangerous failure mode this product guards against.
        val reports = sampled.mapNotNull { date ->
            try {
                client.getUserUsageReport(date, parameters)
            } catch (e: RetryableGoogleException) {
                log.warn("dropping sample date {} -- fetch failed after retries were exhausted: {}", date, e.message)
                null
            }
        }.filter { it.availability != UsageAvailability.NONE }
        val fetched = reports.map { it.date }.toSet()
        val complete = reports.filter { it.availability == UsageAvailability.COMPLETE }.map { it.date }.toSet()

        // The floor SnapshotDateResolver's own probe cannot provide by itself: its probe
        // dates and parameters differ from the sample loop above, so a 5xx burst spanning
        // exactly the sample loop's window (but not the probe's) can leave `fetched` entirely
        // empty even though `resolve` above succeeded. Every seat would then be UNKNOWN --
        // not fabricated dormancy, but a scan resting on zero usage evidence presented as a
        // real result (PARTIAL) rather than the outright failure it actually is. Restores the
        // guarantee the per-date `runCatching`/try-catch above deliberately traded away:
        // "no usage data at all" still fails the job, exactly as it did before that fix.
        if (fetched.isEmpty()) {
            throw NoUsageDataException(
                "every sampled date ($sampled) failed to fetch or came back empty -- refusing to report dormancy from missing data",
            )
        }

        val signalsByUser = mutableMapOf<String, MutableList<ActivitySignal>>()
        val present = mutableSetOf<String>()
        val inSnapshot = reports.firstOrNull { it.date == snapshot }?.rows?.mapTo(HashSet()) { it.userId }
        val createdOn = roster.users.associate { it.id to it.creationTime.atZone(ZoneOffset.UTC).toLocalDate() }
        reports.forEach { report ->
            report.rows.forEach { row ->
                present += row.userId
                signalsByUser.getOrPut(row.userId) { mutableListOf() } += mapper.map(row, report.date, createdOn[row.userId])
            }
        }

        val licencesByUser = roster.licences.groupBy { it.userId }
        val signalsBySeat = mutableMapOf<UUID, List<ActivitySignal>>()

        // Archived users are never judged (audit B6): releasing an Archived User licence deletes
        // the retained mailbox and Drive, so it is not a saving. RosterStage records how many.
        val seats = roster.users.filterNot { it.archived }.map { user ->
            val seatId = seatIdFor(config.tenantId, user.id)
            val signals = signalsByUser[user.id].orEmpty()
            signalsBySeat[seatId] = signals
            val verdict = dormancyEngine.judge(
                SeatActivityInput(
                    seatId = seatId,
                    createdAt = user.creationTime,
                    suspended = user.suspended,
                    signals = signals,
                    sampledDates = sampled.toSet(),
                    fetchedDates = fetched,
                    presentInAnyReport = user.id in present,
                    // Null when the snapshot report was not fetched. The value is then unused:
                    // DormancyEngine judges every activity-dependent seat UNKNOWN (rule 4c).
                    presentInSnapshotReport = inSnapshot?.contains(user.id) ?: true,
                    completeDates = complete,
                ),
                snapshot,
                config.thresholdDays,
            )
            val priced = licencesByUser[user.id].orEmpty().map {
                pricingEngine.price(seatId, it.skuId, config.currency, config.overrides, config.listPrices, today)
            }
            SeatSavings(verdict, priced)
        }

        return ReclamationResult(
            snapshotDate = snapshot,
            sampledDates = sampled.toSet(),
            fetchedDates = fetched,
            completeDates = complete,
            seats = seats,
            summary = savingsEngine.summarise(seats, config.planType, config.renewalDate, config.currency),
            signalsBySeat = signalsBySeat,
        )
    }

    companion object {
        /**
         * The step between sampled report dates: the span of the shortest rolling signal
         * ([ActivitySignalMapper]'s 28-day Chat counts). The timestamp signals carry their own
         * date whatever report they are read from, but a rolling count only vouches for the 28
         * days ending on its report date, so sampling further apart than that leaves days no
         * report observes. Thirty-day steps did exactly that (2026-10-25 audit): a seat whose only
         * use in the window was Chat on the 28th or 29th day before a sample was judged DORMANT.
         * `SampleDatesTest` pins this to the mapper's spans.
         */
        const val SAMPLE_STEP_DAYS = 28

        /**
         * The oldest offset ever requested: six steps, which with its own 28-day span reaches
         * 195 days back and so covers the longest threshold ([DormancyEngine.MAX_THRESHOLD_DAYS],
         * 180). Well inside the 450 days Google keeps usage reports (Reports API release notes,
         * 2014-10); anything older is dropped rather than requested, because an empty report
         * would read as "no activity" and manufacture dormancy.
         */
        internal const val MAX_SAMPLE_OFFSET_DAYS = 6 * SAMPLE_STEP_DAYS

        /**
         * Stable seat id derived from the tenant and the Google user id, so repeated scans
         * agree (deterministic: the same tenant and user always yield the same seat id, which
         * is what lets a rescan update a seat row rather than duplicate it).
         *
         * The tenant is part of the hash not because two tenants' Google user ids can
         * actually collide -- they can't, Google user ids are globally unique -- but so the
         * `seat` table's own primary-key uniqueness does not quietly depend on that external
         * system's guarantee. Without it, `seat.id` uniqueness would rest entirely on a fact
         * that appears nowhere in this schema.
         */
        fun seatIdFor(tenantId: UUID, googleUserId: String): UUID =
            UUID.nameUUIDFromBytes("google-user:$tenantId:$googleUserId".toByteArray())

        /**
         * Sample dates tiling the threshold period, newest first, [SAMPLE_STEP_DAYS] apart. One
         * more than the strict minimum, so the oldest report's 28-day span always reaches past
         * the threshold's cutoff day: every day in the window is then observed by some report's
         * rolling counts, and a verdict never depends on activity falling exactly on a span
         * boundary. For the default 90-day threshold that is four dates, the number the start
         * page and llms.txt state.
         *
         * Offsets are clamped to [MAX_SAMPLE_OFFSET_DAYS] -- the sequence stays contiguous from
         * 0, but no offset beyond the bound is requested.
         */
        fun sampleDates(snapshot: LocalDate, thresholdDays: Int): List<LocalDate> {
            val windows = thresholdDays / SAMPLE_STEP_DAYS + 1
            return (0 until windows)
                .map { SAMPLE_STEP_DAYS * it }
                .filter { it <= MAX_SAMPLE_OFFSET_DAYS }
                .map { snapshot.minusDays(it.toLong()) }
        }
    }
}
