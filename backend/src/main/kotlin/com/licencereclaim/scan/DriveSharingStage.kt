package com.licencereclaim.scan

import com.licencereclaim.config.FeatureGates
import com.licencereclaim.drive.DriveAggregator
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.google.DriveNameRead
import com.licencereclaim.google.DriveSharingListing
import com.licencereclaim.google.DriveSharingRead
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.DriveNews
import com.licencereclaim.persistence.DriveSharingRepository
import com.licencereclaim.persistence.DriveSharingScanRecord
import com.licencereclaim.persistence.DriveUse
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.SkuCoverage
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Drive sharing spec (2026-11-21) §7.1: the `drive` audit-log read, last in the scan and isolated like every optional stage
 * ([ScanOrchestrator] calls it in its own try/catch), so it can never fail a scan. It reads the roster, the seats and this scan's
 * Drive activity (only to choose the coverage probe) and writes only its two tables: never a verdict, a savings line or a price,
 * and nothing in dormancy, pricing or the totals reads what it stores (Rule 2, ruling 675).
 *
 * Off for the tenant ([FeatureGates.driveSharing]), the stage asks Google nothing and stores nothing, so a scan is exactly what it
 * was before (ruling 676). Its one log line holds names, states, counts and codes: never an address, a domain, an id or a title.
 */
