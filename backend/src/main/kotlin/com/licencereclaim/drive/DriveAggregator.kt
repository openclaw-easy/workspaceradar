package com.licencereclaim.drive

import com.licencereclaim.google.AdminLogParameters
import com.licencereclaim.google.DriveEvent
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.persistence.DriveNews
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.DriveOwnerRow
import com.licencereclaim.persistence.DriveSharingScanRecord
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Whose row an event counts on (spec §2.3): the owner kind and its seat, null for no seat. */
data class OwnerKey(val kind: DriveOwnerKind, val seatId: UUID?)

/** An event that counts, with its kind and the row it counts on. Memory only, for one stage run. */
data class CountedEvent(val event: DriveEvent, val classified: Classified, val owner: OwnerKey) {
    override fun toString(): String = "CountedEvent(${event.name}, ${classified.kind}, ${owner.kind})"
}

/**
 * One scan's per-owner rows (spec §4.4), the events they rest on (for "new on S" and the boundary), and the events on files
 * owned outside the tenant's domains, which are someone else's and counted nowhere else.
 */
data class Aggregate(val rows: List<DriveOwnerRow>, val counted: List<CountedEvent>, val outsideOwnerEvents: Int) {
    override fun toString(): String = "Aggregate(rows=${rows.size}, counted=${counted.size}, outsideOwnerEvents=$outsideOwnerEvents)"
}

/**
 * Drive sharing spec (2026-11-21) §2.3-§2.5: from classified events to per-owner counts, and to what is new since the previous
 * read. Pure: no clock, no I/O. File ids are the per-call ordinals the client handed on; nothing here outlives the stage run.
 */
object DriveAggregator {
    private val BOUNDARY: Duration = Duration.ofHours(1)
    private val FIRST_LOOK: Duration = Duration.ofDays(7)
    private const val FOLDER = "folder"

    /** Ruling 456: the primary domain and every seat address's domain. */
    fun ownDomains(primaryDomain: String, emails: Collection<String>): Set<String> =
        (emails.mapNotNull(AdminLogParameters::domainOf) + primaryDomain.trim().lowercase().trimEnd('.')).filter { it.isNotEmpty() }.toSet()

    /** Spec §2.3: seats by address, lower-cased; an address two seats hold matches neither. */
    fun seatIndex(emails: Map<UUID, String>): Map<String, UUID> =
        emails.entries.groupBy({ it.value.trim().lowercase() }, { it.key }).filterValues { it.size == 1 }.mapValues { it.value.single() }

    /** Spec §2.3: the row an event counts on, or null for a file owned outside the tenant's domains. */
    fun ownerOf(e: DriveEvent, seats: Map<String, UUID>, ownDomains: Set<String>): OwnerKey? {
        // Ruling 693: a membership change is a shared drive's, whatever its owner fields say; keyed by who made it.
        if (e.ownerIsSharedDrive || e.name == DriveLogEvents.MEMBERSHIP) return OwnerKey(DriveOwnerKind.SHARED_DRIVE, e.actorEmail?.let { seats[it] })
        val owner = e.owner?.trim()?.lowercase() ?: return OwnerKey(DriveOwnerKind.UNMATCHED, null)
        val domain = AdminLogParameters.domainOf(owner)
        if (domain != null && domain !in ownDomains) return null
        return seats[owner]?.let { OwnerKey(DriveOwnerKind.SEAT, it) } ?: OwnerKey(DriveOwnerKind.UNMATCHED, null)
    }

    private fun fileOf(e: DriveEvent): String = e.fileRef ?: "event:${e.key}"

    fun owners(events: List<DriveEvent>, seats: Map<String, UUID>, ownDomains: Set<String>): Aggregate {
        var outsideOwners = 0
        val counted = mutableListOf<CountedEvent>()
        for (e in events.distinctBy { it.key }) {
            val c = DriveClassifier.classify(e, ownDomains) ?: continue
            val owner = ownerOf(e, seats, ownDomains)
            if (owner == null) { outsideOwners++; continue }
            counted += CountedEvent(e, c, owner)
        }
        val restricted = restrictedAgain(counted)
        val rows = counted.groupBy { it.owner }.mapNotNull { (key, list) -> row(key, list, restricted) }
            .sortedWith(compareBy({ it.kind }, { it.seatId?.toString() ?: "" }))
        return Aggregate(rows, counted, outsideOwners)
    }

