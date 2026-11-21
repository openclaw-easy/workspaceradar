package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** Drive sharing spec (2026-11-21) §2.3: whose files a `drive_sharing_owner` row counts. */
enum class DriveOwnerKind { SEAT, SHARED_DRIVE, UNMATCHED }

/**
 * Spec §3.4: whether Google's Drive log covers the own files of one SKU's accounts. Only LOGGED and NO_SIGNAL let an absence be
 * said; SILENT and UNREAD are "not covered", never "none".
 */
enum class SkuCoverage { LOGGED, SILENT, NO_SIGNAL, UNREAD }

/**
 * Spec §4.4, one `drive_sharing_owner` row. [seatId]: the owner (SEAT), the seat that changed the sharing (SHARED_DRIVE, null
 * when that was no seat), null (UNMATCHED). [outsideFileDomains]: the domains files were shared with (OUTSIDE);
 * [memberDomains]: the domains of outside people added to shared drives (MEMBER_OUTSIDE), kept apart so a row never says files
 * were shared with a member's domain (ruling 726). Domains only, never an address; each stored sorted, at most 10, the rest
 * counted in [moreFileDomains] and [moreMemberDomains]. Counts are of files (once per kind per owner), [outsideMembers] of distinct outside people.
 * [openFiles]: distinct files open to anyone (PUBLIC, LINK or PUBLISHED) and not seen restricted again, each once whatever its
 * kinds: what `DRIVE_FILES_PUBLIC` tests (Batch A review 2, ruling 700). [openViaFolder], [openFolders]: [viaFolder] and
 * [folders] over the files open to anyone only (restricted again or not, as the per-kind counts), for the review (ruling 722).
 */
data class DriveOwnerRow(
    val kind: DriveOwnerKind,
    val seatId: UUID?,
    val publicFiles: Int,
    val linkFiles: Int,
    val publishedFiles: Int,
    val outsideFiles: Int,
    val viaFolder: Int,
    val folders: Int,
    val restrictedAgain: Int,
    val outsideMembers: Int,
    val outsideFileDomains: List<String>,
    val moreFileDomains: Int,
    val memberDomains: List<String>,
    val moreMemberDomains: Int,
    val firstAt: Instant,
    val lastAt: Instant,
    val openFiles: Int,
    val openViaFolder: Int,
    val openFolders: Int,
    /** The earliest and latest open-to-anyone event (public, published or link), null when the row has none: the finding's dates. */
    val openFirstAt: Instant? = null,
    val openLastAt: Instant? = null,
)

/**
 * Spec §2.5 and §4.4, `drive_sharing_scan.news`: tenant-wide counts new on the scan, for the briefing. Counts only: no address,
 * no domain, no file. [since]: where "new" starts (the previous read's end, or 7 days back on a first look). [notCovered]: the
 * SKU ids whose coverage is SILENT or UNREAD.
 */
data class DriveNews(
    val since: Instant?,
    val firstLook: Boolean,
    val public: Int = 0,
    val link: Int = 0,
    val published: Int = 0,
    val outside: Int = 0,
    val outsideDomains: Int = 0,
    val members: Int = 0,
    val incomplete: Boolean = false,
    val notCovered: List<String> = emptyList(),
) {
    companion object {
        val NONE = DriveNews(since = null, firstLook = false)
    }
}

/**
 * Spec §4.4, one `drive_sharing_scan` row: what one scan's read of the Drive log could see. A name in none of the four sets was
 * not asked. [fetched] false: refused, unread as a whole, or the stage threw; nothing is then claimed. [boundaryKeys]: Google's
 * event keys of the counted events in the window's last hour (§2.5), never a file, owner or target.
 */
data class DriveSharingScanRecord(
    val fetched: Boolean,
    val unavailableReason: String?,
    val windowStart: Instant,
    val windowEnd: Instant,
    val read: Set<String>,
    val partial: Set<String>,
    val unread: Set<String>,
    val notReadable: Set<String>,
    val eventsSeen: Int,
    val outsideOwnerEvents: Int,
    val coverage: Map<String, SkuCoverage>,
    val news: DriveNews,
    val boundaryKeys: List<String>,
    val boundaryComplete: Boolean,
    /**
     * Final review 10 (ruling 753): roster accounts no [coverage] entry speaks for, on no licence or on a SKU past
     * [DriveSharingRepository.MAX_COVERAGE_SKUS]. Above zero, no tenant-wide "none" is claimed.
     */
    val uncoveredSeats: Int = 0,
)

/**
 * Spec §3.4, Batch A review 1: what this scan's usage report says of each seat's Drive use. [lastActive]: the latest Drive use
 * Google gave; [read]: the seats whose Drive key was read on a fully landed date. A seat in neither was not read, so "nobody on
 * this SKU used Drive" (NO_SIGNAL) is said only when every seat on it is in [read].
 */