@Component
class DriveSharingStage(
    private val repo: DriveSharingRepository,
    private val seats: SeatRepository,
    private val gates: FeatureGates,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun enabled(tenant: Tenant): Boolean = gates.driveSharing(tenant)

    /** This scan's Drive use per seat and which seats it read, for choosing the probe (spec §3.4). None with the gate off. */
    fun driveUse(tenant: Tenant, job: ScanJob): DriveUse = if (enabled(tenant)) repo.driveUse(tenant.id, job.id) else DriveUse.NONE

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, roster: Roster, driveUse: DriveUse) {
        if (!enabled(tenant)) return
        val windowEnd = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val windowStart = windowStartOf(job, windowEnd)
        val emails = seats.emails(tenant.id)
        val seatIndex = DriveAggregator.seatIndex(emails)
        val own = DriveAggregator.ownDomains(tenant.primaryDomain, emails.values)
        val emailBySeat = seatIndex.entries.associate { (email, seat) -> seat to email }
        val seatsBySku: Map<String, Set<UUID>> = roster.licences.groupBy({ it.skuId }, { ReclamationCalculator.seatIdFor(tenant.id, it.userId) })
            .mapValues { it.value.toSet() }

        // Spec §3.4: at most 3 seats a SKU, latest Drive use inside the window first, for every SKU the main read left unproven.
        fun loggedSkus(owners: Set<String>): Set<String> {
            val ownerSeats = owners.mapNotNull { seatIndex[it] }.toSet()
            return seatsBySku.filterValues { s -> s.any { it in ownerSeats } }.keys
        }
        val candidates: Map<String, List<String>> = seatsBySku.toSortedMap().mapValues { (_, s) ->
            s.mapNotNull { seat -> driveUse.lastActive[seat]?.takeIf { !it.isBefore(windowStart) }?.let { seat to it } }
                .sortedWith(compareByDescending<Pair<UUID, Instant>> { it.second }.thenBy { it.first.toString() })
                .mapNotNull { emailBySeat[it.first] }.take(PROBES_PER_SKU)
        }
        val listing = client.getDriveSharingEvents(
            windowStart, DriveSharingRead.BUDGET,
            { owners -> val logged = loggedSkus(owners); candidates.filterKeys { it !in logged }.values.flatten().distinct() },
            own,
        )

        val readNames = listing.names(DriveNameRead.READ)
        val partialNames = listing.names(DriveNameRead.PARTIAL)
        val fetched = listing.refused == null && (readNames + partialNames).isNotEmpty()
        val events = listing.events.filter { it.name in readNames || it.name in partialNames }
        val aggregate = if (fetched) DriveAggregator.owners(events, seatIndex, own) else null
        val ownersSeen = events.filter { !it.ownerIsSharedDrive }.mapNotNull { it.owner }.toSet()
        val allCoverage = seatsBySku.keys.associateWith { sku ->
            when {
                !fetched -> SkuCoverage.UNREAD
                sku in loggedSkus(ownersSeen) -> SkuCoverage.LOGGED
                // Batch A review 1 (ruling 699): "nobody on it used Drive" only when every seat on it had its Drive use read.
                candidates[sku].isNullOrEmpty() -> if (seatsBySku.getValue(sku).all { it in driveUse.read }) SkuCoverage.NO_SIGNAL else SkuCoverage.UNREAD
                else -> {
                    val answers = candidates.getValue(sku).map { listing.coverageEvents[it] }
                    when {
                        answers.any { it?.ownFileSeen == true } -> SkuCoverage.LOGGED
                        answers.all { it?.read == true } -> SkuCoverage.SILENT
                        else -> SkuCoverage.UNREAD
                    }
                }
            }
        }
        // Final review 10 (ruling 753): the coverage column keeps 40 SKUs; the seats of the rest, and of no licence, are counted.
        val coverage = allCoverage.toSortedMap().entries.take(DriveSharingRepository.MAX_COVERAGE_SKUS).associate { it.key to it.value }
        val licencedSkus = roster.licences.groupBy({ it.userId }, { it.skuId })
        val uncoveredSeats = roster.users.count { u -> licencedSkus[u.id].orEmpty().let { skus -> skus.isEmpty() || skus.any { it !in coverage } } }
        val notCovered = coverage.filterValues { it == SkuCoverage.SILENT || it == SkuCoverage.UNREAD }.keys.sorted()
        val (keys, complete) = if (aggregate != null) DriveAggregator.boundary(aggregate.counted, windowEnd) else emptyList<String>() to true
        val news = if (aggregate != null) {
            DriveAggregator.news(aggregate.counted, repo.previousFetched(tenant.id, job.id), readNames, windowEnd, windowStart).copy(notCovered = notCovered)
        } else DriveNews.NONE

        val record = DriveSharingScanRecord(
            fetched = fetched,
            unavailableReason = when {
                listing.refused != null -> "${DriveSharingRead.REFUSED}:${listing.refused}"
                !fetched -> listing.reasonByName[DriveLogEvents.NAMES.first()] ?: DriveSharingRead.UNREADABLE_RESPONSE
                else -> null
            },
            windowStart = windowStart, windowEnd = windowEnd,
            read = readNames, partial = partialNames,
            unread = listing.names(DriveNameRead.UNREAD) + (DriveLogEvents.NAMES - listing.readByName.keys),
            notReadable = listing.names(DriveNameRead.NOT_READABLE),
            eventsSeen = events.size, outsideOwnerEvents = aggregate?.outsideOwnerEvents ?: 0,
            coverage = coverage, news = news, boundaryKeys = keys, boundaryComplete = complete, uncoveredSeats = uncoveredSeats,
        )
        repo.save(tenant.id, job.id, record, aggregate?.rows.orEmpty())
        logRead(tenant, job, record, listing, aggregate?.counted?.groupingBy { it.event.name }?.eachCount().orEmpty(), aggregate?.rows?.size ?: 0)
    }

    /** The read could not run (the stage threw): every name unknown on this scan, never "nothing shared". Nothing with the gate off. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        if (!enabled(tenant)) return
        val windowEnd = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        repo.save(
            tenant.id, job.id,
            DriveSharingScanRecord(
                fetched = false, unavailableReason = reason, windowStart = windowStartOf(job, windowEnd), windowEnd = windowEnd,
                read = emptySet(), partial = emptySet(), unread = DriveLogEvents.NAMES.toSet(), notReadable = emptySet(),
                eventsSeen = 0, outsideOwnerEvents = 0, coverage = emptyMap(), news = DriveNews.NONE, boundaryKeys = emptyList(), boundaryComplete = true,
            ),
            emptyList(),
        )
    }

    /** Spec §2.2: the scan's start minus 30 days, never after the read's end. */
    private fun windowStartOf(job: ScanJob, windowEnd: Instant): Instant =
        minOf(job.startedAt ?: windowEnd, windowEnd).truncatedTo(ChronoUnit.SECONDS).minus(WINDOW)

    /** Spec §4.6: one line, names, states, pages, counts and codes. */
    private fun logRead(tenant: Tenant, job: ScanJob, record: DriveSharingScanRecord, listing: DriveSharingListing, countedByName: Map<String, Int>, owners: Int) {
        val names = DriveLogEvents.NAMES.joinToString(", ") { name ->
            val state = listing.readByName[name] ?: DriveNameRead.UNREAD
            val reason = listing.reasonByName[name]?.let { " $it" } ?: ""
            "$name=$state/${listing.pagesByName[name] ?: 0}p/${countedByName[name] ?: 0}$reason"
        }
        log.info(
            "drive sharing for scan {} tenant {}: fetched={} reason={} names [{}]; coverage {}; owners={} outsideOwnerEvents={} probes={}",
            job.id, tenant.id, record.fetched, record.unavailableReason, names, record.coverage.toSortedMap(), owners, record.outsideOwnerEvents,
            listing.coverageEvents.values.groupingBy { it.reason ?: if (it.ownFileSeen) "OWN_FILE" else "NONE_OWN" }.eachCount().toSortedMap(),
        )
    }

    companion object {
        private val log = LoggerFactory.getLogger(DriveSharingStage::class.java)
        val WINDOW: Duration = Duration.ofDays(DriveSharingRead.WINDOW_DAYS)
        const val PROBES_PER_SKU = 3
        const val STAGE_ERROR = "DRIVE_SHARING_STAGE_ERROR"
    }
}