    private fun row(key: OwnerKey, list: List<CountedEvent>, restricted: Set<String>): DriveOwnerRow? {
        val exposures = list.filter { it.classified.kind.exposure }
        if (exposures.isEmpty()) return null
        fun files(kind: DriveKind) = exposures.filter { it.classified.kind == kind }.map { fileOf(it.event) }.toSet()
        val fileExposures = exposures.filter { it.classified.kind != DriveKind.MEMBER_OUTSIDE }.groupBy { fileOf(it.event) }
        val openFiles = exposures.filter { it.classified.kind.openToAnyone }.map { fileOf(it.event) }.toSet()
        // Ruling 722: the folder counts over the files open to anyone, from those files' open-to-anyone events only.
        val openExposures = exposures.filter { it.classified.kind.openToAnyone }.groupBy { fileOf(it.event) }
        fun domains(kind: DriveKind) = exposures.filter { it.classified.kind == kind }.mapNotNull { it.classified.outsideDomain }.distinct().sorted()
        return DriveOwnerRow(
            kind = key.kind, seatId = key.seatId,
            publicFiles = files(DriveKind.PUBLIC).size,
            linkFiles = files(DriveKind.LINK).size,
            publishedFiles = files(DriveKind.PUBLISHED).size,
            outsideFiles = files(DriveKind.OUTSIDE).size,
            viaFolder = fileExposures.count { (_, evs) -> evs.all { it.event.name in DriveLogEvents.HIERARCHY } },
            folders = fileExposures.count { (_, evs) -> evs.any { it.event.docType == FOLDER } },
            restrictedAgain = openFiles.count { it in restricted },
            outsideMembers = exposures.filter { it.classified.kind == DriveKind.MEMBER_OUTSIDE }.mapNotNull { it.classified.memberAddress }.toSet().size,
            // Ruling 726: the domains files were shared with, and the domains of outside members, never mixed.
            outsideFileDomains = domains(DriveKind.OUTSIDE),
            moreFileDomains = 0,
            memberDomains = domains(DriveKind.MEMBER_OUTSIDE),
            moreMemberDomains = 0,
            // Final review 2: the row is dated by every change it counts, restrictions included; the finding by the open ones.
            firstAt = list.minOf { it.event.at },
            lastAt = list.maxOf { it.event.at },
            openFirstAt = exposures.filter { it.classified.kind.openToAnyone }.minOfOrNull { it.event.at },
            openLastAt = exposures.filter { it.classified.kind.openToAnyone }.maxOfOrNull { it.event.at },
            openFiles = openFiles.count { it !in restricted },
            openViaFolder = openExposures.count { (_, evs) -> evs.all { it.event.name in DriveLogEvents.HIERARCHY } },
            openFolders = openExposures.count { (_, evs) -> evs.any { it.event.docType == FOLDER } },
        )
    }

    /**
     * Spec §2.4, "since restricted again": a file made open to anyone whose latest link event, and latest publish event, that Radar
     * read is a narrowing later than every exposure of its kind. Across every counted event of the file, whoever made it, so a
     * shared drive item restricted by another person still counts. A narrowing before the exposure, or at the same instant, does not.
     */
    private fun restrictedAgain(counted: List<CountedEvent>): Set<String> =
        counted.groupBy { fileOf(it.event) }.filterValues { evs -> evs.any { it.classified.kind.openToAnyone } }.filterValues { evs ->
            val link = evs.filter { it.classified.kind in LINK_CHANNEL }
            val publish = evs.filter { it.classified.kind in PUBLISH_CHANNEL }
            listOf(link to DriveKind.NARROWED_LINK, publish to DriveKind.NARROWED_PUBLISH)
                .filter { (channel, _) -> channel.any { it.classified.kind.openToAnyone } }
                .all { (channel, narrowed) ->
                    val lastExposure = channel.filter { it.classified.kind.openToAnyone }.maxOf { it.event.at }
                    val latest = channel.maxOf { it.event.at }
                    latest.isAfter(lastExposure) && channel.filter { it.event.at == latest }.all { it.classified.kind == narrowed }
                }
        }.keys

