package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.licencereclaim.agent.AdminState
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class ReconcileResult(val created: List<UUID>, val resolved: List<UUID>)

/** `agent_finding` (spec §2.1). One unresolved row per key; resolution is by code here, never by a model. */
@Repository
class FindingRepository(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {

    /**
     * Matches [candidates] to the tenant's unresolved findings by key, in one transaction:
     * a known key is touched (figure, confidence, details, last seen, last scan); a new key is
     * inserted; an unresolved key absent from the candidates is resolved by [jobId] -- unless it
     * is in [keepOpenKeys] (such a key is also not touched, even if a candidate carries it), which the caller fills with the keys of seats this scan judged with
     * DEGRADED confidence (Review Focus 2): a gap in Google's reports is not a resolution.
     */
    @Transactional
    fun reconcile(tenantId: UUID, jobId: UUID, now: Instant, candidates: List<FindingCandidate>, keepOpenKeys: Set<String>): ReconcileResult {
        val existing = openKeys(tenantId)
        val created = mutableListOf<UUID>()
        for (c in candidates.distinctBy { it.key }) {
            if (c.key in keepOpenKeys) continue
            val id = existing[c.key]
            if (id == null) {
                val newId = UUID.randomUUID()
                jdbc.sql(
                    """insert into agent_finding (id, tenant_id, kind, subject_type, subject_id, sku_id, finding_key, monthly_minor, currency,
                                                  provenance, confidence, details, first_seen_at, last_seen_at, first_scan_job_id, last_scan_job_id)
                       values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)""",
                ).params(
                    newId, tenantId, c.kind.name, c.subjectType.name, c.subjectId, c.skuId, c.key, c.monthlyMinor, c.currency?.name,
                    c.provenance?.name, c.confidence.name, mapper.writeValueAsString(c.details), Timestamp.from(now), Timestamp.from(now), jobId, jobId,
                ).update()
                created += newId
            } else {
                jdbc.sql(
                    """update agent_finding set monthly_minor = ?, currency = ?, provenance = ?, confidence = ?, details = ?::jsonb,
                                                last_seen_at = ?, last_scan_job_id = ?
                       where id = ? and tenant_id = ?""",
                ).params(c.monthlyMinor, c.currency?.name, c.provenance?.name, c.confidence.name, mapper.writeValueAsString(c.details), Timestamp.from(now), jobId, id, tenantId).update()
            }
        }
        val seen = candidates.map { it.key }.toSet()
        val toResolve = existing.filterKeys { it !in seen && it !in keepOpenKeys }.values.toList()
        if (toResolve.isNotEmpty()) {
            jdbc.sql("update agent_finding set resolved_at = ?, resolved_by_scan_job_id = ? where tenant_id = ? and id = any(?) and resolved_at is null")
                .params(Timestamp.from(now), jobId, tenantId, toResolve.toTypedArray()).update()
        }
        return ReconcileResult(created, toResolve)
    }

    private fun openKeys(tenantId: UUID): Map<String, UUID> =
        jdbc.sql("select finding_key, id from agent_finding where tenant_id = ? and resolved_at is null for update").param(tenantId)
            .query { rs, _ -> rs.getString("finding_key") to rs.getObject("id", UUID::class.java) }.list().toMap()

    fun open(tenantId: UUID): List<Finding> =
        jdbc.sql("$SELECT where tenant_id = ? and resolved_at is null order by kind, first_seen_at, id").param(tenantId).query { rs, _ -> map(rs) }.list()

    /** The open findings of one [kind], oldest first. */
    fun openOfKind(tenantId: UUID, kind: FindingKind): List<Finding> =
        jdbc.sql("$SELECT where tenant_id = ? and kind = ? and resolved_at is null order by first_seen_at, id").params(tenantId, kind.name).query { rs, _ -> map(rs) }.list()

    fun find(tenantId: UUID, id: UUID): Finding? =
        jdbc.sql("$SELECT where tenant_id = ? and id = ?").params(tenantId, id).query { rs, _ -> map(rs) }.optional().orElse(null)

    /** Findings with these ids; ids of another tenant match nothing. */
    fun byIds(tenantId: UUID, ids: Collection<UUID>): List<Finding> =
        if (ids.isEmpty()) emptyList()
        else jdbc.sql("$SELECT where tenant_id = ? and id = any(?) order by kind, id").params(tenantId, ids.toTypedArray()).query { rs, _ -> map(rs) }.list()

    /**
     * One page for the app: unresolved first, then the biggest figure, then the oldest. [kind] and
     * [seatId] narrow it; resolved rows only with [includeResolved]. [page] is zero-based. [hidden]
     * kinds are left out here, before the limit, so a page is as full as the rows allow (ruling 542).
     */
    fun page(tenantId: UUID, kind: FindingKind?, includeResolved: Boolean, seatId: UUID?, page: Int, size: Int, hidden: Set<FindingKind> = emptySet()): List<Finding> =
        jdbc.sql(
            """$SELECT where tenant_id = ? and (?::text is null or kind = ?::text) and (? or resolved_at is null) and (?::uuid is null or subject_id = ?::uuid)
                 and not (kind = any(?::text[]))
               order by resolved_at desc nulls first, monthly_minor desc nulls last, first_seen_at, id limit ? offset ?""",
        ).params(tenantId, kind?.name, kind?.name, includeResolved, seatId, seatId, hidden.map { it.name }.toTypedArray(), size, page.toLong() * size)
            .query { rs, _ -> map(rs) }.list()

    fun createdByScan(tenantId: UUID, jobId: UUID): List<Finding> =
        jdbc.sql("$SELECT where tenant_id = ? and first_scan_job_id = ? order by kind, id").params(tenantId, jobId).query { rs, _ -> map(rs) }.list()

    /**
     * Whether the agent's hook reconciled [jobId]: a finding of this tenant it created, last saw or resolved. Ask Radar says no
     * finding-derived "none" without it (ruling 349): `AgentScanHook.afterScan` runs after the scan is marked finished.
     */
    fun touchedByScan(tenantId: UUID, jobId: UUID): Boolean =
        jdbc.sql(
            """select exists (select 1 from agent_finding where tenant_id = ?
                                and (first_scan_job_id = ? or last_scan_job_id = ? or resolved_by_scan_job_id = ?))""",
        ).params(tenantId, jobId, jobId, jobId).query(Boolean::class.java).single()

    fun resolvedByScan(tenantId: UUID, jobId: UUID): List<Finding> =
        jdbc.sql("$SELECT where tenant_id = ? and resolved_by_scan_job_id = ? order by kind, id").params(tenantId, jobId).query { rs, _ -> map(rs) }.list()

    /** OPEN → clears snooze and reason; SNOOZED needs [until]; IGNORED keeps [reason]. False when the row is not this tenant's. */
    fun setAdminState(tenantId: UUID, id: UUID, state: AdminState, until: LocalDate?, reason: String?): Boolean {
        require(state != AdminState.SNOOZED || until != null) { "a snooze needs a date" }
        return jdbc.sql("update agent_finding set admin_state = ?, snoozed_until = ?, ignore_reason = ? where tenant_id = ? and id = ? and resolved_at is null")
            .params(state.name, if (state == AdminState.SNOOZED) until else null, if (state == AdminState.IGNORED) reason?.take(200) else null, tenantId, id).update() > 0
    }

    /** Snoozes whose date has passed go back to OPEN; called by the scan hook. */
    fun wakeSnoozed(tenantId: UUID, today: LocalDate): Int =
        jdbc.sql("update agent_finding set admin_state = 'OPEN', snoozed_until = null where tenant_id = ? and admin_state = 'SNOOZED' and snoozed_until <= ? and resolved_at is null")
            .params(tenantId, today).update()

    fun countsByKind(tenantId: UUID): Map<FindingKind, Int> =
        jdbc.sql("select kind, count(*) as n from agent_finding where tenant_id = ? and resolved_at is null and admin_state = 'OPEN' group by kind").param(tenantId)
            .query { rs, _ -> FindingKind.valueOf(rs.getString("kind")) to rs.getInt("n") }.list().toMap()

    fun pruneResolvedBefore(cutoff: Instant): Int =
        jdbc.sql("delete from agent_finding where resolved_at < ?").param(Timestamp.from(cutoff)).update()

    private fun map(rs: ResultSet): Finding = Finding(
        id = rs.getObject("id", UUID::class.java),
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        kind = FindingKind.valueOf(rs.getString("kind")),
        subjectType = SubjectType.valueOf(rs.getString("subject_type")),
        subjectId = rs.getObject("subject_id", UUID::class.java),
        skuId = rs.getString("sku_id"),
        key = rs.getString("finding_key"),
        monthlyMinor = rs.getLong("monthly_minor").let { if (rs.wasNull()) null else it },
        currency = rs.getString("currency")?.let { Currency.valueOf(it.trim()) },
        provenance = rs.getString("provenance")?.let { PriceProvenance.valueOf(it) },
        confidence = Confidence.valueOf(rs.getString("confidence")),
        details = mapper.readValue(rs.getString("details")),
        firstSeenAt = rs.getTimestamp("first_seen_at").toInstant(),
        lastSeenAt = rs.getTimestamp("last_seen_at").toInstant(),
        firstScanJobId = rs.getObject("first_scan_job_id", UUID::class.java),
        lastScanJobId = rs.getObject("last_scan_job_id", UUID::class.java),
        resolvedAt = rs.getTimestamp("resolved_at")?.toInstant(),
        resolvedByScanJobId = rs.getObject("resolved_by_scan_job_id", UUID::class.java),
        adminState = AdminState.valueOf(rs.getString("admin_state")),
        snoozedUntil = rs.getDate("snoozed_until")?.toLocalDate(),
        ignoreReason = rs.getString("ignore_reason"),
    )

    companion object {
        private const val SELECT = """select id, tenant_id, kind, subject_type, subject_id, sku_id, finding_key, monthly_minor, currency, provenance,
                                      confidence, details, first_seen_at, last_seen_at, first_scan_job_id, last_scan_job_id, resolved_at,
                                      resolved_by_scan_job_id, admin_state, snoozed_until, ignore_reason from agent_finding"""
    }
}
