package com.licencereclaim.persistence

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.Preference
import com.licencereclaim.agent.PreferenceKind
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.util.UUID

/** `agent_preference`: what the admin has told the agent to leave alone. Every row is visible and deletable in Settings. */
@Repository
class AgentPreferenceRepository(private val jdbc: JdbcClient) {

    /** The stored preference, or null when the tenant already has one with this kind and value. */
    fun add(tenantId: UUID, kind: PreferenceKind, value: String, reason: String?, by: String?): Preference? =
        jdbc.sql(
            """insert into agent_preference (id, tenant_id, kind, value, reason, created_by)
               values (?, ?, ?, ?, ?, ?)
               on conflict (tenant_id, kind, value) do nothing
               returning $COLUMNS""",
        ).params(UUID.randomUUID(), tenantId, kind.name, value, reason?.take(200), by).query { rs, _ -> map(rs) }.optional().orElse(null)

    fun list(tenantId: UUID): List<Preference> =
        jdbc.sql("select $COLUMNS from agent_preference where tenant_id = ? order by created_at, id").param(tenantId).query { rs, _ -> map(rs) }.list()

    fun delete(tenantId: UUID, id: UUID): Boolean =
        jdbc.sql("delete from agent_preference where tenant_id = ? and id = ?").params(tenantId, id).update() > 0

    fun ignoredSeats(tenantId: UUID): Set<UUID> =
        values(tenantId, PreferenceKind.IGNORE_SEAT).mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }.toSet()

    fun ignoredKinds(tenantId: UUID): Set<FindingKind> =
        values(tenantId, PreferenceKind.IGNORE_KIND).mapNotNull { runCatching { FindingKind.valueOf(it) }.getOrNull() }.toSet()

    fun ignoredOus(tenantId: UUID): Set<String> = values(tenantId, PreferenceKind.IGNORE_OU).toSet()

    private fun values(tenantId: UUID, kind: PreferenceKind): List<String> =
        jdbc.sql("select value from agent_preference where tenant_id = ? and kind = ?").params(tenantId, kind.name)
            .query { rs, _ -> rs.getString("value") }.list()

    private fun map(rs: ResultSet) = Preference(
        id = rs.getObject("id", UUID::class.java),
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        kind = PreferenceKind.valueOf(rs.getString("kind")),
        value = rs.getString("value"),
        reason = rs.getString("reason"),
        createdAt = rs.getTimestamp("created_at").toInstant(),
        createdBy = rs.getString("created_by"),
    )

    private companion object {
        const val COLUMNS = "id, tenant_id, kind, value, reason, created_at, created_by"
    }
}
