package com.licencereclaim.persistence

import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.agent.RoutineVia
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class Routine(
    val tenantId: UUID, val kind: RoutineKind, val enabled: Boolean, val recipient: String,
    val enabledAt: Instant, val enabledBy: String?, val lastPeriod: String?, val lastRunAt: Instant?,
    val via: RoutineVia = RoutineVia.APP,
)

/** A routine per (tenant, kind) (`agent_routine`, V24). An absent row means the default; see the spec §2.4. */
@Repository
class AgentRoutineRepository(private val jdbc: JdbcClient) {

    /**
     * Upserts the routine, as the admin's own choice. Disabling keeps the recipient, `enabled_at`/`enabled_by` and `set_via`
     * (who turned it on, when and how stays true), so re-enabling needs no new address; enabling refreshes them, and an
     * enable is the app's (`APP`), whatever came before ([enableIfAbsent] is the upgrade's).
     */
    fun set(tenantId: UUID, kind: RoutineKind, enabled: Boolean, recipient: String, by: String?, at: Instant) {
        jdbc.sql(
            """insert into agent_routine (tenant_id, kind, enabled, recipient, enabled_at, enabled_by, set_via)
               values (?, ?, ?, ?, ?, ?, 'APP')
               on conflict (tenant_id, kind) do update set
                 enabled = excluded.enabled, recipient = excluded.recipient,
                 enabled_at = case when excluded.enabled then excluded.enabled_at else agent_routine.enabled_at end,
                 enabled_by = case when excluded.enabled then excluded.enabled_by else agent_routine.enabled_by end,
                 set_via = case when excluded.enabled then excluded.set_via else agent_routine.set_via end""",
        ).params(tenantId, kind.name, enabled, recipient, Timestamp.from(at), by).update()
    }

    /** Inserts an enabled row only when none exists (an admin's explicit off stays off); true when it inserted. */
    fun enableIfAbsent(tenantId: UUID, kind: RoutineKind, recipient: String, by: String?, at: Instant, via: RoutineVia): Boolean =
        jdbc.sql(
            """insert into agent_routine (tenant_id, kind, enabled, recipient, enabled_at, enabled_by, set_via)
               values (?, ?, true, ?, ?, ?, ?)
               on conflict (tenant_id, kind) do nothing""",
        ).params(tenantId, kind.name, recipient, Timestamp.from(at), by, via.name).update() > 0

    fun list(tenantId: UUID): List<Routine> =
        jdbc.sql("select * from agent_routine where tenant_id = ? order by kind").param(tenantId).query { rs, _ -> map(rs) }.list()

    fun find(tenantId: UUID, kind: RoutineKind): Routine? =
        jdbc.sql("select * from agent_routine where tenant_id = ? and kind = ?").params(tenantId, kind.name)
            .query { rs, _ -> map(rs) }.optional().orElse(null)

    /** Every tenant's enabled routine of [kind], for the scheduler sweep; ordered so a sweep is reproducible. */
    fun enabledOfKind(kind: RoutineKind): List<Routine> =
        jdbc.sql("select * from agent_routine where kind = ? and enabled order by tenant_id").param(kind.name)
            .query { rs, _ -> map(rs) }.list()

    fun markRun(tenantId: UUID, kind: RoutineKind, period: String, at: Instant) {
        jdbc.sql("update agent_routine set last_period = ?, last_run_at = ? where tenant_id = ? and kind = ?")
            .params(period, Timestamp.from(at), tenantId, kind.name).update()
    }

    /**
     * Records [period] as done without a run: switching a routine on just before its next period
     * skips the catch-up, so the admin is not sent one now and another within the day.
     * `last_run_at` stays: nothing was sent.
     */
    fun skipPeriod(tenantId: UUID, kind: RoutineKind, period: String) {
        jdbc.sql("update agent_routine set last_period = ? where tenant_id = ? and kind = ?")
            .params(period, tenantId, kind.name).update()
    }

    /** Disables every enabled routine of this tenant addressed to [recipient], ignoring case; returns how many. */
    fun disableAllFor(tenantId: UUID, recipient: String): Int =
        jdbc.sql("update agent_routine set enabled = false where tenant_id = ? and lower(recipient) = lower(?) and enabled")
            .params(tenantId, recipient).update()

    private fun map(rs: ResultSet) = Routine(
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        kind = RoutineKind.valueOf(rs.getString("kind")),
        enabled = rs.getBoolean("enabled"),
        recipient = rs.getString("recipient"),
        enabledAt = rs.getTimestamp("enabled_at").toInstant(),
        enabledBy = rs.getString("enabled_by"),
        lastPeriod = rs.getString("last_period"),
        lastRunAt = rs.getTimestamp("last_run_at")?.toInstant(),
        via = RoutineVia.valueOf(rs.getString("set_via")),
    )
}