    private val LINK_CHANNEL = setOf(DriveKind.PUBLIC, DriveKind.LINK, DriveKind.NARROWED_LINK)
    private val PUBLISH_CHANNEL = setOf(DriveKind.PUBLISHED, DriveKind.NARROWED_PUBLISH)

    /**
     * Spec §2.5: whether a counted event is new on S. After P's end it is; in P's last hour only when P's boundary is complete and
     * does not hold its key; a name P did not read, and S without P, fall back to the 7 days before S's end. Nothing after S's own
     * end is new on S: the next scan says it once (ruling 694).
     */
    fun isNew(e: DriveEvent, previous: DriveSharingScanRecord?, windowEnd: Instant): Boolean {
        if (e.at.isAfter(windowEnd)) return false
        val readInP = previous != null && (e.name in previous.read || e.name in previous.partial)
        if (!readInP) return e.at.isAfter(windowEnd.minus(FIRST_LOOK))
        val p = previous!!
        if (e.at.isAfter(p.windowEnd)) return true
        return p.boundaryComplete && e.at.isAfter(p.windowEnd.minus(BOUNDARY)) && e.key !in p.boundaryKeys
    }

    /** Spec §2.5 and §6.3: tenant-wide counts of files, outside domains and outside people new on S. Counts only. */
    fun news(counted: List<CountedEvent>, previous: DriveSharingScanRecord?, readNow: Set<String>, windowEnd: Instant, windowStart: Instant? = null): DriveNews {
        val new = counted.filter { it.classified.kind.exposure && isNew(it.event, previous, windowEnd) }
        fun files(kind: DriveKind) = new.filter { it.classified.kind == kind }.map { fileOf(it.event) }.toSet().size
        return DriveNews(
            since = since(previous, windowEnd, windowStart),
            firstLook = previous == null,
            public = files(DriveKind.PUBLIC),
            link = files(DriveKind.LINK),
            published = files(DriveKind.PUBLISHED),
            outside = files(DriveKind.OUTSIDE),
            outsideDomains = new.filter { it.classified.kind == DriveKind.OUTSIDE }.mapNotNull { it.classified.outsideDomain }.toSet().size,
            members = new.filter { it.classified.kind == DriveKind.MEMBER_OUTSIDE }.mapNotNull { it.classified.memberAddress }.toSet().size,
            incomplete = !readNow.containsAll(DriveLogEvents.NAMES),
        )
    }

    /**
     * Batch A review 5 (ruling 702): where "new on S" starts, the earliest start any name was measured from, so "since {D}" never
     * claims less than was counted: P's end, or P's last hour with a complete boundary, for a name P read; 7 days before S's end
     * for a name P did not read, and for every name on a first look. Never before S's own [windowStart] (final review 6): a P older
     * than 30 days would otherwise date "since" before anything S read.
     */
    fun since(previous: DriveSharingScanRecord?, windowEnd: Instant, windowStart: Instant? = null): Instant = DriveLogEvents.NAMES.minOf { name ->
        val p = previous?.takeIf { name in it.read || name in it.partial }
        when {
            p == null -> windowEnd.minus(FIRST_LOOK)
            p.boundaryComplete -> p.windowEnd.minus(BOUNDARY)
            else -> p.windowEnd
        }
    }.let { if (windowStart != null && it.isBefore(windowStart)) windowStart else it }

    /**
     * Spec §2.5, ruling 669: the keys of the counted exposures in S's last hour (at most 1,000), so the next scan says each once.
     * Over the cap, none is kept and the boundary is incomplete.
     */
    fun boundary(counted: List<CountedEvent>, windowEnd: Instant): Pair<List<String>, Boolean> {
        val keys = counted.filter { it.classified.kind.exposure && !it.event.at.isAfter(windowEnd) && it.event.at.isAfter(windowEnd.minus(BOUNDARY)) }
            .map { it.event.key }.distinct().sorted()
        return if (keys.size > MAX_BOUNDARY_KEYS) emptyList<String>() to false else keys to true
    }

    const val MAX_BOUNDARY_KEYS = 1000
}