data class DriveUse(val lastActive: Map<UUID, Instant>, val read: Set<UUID>) {
    companion object { val NONE = DriveUse(emptyMap(), emptySet()) }
}

@Repository
class DriveSharingRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate, private val mapper: ObjectMapper) {

    /**
     * The scan row and its owner rows, replacing the job's earlier ones; only while the job is in flight, under its row lock.
     * Each domain list is sorted, cut to 253 characters and capped at [MAX_DOMAINS] (the rest in its `more_*_domains`); more than
     * [MAX_BOUNDARY_KEYS] boundary keys are not kept, and the boundary is then incomplete (spec §2.5).
     */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: DriveSharingScanRecord, owners: List<DriveOwnerRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        deleteRows(jdbc, tenantId, jobId)
        val keys = scan.boundaryKeys.distinct().sorted()
        val keysKept = keys.size <= MAX_BOUNDARY_KEYS
        jdbc.sql(
            """insert into drive_sharing_scan (scan_job_id, tenant_id, fetched, unavailable_reason, window_start, window_end, read_events,
                                               partial_events, unread_events, not_readable_events, events_seen, outside_owner_events,
                                               coverage, news, boundary_keys, boundary_complete, uncovered_seats)
               values (?, ?, ?, ?, ?, ?, ?::text[], ?::text[], ?::text[], ?::text[], ?, ?, ?::jsonb, ?::jsonb, ?::text[], ?, ?)""",
        ).params(
            jobId, tenantId, scan.fetched, scan.unavailableReason?.take(MAX_REASON), Timestamp.from(scan.windowStart), Timestamp.from(scan.windowEnd),
            scan.read.sorted().toTypedArray(), scan.partial.sorted().toTypedArray(), scan.unread.sorted().toTypedArray(), scan.notReadable.sorted().toTypedArray(),
            scan.eventsSeen.coerceAtLeast(0), scan.outsideOwnerEvents.coerceAtLeast(0),
            mapper.writeValueAsString(coverageJson(scan.coverage)), mapper.writeValueAsString(newsJson(scan.news)),
            (if (keysKept) keys else emptyList()).toTypedArray(), scan.boundaryComplete && keysKept,
            // A SKU the cap drops would be dropped silently: the stage caps first and counts its seats (ruling 753).
            scan.uncoveredSeats.coerceAtLeast(0),
        ).update()
        // One row per owner key: a duplicate key would break the unique constraint, so the first is kept.
        val rows = owners.distinctBy { it.kind to it.seatId }
        if (rows.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into drive_sharing_owner (tenant_id, scan_job_id, owner_kind, seat_id, public_files, link_files, published_files,
                                                outside_files, via_folder, folders, restricted_again, outside_members, outside_file_domains,
                                                more_file_domains, member_domains, more_member_domains, first_at, last_at, open_files,
                                                open_via_folder, open_folders, open_first_at, open_last_at)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::text[], ?, ?::text[], ?, ?, ?, ?, ?, ?, ?, ?)""",
            rows.map { r ->
                val seat = if (r.kind == DriveOwnerKind.UNMATCHED) null else r.seatId
                fun clean(list: List<String>) = list.map { it.trim().lowercase() }.filter { it.isNotEmpty() && it.length <= MAX_DOMAIN }.distinct().sorted()
                val files = clean(r.outsideFileDomains)
                val members = clean(r.memberDomains)
                arrayOf<Any?>(
                    tenantId, jobId, r.kind.name, seat, r.publicFiles, r.linkFiles, r.publishedFiles, r.outsideFiles, r.viaFolder,
                    r.folders, r.restrictedAgain, r.outsideMembers,
                    files.take(MAX_DOMAINS).toTypedArray(), r.moreFileDomains + (files.size - files.take(MAX_DOMAINS).size),
                    members.take(MAX_DOMAINS).toTypedArray(), r.moreMemberDomains + (members.size - members.take(MAX_DOMAINS).size),
                    Timestamp.from(minOf(r.firstAt, r.lastAt)), Timestamp.from(maxOf(r.firstAt, r.lastAt)), r.openFiles.coerceAtLeast(0), r.openViaFolder.coerceAtLeast(0), r.openFolders.coerceAtLeast(0),
                    // Both or neither, the earlier first (the table's check).
                    openDates(r)?.let { Timestamp.from(it.first) }, openDates(r)?.let { Timestamp.from(it.second) },
                )
            },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): DriveSharingScanRecord? =
        jdbc.sql("$SELECT_SCAN where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId)
            .query { rs, _ -> mapScan(rs) }.optional().orElse(null)

    /** The scan's owner rows, in a stable order (kind, then seat). */
    fun owners(tenantId: UUID, jobId: UUID): List<DriveOwnerRow> =
        jdbc.sql(
            """select owner_kind, seat_id, public_files, link_files, published_files, outside_files, via_folder, folders, restricted_again,
                      outside_members, outside_file_domains, more_file_domains, member_domains, more_member_domains, first_at, last_at, open_files, open_via_folder, open_folders,
                      open_first_at, open_last_at
               from drive_sharing_owner where tenant_id = ? and scan_job_id = ? order by owner_kind, seat_id nulls last""",
        ).params(tenantId, jobId).query { rs, _ ->
            DriveOwnerRow(
                DriveOwnerKind.valueOf(rs.getString("owner_kind")), rs.getObject("seat_id", UUID::class.java),
                rs.getInt("public_files"), rs.getInt("link_files"), rs.getInt("published_files"), rs.getInt("outside_files"),
                rs.getInt("via_folder"), rs.getInt("folders"), rs.getInt("restricted_again"), rs.getInt("outside_members"),
                texts(rs, "outside_file_domains").toList(), rs.getInt("more_file_domains"),
                texts(rs, "member_domains").toList(), rs.getInt("more_member_domains"),
                rs.getTimestamp("first_at").toInstant(), rs.getTimestamp("last_at").toInstant(), rs.getInt("open_files"), rs.getInt("open_via_folder"), rs.getInt("open_folders"),
                rs.getTimestamp("open_first_at")?.toInstant(), rs.getTimestamp("open_last_at")?.toInstant(),
            )
        }.list()

    /**
     * Spec §2.5's P: the latest earlier finished scan (COMPLETE or PARTIAL, so never a FAILED one, nor one still running) whose
     * Drive read was fetched, earlier meaning it started before [beforeJobId] did. Null on a first look.
     */
    fun previousFetched(tenantId: UUID, beforeJobId: UUID): DriveSharingScanRecord? =
        jdbc.sql(
            """$SELECT_SCAN s where s.tenant_id = ? and s.fetched and s.scan_job_id <> ?
                 and exists (select 1 from scan_job j where j.tenant_id = s.tenant_id and j.id = s.scan_job_id and j.status in ('COMPLETE', 'PARTIAL')
                             and j.started_at < (select b.started_at from scan_job b where b.tenant_id = ? and b.id = ?))
               order by s.window_end desc limit 1""",
        ).params(tenantId, beforeJobId, tenantId, beforeJobId).query { rs, _ -> mapScan(rs) }.optional().orElse(null)

    /**
     * Spec §3.4: this scan's `drive:timestamp_last_active_usage` per seat (the latest the usage report gave), and which seats had
     * the key read on a fully landed date (Batch A review 1, the `signalPresence` rule: a zero on a partly landed date may be data
     * not yet published). Only for choosing the coverage probe and for telling NO_SIGNAL from UNREAD: never a sharing fact, and
     * nothing here is a use signal.
     */
    fun driveUse(tenantId: UUID, jobId: UUID): DriveUse {
        val rows = jdbc.sql(
            """select a.seat_id, max(a.last_active_at) as at,
                      bool_or(not (a.report_date = any(coalesce(j.partial_dates, '{}'::date[])))) as read_complete
               from seat_activity a join scan_job j on j.id = a.scan_job_id and j.tenant_id = a.tenant_id
               where a.tenant_id = ? and a.scan_job_id = ? and a.signal_key = ? group by a.seat_id""",
        ).params(tenantId, jobId, DRIVE_ACTIVE_KEY).query { rs, _ ->
            Triple(rs.getObject("seat_id", UUID::class.java), rs.getTimestamp("at")?.toInstant(), rs.getBoolean("read_complete"))
        }.list()
        return DriveUse(
            lastActive = rows.mapNotNull { (seat, at, _) -> at?.let { seat to it } }.toMap(),
            read = rows.filter { it.third }.map { it.first }.toSet(),
        )
    }

    /** Spec §4.5: owner rows go 180 days after their scan's read ended. */
    fun pruneOwners(olderThan: Instant): Int =
        jdbc.sql(
            """delete from drive_sharing_owner o using drive_sharing_scan s
               where s.tenant_id = o.tenant_id and s.scan_job_id = o.scan_job_id and s.window_end < ?""",
        ).param(Timestamp.from(olderThan)).update()

    /**
     * Spec §4.5: boundary keys are emptied 30 days after the read. The boundary is then marked incomplete, so a later scan that
     * still measured against this one would count only what came after its end: missed at worst, never twice (ruling 681).
     */
    fun clearBoundaries(olderThan: Instant): Int =
        jdbc.sql(
            """update drive_sharing_scan set boundary_keys = '{}', boundary_complete = false
               where window_end < ? and cardinality(boundary_keys) > 0""",
        ).param(Timestamp.from(olderThan)).update()

    private fun mapScan(rs: ResultSet): DriveSharingScanRecord = DriveSharingScanRecord(
        fetched = rs.getBoolean("fetched"), unavailableReason = rs.getString("unavailable_reason"),
        windowStart = rs.getTimestamp("window_start").toInstant(), windowEnd = rs.getTimestamp("window_end").toInstant(),
        read = texts(rs, "read_events"), partial = texts(rs, "partial_events"), unread = texts(rs, "unread_events"),
        notReadable = texts(rs, "not_readable_events"), eventsSeen = rs.getInt("events_seen"), outsideOwnerEvents = rs.getInt("outside_owner_events"),
        coverage = coverageOf(mapper.readTree(rs.getString("coverage"))), news = newsOf(mapper.readTree(rs.getString("news"))),
        boundaryKeys = texts(rs, "boundary_keys").sorted(), boundaryComplete = rs.getBoolean("boundary_complete"),
        uncoveredSeats = rs.getInt("uncovered_seats"),
    )

    /** A row's open dates as stored: both or neither, the earlier first. */
    private fun openDates(r: DriveOwnerRow): Pair<Instant, Instant>? {
        val a = r.openFirstAt ?: r.openLastAt ?: return null
        val b = r.openLastAt ?: a
        return minOf(a, b) to maxOf(a, b)
    }

    private fun texts(rs: ResultSet, column: String): Set<String> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as String }?.toCollection(LinkedHashSet()).orEmpty()

    companion object {
        const val MAX_DOMAINS = 10
        const val MAX_DOMAIN = 253
        const val MAX_BOUNDARY_KEYS = 1000
        const val MAX_REASON = 120
        /** The coverage column's own check is 2000 bytes; far more SKUs than any domain holds. */
        const val MAX_COVERAGE_SKUS = 40
        /** The news column's own check is 1000 bytes. */
        const val MAX_NOT_COVERED = 20
        const val DRIVE_ACTIVE_KEY = "drive:timestamp_last_active_usage"
        private const val SELECT_SCAN = """select scan_job_id, fetched, unavailable_reason, window_start, window_end, read_events, partial_events,
                                                  unread_events, not_readable_events, events_seen, outside_owner_events, coverage::text as coverage,
                                                  news::text as news, boundary_keys, boundary_complete, uncovered_seats from drive_sharing_scan"""

        /** The two tables, children first: what [ScanResultRepository.deleteResults] clears for a failed scan (spec §4.5). */
        val TABLES = listOf("drive_sharing_owner", "drive_sharing_scan")

        fun deleteRows(jdbc: JdbcClient, tenantId: UUID, jobId: UUID) {
            TABLES.forEach { table -> jdbc.sql("delete from $table where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update() }
        }

        private fun coverageJson(coverage: Map<String, SkuCoverage>): Map<String, String> =
            coverage.entries.sortedBy { it.key }.take(MAX_COVERAGE_SKUS).associate { it.key.take(64) to it.value.name }

        private fun coverageOf(node: JsonNode?): Map<String, SkuCoverage> =
            node?.takeIf { it.isObject }?.fields()?.asSequence()?.mapNotNull { (sku, v) ->
                SkuCoverage.entries.firstOrNull { it.name == v.asText() }?.let { sku to it }
            }?.toMap().orEmpty()

        private fun newsJson(n: DriveNews): Map<String, Any?> = linkedMapOf(
            "since" to n.since?.toString(), "firstLook" to n.firstLook, "public" to n.public, "link" to n.link, "published" to n.published,
            "outside" to n.outside, "outsideDomains" to n.outsideDomains, "members" to n.members, "incomplete" to n.incomplete,
            "notCovered" to n.notCovered.distinct().sorted().take(MAX_NOT_COVERED).map { it.take(64) },
        )

        /** An empty or unreadable `news` is [DriveNews.NONE]: nothing new is claimed. */
        private fun newsOf(node: JsonNode?): DriveNews {
            if (node == null || !node.isObject || node.isEmpty) return DriveNews.NONE
            fun int(name: String) = node[name]?.takeIf { it.canConvertToInt() }?.intValue()?.coerceAtLeast(0) ?: 0
            return DriveNews(
                since = node["since"]?.takeIf { it.isTextual }?.let { runCatching { Instant.parse(it.asText()) }.getOrNull() },
                firstLook = node["firstLook"]?.asBoolean() ?: false,
                public = int("public"), link = int("link"), published = int("published"), outside = int("outside"),
                outsideDomains = int("outsideDomains"), members = int("members"),
                incomplete = node["incomplete"]?.asBoolean() ?: false,
                notCovered = node["notCovered"]?.takeIf { it.isArray }?.mapNotNull { it.takeIf { n -> n.isTextual }?.asText() }.orEmpty(),
            )
        }
    }
}
