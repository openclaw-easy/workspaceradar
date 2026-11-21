package com.licencereclaim.persistence

import com.licencereclaim.google.GoogleUser
import com.licencereclaim.scan.ReclamationCalculator
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * A seat's identity is stable across scans (spec section 6 amendment): the id is derived
 * deterministically from the tenant and the Google user id, so a rescan updates the row
 * rather than inserting a duplicate. Mutable attributes are the CURRENT values; whatever was
 * true during a given scan is preserved in that scan's dormancy_verdict and seat_licence rows.
 */
@Repository
class SeatRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /**
     * Retention: deletes a person's directory details once no kept scan refers to them and no scan
     * has seen them since [lastSeenBefore]. The second condition also makes this safe against a
     * scan running right now: its roster stage has just set `last_seen_at` to now.
     * Returns the number of seats deleted.
     */
    fun pruneUnreferenced(lastSeenBefore: Instant): Int =
        jdbc.sql(
            "delete from seat s where s.last_seen_at < ? and " +
                SEAT_REFERENCES.flatMap { table -> SEAT_COLUMNS.getOrDefault(table, listOf("seat_id")).map { "not exists (select 1 from $table r where r.$it = s.id)" } }
                    .joinToString(" and "),
        ).param(Timestamp.from(lastSeenBefore)).update()

    /** One batched statement for the whole roster (audit B11), not a round trip per user. */
    @Transactional
    fun upsertAll(tenantId: UUID, users: List<GoogleUser>): Map<String, UUID> {
        if (users.isNotEmpty()) {
            jdbcTemplate.batchUpdate(
                """insert into seat (id, tenant_id, google_user_id, primary_email, suspended,
                                     archived, org_unit_path, creation_time, last_login_time, is_admin,
                                     agreed_to_terms, change_password_at_next_login)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                   on conflict (tenant_id, google_user_id) do update set
                     primary_email = excluded.primary_email,
                     suspended = excluded.suspended,
                     archived = excluded.archived,
                     org_unit_path = excluded.org_unit_path,
                     last_login_time = excluded.last_login_time,
                     -- A roster that named neither flag does not un-protect a seat a previous one saw as an admin.
                     is_admin = coalesce(excluded.is_admin, seat.is_admin),
                     agreed_to_terms = excluded.agreed_to_terms,
                     change_password_at_next_login = excluded.change_password_at_next_login,
                     last_seen_at = now()""",
                users.map { user ->
                    arrayOf<Any?>(
                        ReclamationCalculator.seatIdFor(tenantId, user.id), tenantId, user.id, user.primaryEmail,
                        user.suspended, user.archived, user.orgUnitPath,
                        Timestamp.from(user.creationTime), user.lastLoginTime?.let(Timestamp::from), user.isAdmin,
                        user.agreedToTerms, user.changePasswordAtNextLogin,
                    )
                },
            )
        }
        return users.associate { it.id to ReclamationCalculator.seatIdFor(tenantId, it.id) }
    }

    /** Every seat's primary email for this tenant, by seat id. */
    fun emails(tenantId: UUID): Map<UUID, String> =
        jdbc.sql("select id, primary_email from seat where tenant_id = ?").param(tenantId)
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getString("primary_email") }
            .list().toMap()

    /**
     * Admin-log poll spec (2026-11-21) §2.4, ruling 860: the primary email of each seat a roster read listed at or after [since]
     * (`last_seen_at`, stamped by the roster stage): the base scan's roster, not every account Radar still keeps.
     */
    fun emailsSeenSince(tenantId: UUID, since: Instant): Map<UUID, String> =
        jdbc.sql("select id, primary_email from seat where tenant_id = ? and last_seen_at >= ?").params(tenantId, Timestamp.from(since))
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getString("primary_email") }
            .list().toMap()

    /** When the Directory says each of [seatIds] was created; a seat of another tenant matches nothing. */
    fun creationTimes(tenantId: UUID, seatIds: Set<UUID>): Map<UUID, Instant> =
        if (seatIds.isEmpty()) emptyMap()
        else jdbc.sql("select id, creation_time from seat where tenant_id = ? and id = any(?)").params(tenantId, seatIds.toTypedArray())
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getTimestamp("creation_time")?.toInstant() }
            .list().mapNotNull { (id, at) -> at?.let { id to it } }.toMap()

    /** Seats the Directory last listed as archived. */
    fun archivedIds(tenantId: UUID): Set<UUID> =
        jdbc.sql("select id from seat where tenant_id = ? and archived").param(tenantId)
            .query { rs, _ -> rs.getObject("id", UUID::class.java) }.list().toSet()

    /** Seats first seen before [instant]. */
    fun firstSeenBefore(tenantId: UUID, instant: Instant): Set<UUID> =
        jdbc.sql("select id from seat where tenant_id = ? and first_seen_at < ?").params(tenantId, Timestamp.from(instant))
            .query { rs, _ -> rs.getObject("id", UUID::class.java) }.list().toSet()

    /** Seats the Directory last said hold an admin role (`isAdmin` or `isDelegatedAdmin`). A Directory fact: no scan stage can lose it. */
    fun adminSeatIds(tenantId: UUID): Set<UUID> =
        jdbc.sql("select id from seat where tenant_id = ? and is_admin").param(tenantId).query(UUID::class.java).list().toSet()

    /** Every seat's org unit path as the Directory last gave it, by seat id: the only place a user's unit is named. */
    fun orgUnitPaths(tenantId: UUID): Map<UUID, String> =
        jdbc.sql("select id, org_unit_path from seat where tenant_id = ?").param(tenantId)
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getString("org_unit_path") }
            .list().toMap()

    /** Seats in any of these org units or below them. */
    fun idsInOrgUnits(tenantId: UUID, paths: Set<String>): Set<UUID> =
        if (paths.isEmpty()) emptySet()
        else jdbc.sql(
            """select id from seat where tenant_id = ?
               and exists (select 1 from unnest(?::text[]) p where org_unit_path = p or left(org_unit_path, length(p) + 1) = p || '/')""",
        ).params(tenantId, paths.toTypedArray()).query(UUID::class.java).list().toSet()

    fun count(tenantId: UUID): Int =
        jdbc.sql("select count(*) from seat where tenant_id = ?").param(tenantId)
            .query(Int::class.java).single()

    /** Tenant-scoped lookup for `GET /api/v1/seats/{id}/evidence` -- a seat id from another
     *  tenant must resolve to nothing, not to that tenant's row. */
    fun find(tenantId: UUID, seatId: UUID): SeatRecord? =
        jdbc.sql(
            """select id, google_user_id, primary_email, org_unit_path, suspended
               from seat where tenant_id = ? and id = ?""",
        ).params(tenantId, seatId).query { rs, _ ->
            SeatRecord(
                id = rs.getObject("id", UUID::class.java),
                googleUserId = rs.getString("google_user_id"),
                primaryEmail = rs.getString("primary_email"),
                orgUnitPath = rs.getString("org_unit_path"),
                suspended = rs.getBoolean("suspended"),
            )
        }.optional().orElse(null)

    companion object {
        /** Every table with a foreign key to `seat`. `RetentionSchedulerTest` checks this against
         *  the database catalogue, so a table added later cannot be missed and lose its rows. */
        val SEAT_REFERENCES = listOf("seat_licence", "seat_activity", "dormancy_verdict", "savings_line", "ai_seat", "seat_hygiene", "seat_leaver_storage", "addon_licence", "agent_finding", "agent_proposal", "action_evidence", "admin_log_event", "admin_account_fact", "role_assignment_seen", "drive_sharing_owner", "data_transfer")

        /**
         * The column(s) each table points at a seat through; `seat_id` unless named here. The agent's rows use `subject_id` (the
         * subject may also be the domain); an admin-log event names two (ruling 200).
         */
        private val SEAT_COLUMNS = mapOf(
            "agent_finding" to listOf("subject_id"), "agent_proposal" to listOf("subject_id"), "action_evidence" to listOf("subject_id"),
            "admin_log_event" to listOf("target_seat_id", "actor_seat_id"),
            "data_transfer" to listOf("source_seat_id", "recipient_seat_id"),
        )
    }
}

data class SeatRecord(
    val id: UUID,
    /** Google's own id for the user. Needed alongside [primaryEmail] because not every stored
     *  evidence body names a user the same way -- see
     *  [EvidenceRepository.page][com.licencereclaim.persistence.EvidenceRepository.page]. */
    val googleUserId: String,
    val primaryEmail: String,
    val orgUnitPath: String,
    val suspended: Boolean,
)
