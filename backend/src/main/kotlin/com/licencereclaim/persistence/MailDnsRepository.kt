package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.dns.DkimStatus
import com.licencereclaim.dns.DmarcStatus
import com.licencereclaim.dns.MxStatus
import com.licencereclaim.dns.SpfStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Spec 2026-11-20 §3.3: one scan's look at the primary domain's public mail DNS. [fetched] false: the stage did not run (or the
 * domain could not be checked); every status is then null and nothing is known. [details]: the records as kept (§3.3).
 */
data class MailDnsRecord(
    val domain: String?,
    val fetched: Boolean,
    val unavailableReason: String?,
    val checkedAt: Instant?,
    val mx: MxStatus?,
    val spf: SpfStatus?,
    val dmarc: DmarcStatus?,
    val dmarcPolicy: String?,
    val dmarcFoundAt: String?,
    val dkim: DkimStatus?,
    val details: Map<String, Any?> = emptyMap(),
)

@Repository
class MailDnsRepository(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {

    /** Replaces the job's earlier row; nothing behind a job no longer in flight. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, r: MailDnsRecord) {
        jdbc.lockJobInFlight(tenantId, jobId)
        delete(tenantId, jobId)
        jdbc.sql(
            """insert into mail_dns_scan (scan_job_id, tenant_id, domain, fetched, unavailable_reason, checked_at, mx_status, spf_status,
                                          dmarc_status, dmarc_policy, dmarc_found_at, dkim_status, details)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)""",
        ).params(
            jobId, tenantId, r.domain, r.fetched, r.unavailableReason, r.checkedAt?.let(Timestamp::from), r.mx?.name, r.spf?.name,
            r.dmarc?.name, r.dmarcPolicy, r.dmarcFoundAt, r.dkim?.name, mapper.writeValueAsString(r.details),
        ).update()
    }

    fun find(tenantId: UUID, jobId: UUID): MailDnsRecord? =
        jdbc.sql("select * from mail_dns_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).query { rs, _ ->
            @Suppress("UNCHECKED_CAST")
            val details = mapper.readValue(rs.getString("details"), Map::class.java) as Map<String, Any?>
            MailDnsRecord(
                domain = rs.getString("domain"),
                fetched = rs.getBoolean("fetched"),
                unavailableReason = rs.getString("unavailable_reason"),
                checkedAt = rs.getTimestamp("checked_at")?.toInstant(),
                mx = rs.getString("mx_status")?.let(MxStatus::valueOf),
                spf = rs.getString("spf_status")?.let(SpfStatus::valueOf),
                dmarc = rs.getString("dmarc_status")?.let(DmarcStatus::valueOf),
                dmarcPolicy = rs.getString("dmarc_policy"),
                dmarcFoundAt = rs.getString("dmarc_found_at"),
                dkim = rs.getString("dkim_status")?.let(DkimStatus::valueOf),
                details = details,
            )
        }.optional().orElse(null)

    fun delete(tenantId: UUID, jobId: UUID) {
        jdbc.sql("delete from mail_dns_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
    }
}
