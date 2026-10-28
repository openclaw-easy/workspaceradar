package com.licencereclaim.persistence

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class Tenant(
    val id: UUID,
    val googleCustomerId: String,
    val primaryDomain: String,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    /** Scheduled weekly rescans (docs/FEATURES.md, Batch 4 feature 2). On by default. */
    val monitoringEnabled: Boolean = true,
    /** When an admin last opened the app; retention's idle clock (docs/decisions/2026-09-27-scan-history-retention.md). */
    val lastAdminSeenAt: Instant? = null,
    /** Who asked for change emails; null means off (docs/superpowers/specs/2026-09-28-change-digest-email-design.md). */
    val digestRecipient: String? = null,
    val digestOptedInAt: Instant? = null,
    /** The admin's calendar for routine schedules (spec §2.4); set in Settings, Berlin until then. */
    val timeZone: ZoneId = ZoneId.of("Europe/Berlin"),
    val sampleBriefingSentAt: Instant? = null,
    /** Whether emails may name a seat (spec §3.7). Off: proposal buttons open the app. */
    val namesInEmail: Boolean = false,
)

@Repository
class TenantRepository(private val jdbc: JdbcClient) {

    fun create(googleCustomerId: String, primaryDomain: String): Tenant {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into tenant (id, google_customer_id, primary_domain) values (?, ?, ?)
               on conflict (google_customer_id) do nothing""",
        ).params(id, googleCustomerId, primaryDomain).update()
        return findByGoogleCustomerId(googleCustomerId)!!
    }

    fun findByGoogleCustomerId(googleCustomerId: String): Tenant? =
        jdbc.sql("$SELECT where google_customer_id = ?").param(googleCustomerId).query(::map).optional().orElse(null)

    fun find(tenantId: UUID): Tenant? =
        jdbc.sql("$SELECT where id = ?").param(tenantId).query(::map).optional().orElse(null)

    fun updateCurrency(tenantId: UUID, currency: Currency) {
        jdbc.sql("update tenant set currency = ? where id = ?").params(currency.name, tenantId).update()
    }

    fun updatePlan(tenantId: UUID, planType: PlanType, renewalDate: LocalDate?) {
        jdbc.sql(
            """update tenant set plan_type = ?, renewal_date = ?, plan_declared_at = now()
               where id = ?""",
        ).params(planType.name, renewalDate, tenantId).update()
    }

    /** Every tenant that declared [planType]. */
    fun idsOnPlan(planType: PlanType): List<UUID> =
        jdbc.sql("select id from tenant where plan_type = ? order by id")
            .param(planType.name).query(UUID::class.java).list()

    private fun map(rs: java.sql.ResultSet, @Suppress("UNUSED_PARAMETER") rowNum: Int) = Tenant(
        id = rs.getObject("id", UUID::class.java),
        googleCustomerId = rs.getString("google_customer_id"),
        primaryDomain = rs.getString("primary_domain"),
        currency = Currency.valueOf(rs.getString("currency").trim()),
        planType = PlanType.valueOf(rs.getString("plan_type")),
        renewalDate = rs.getDate("renewal_date")?.toLocalDate(),
        monitoringEnabled = rs.getBoolean("monitoring_enabled"),
        lastAdminSeenAt = rs.getTimestamp("last_admin_seen_at")?.toInstant(),
        digestRecipient = rs.getString("digest_recipient"),
        digestOptedInAt = rs.getTimestamp("digest_opted_in_at")?.toInstant(),
        timeZone = ZoneId.of(rs.getString("time_zone")),
        sampleBriefingSentAt = rs.getTimestamp("sample_briefing_sent_at")?.toInstant(),
        namesInEmail = rs.getBoolean("names_in_email"),
    )

    /** An admin opened the app: restarts the idle clock that pauses monitoring and, after a
     *  year, disconnects the domain. */
    fun markAdminSeen(tenantId: UUID) {
        jdbc.sql("update tenant set last_admin_seen_at = now() where id = ?").param(tenantId).update()
    }

    /** Test support only: ages the idle clock without waiting months. */
    internal fun backdateAdminSeen(tenantId: UUID, at: Instant) {
        jdbc.sql("update tenant set last_admin_seen_at = ? where id = ?").params(Timestamp.from(at), tenantId).update()
    }

    /** Switches change emails on for [recipient], or off when it is null. */
    fun setDigestRecipient(tenantId: UUID, recipient: String?) {
        // Two statements rather than `case when ? is null`: Postgres cannot type a bare null
        // parameter, so the switch-off would fail.
        if (recipient == null) {
            jdbc.sql("update tenant set digest_recipient = null, digest_opted_in_at = null where id = ?").param(tenantId).update()
        } else {
            jdbc.sql("update tenant set digest_recipient = ?, digest_opted_in_at = now() where id = ?").params(recipient, tenantId).update()
        }
    }

    /** The unsubscribe link's write: switches change emails off only if they still go to
     *  [recipient], so an old recipient's link can't stop a newer recipient's emails. */
    fun clearDigestIfRecipient(tenantId: UUID, recipient: String): Boolean =
        jdbc.sql(
            "update tenant set digest_recipient = null, digest_opted_in_at = null where id = ? and digest_recipient = ?",
        ).params(tenantId, recipient).update() > 0

    fun setTimeZone(tenantId: UUID, zone: ZoneId) {
        jdbc.sql("update tenant set time_zone = ? where id = ?").params(zone.id, tenantId).update()
    }

    fun setNamesInEmail(tenantId: UUID, on: Boolean, by: String?) {
        jdbc.sql("update tenant set names_in_email = ?, names_in_email_set_by = ?, names_in_email_set_at = now() where id = ?")
            .params(on, by, tenantId).update()
    }

    /** True the first time only: the sample briefing is sent once per tenant (spec §3.6). */
    fun markSampleBriefingSent(tenantId: UUID): Boolean =
        jdbc.sql("update tenant set sample_briefing_sent_at = now() where id = ? and sample_briefing_sent_at is null")
            .param(tenantId).update() > 0

    fun setMonitoring(tenantId: UUID, enabled: Boolean) {
        jdbc.sql("update tenant set monitoring_enabled = ? where id = ?").params(enabled, tenantId).update()
    }

    /**
     * Tenants the monitoring sweep should rescan now. All of these must hold:
     *  - monitoring is on;
     *  - there is a stored credential to scan with;
     *  - the tenant has scanned at least once, so the sweep only continues what an admin started;
     *  - no scan is in flight;
     *  - the most recent scan of any outcome started before [lastStartedBefore], or it FAILED
     *    with one of [TRANSIENT_FAILURES] and started before [transientFailureBefore];
     *  - an admin has opened the app since [adminSeenAfter]. Otherwise monitoring is paused, not
     *    switched off: the admin's own setting stays as it was, so it resumes when they return.
     *
     * A failed scan counts as "most recent" on purpose. A revoked token (`AUTH_FAILED`) then
     * fails once a week, not once an hour. Decision D3 (2026-09-27): a failure that has nothing
     * to do with the grant -- the executor was full, the job was reaped, an unexpected error --
     * is retried sooner, so one bad hour does not cost the tenant a week of monitoring.
     *
     * Longest-waiting first, so a capped sweep (audit B12) never starves the same tenants.
     */
    fun dueForMonitoring(lastStartedBefore: Instant, transientFailureBefore: Instant, adminSeenAfter: Instant): List<UUID> =
        jdbc.sql(
            """select t.id from tenant t
               join oauth_credential c on c.tenant_id = t.id
               join lateral (select j.started_at, j.status, j.error_code from scan_job j
                             where j.tenant_id = t.id order by j.started_at desc limit 1) latest on true
               where t.monitoring_enabled
                 and t.last_admin_seen_at >= ?
                 and not exists (select 1 from scan_job j
                                 where j.tenant_id = t.id and j.status in ('QUEUED', 'ROSTER_READY'))
                 and (latest.started_at < ?
                      or (latest.status = 'FAILED' and latest.error_code in (${TRANSIENT_FAILURES.joinToString { "'$it'" }})
                          and latest.started_at < ?))
               order by latest.started_at, t.id""",
        ).params(Timestamp.from(adminSeenAfter), Timestamp.from(lastStartedBefore), Timestamp.from(transientFailureBefore))
            .query(UUID::class.java).list()

    /** Tenants no admin has opened the app for since [before]: retention disconnects them. */
    fun abandonedSince(before: Instant): List<UUID> =
        jdbc.sql("select id from tenant where last_admin_seen_at < ? order by last_admin_seen_at")
            .param(Timestamp.from(before)).query(UUID::class.java).list()

    /**
     * Deletes the tenant and -- through `on delete cascade` on every tenant-scoped table -- every
     * row this product holds about that domain: the encrypted refresh token, the roster, every
     * seat's activity and verdict, the savings lines, the raw evidence and the price overrides.
     * `docs/DATA-INVENTORY.md` lists those tables; `DisconnectTest` checks each one is empty
     * afterwards rather than trusting the cascade declarations to have been written everywhere.
     *
     * Returns whether a row was deleted, so a second call is a harmless no-op rather than an
     * error -- a double-submitted disconnect must not look like a failure to the admin.
     */
    fun delete(tenantId: UUID): Boolean =
        jdbc.sql("delete from tenant where id = ?").param(tenantId).update() > 0

    companion object {
        /** Failure codes unrelated to the Google grant; see [dueForMonitoring]. */
        val TRANSIENT_FAILURES = listOf("SCAN_REJECTED", "SCAN_ERROR", "SCAN_ABANDONED")

        private const val SELECT = """select id, google_customer_id, primary_domain, currency,
                                     plan_type, renewal_date, monitoring_enabled, last_admin_seen_at,
                                     digest_recipient, digest_opted_in_at,
                                     time_zone, sample_briefing_sent_at, names_in_email from tenant"""
    }
}
