package com.licencereclaim.agent

import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.SkuCoverage
import org.springframework.test.context.TestPropertySource
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * The agent on with `DRIVE_SHARING_ENABLED` on: every test that needs the Drive gate on in Spring shares this one context. Rows are
 * written straight into V48's tables (statements counted for Ask Radar's ceilings, as `AskServiceTest`) for a finished scan, as a stage on the owner's tenant would have written them.
 */
@TestPropertySource(properties = ["licencereclaim.drive-sharing.enabled=true"])
@org.springframework.context.annotation.Import(com.licencereclaim.ask.StatementCounter.Wrapper::class)
abstract class DriveOnTestBase : AgentTestBase() {

    data class OwnerSeed(
        val kind: DriveOwnerKind, val seatId: UUID?, val public: Int = 0, val link: Int = 0, val published: Int = 0, val outside: Int = 0,
        val restricted: Int = 0, val open: Int = public + link + published - restricted, val members: Int = 0, val viaFolder: Int = 0,
        val folders: Int = 0, val domains: List<String> = emptyList(), val moreDomains: Int = 0, val memberDomains: List<String> = emptyList(), val openViaFolder: Int = 0, val openFolders: Int = 0,
        val firstAt: Instant = Instant.parse("2026-11-05T10:00:00Z"), val lastAt: Instant = Instant.parse("2026-11-18T10:00:00Z"),
    )

    /** Replaces [job]'s Drive rows. [read]: names read in full; [partial]: cut short; the rest unread. */
    protected fun seedDrive(
        tenantId: UUID, job: UUID, fetched: Boolean = true, read: Set<String> = com.licencereclaim.google.DriveLogEvents.NAMES.toSet(),
        partial: Set<String> = emptySet(), coverage: Map<String, SkuCoverage> = emptyMap(), owners: List<OwnerSeed> = emptyList(),
        reason: String? = null, news: String = "{}", windowStart: Instant = Instant.parse("2026-10-22T08:00:00Z"), windowEnd: Instant = Instant.parse("2026-11-21T08:00:00Z"),
    ) {
        jdbc.sql("delete from drive_sharing_owner where tenant_id = ? and scan_job_id = ?").params(tenantId, job).update()
        jdbc.sql("delete from drive_sharing_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, job).update()
        val unread = com.licencereclaim.google.DriveLogEvents.NAMES.toSet() - read - partial
        jdbc.sql(
            """insert into drive_sharing_scan (scan_job_id, tenant_id, fetched, unavailable_reason, window_start, window_end, read_events,
                                               partial_events, unread_events, coverage, news)
               values (?, ?, ?, ?, ?, ?, ?::text[], ?::text[], ?::text[], ?::jsonb, ?::jsonb)""",
        ).params(
            job, tenantId, fetched, reason, Timestamp.from(windowStart), Timestamp.from(windowEnd),
            (read - partial).toTypedArray(), partial.toTypedArray(), unread.toTypedArray(),
            objectMapper.writeValueAsString(coverage.mapValues { it.value.name }), news,
        ).update()
        owners.forEach { o ->
            jdbc.sql(
                """insert into drive_sharing_owner (tenant_id, scan_job_id, owner_kind, seat_id, public_files, link_files, published_files,
                                                    outside_files, via_folder, folders, restricted_again, outside_members, outside_file_domains,
                                                    more_file_domains, member_domains, first_at, last_at, open_files, open_via_folder, open_folders)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::text[], ?, ?::text[], ?, ?, ?, ?, ?)""",
            ).params(
                tenantId, job, o.kind.name, o.seatId, o.public, o.link, o.published, o.outside, o.viaFolder, o.folders, o.restricted, o.members,
                o.domains.toTypedArray(), o.moreDomains, o.memberDomains.toTypedArray(), Timestamp.from(o.firstAt), Timestamp.from(o.lastAt), o.open, o.openViaFolder, o.openFolders,
            ).update()
        }
    }
}
