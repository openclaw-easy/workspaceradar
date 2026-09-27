package com.licencereclaim.persistence

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.ai.NotJudgedReason
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** Whether the AI view for one scan could be built, and over which window. */
data class AiScanRecord(
    val assignmentsFetched: Boolean,
    val activityFetched: Boolean?,
    val unavailableReason: String?,
    val windowStart: Instant?,
    val windowEnd: Instant?,
    val windowDegraded: Boolean,
    val unmatchedAssignments: Int,
)

data class AiSeatRecord(
    val seatId: UUID,
    val primaryEmail: String,
    val productId: String,
    val skuId: String,
    val skuName: String,
    val verdict: AiSeatVerdict,
    val notJudgedReason: NotJudgedReason?,
    val geminiEventCount: Int?,
    val lastGeminiActivityAt: Instant?,
    val monthlyAmountMinor: Long?,
    val currency: Currency,
    val provenance: PriceProvenance,
)

@Repository
class AiSeatRepository(private val jdbc: JdbcClient) {

    /**
     * Writes the scan-level record and every seat in one transaction, replacing anything already
     * stored for this job -- so a reader can never see the scan row without its seats, and a
     * retried stage cannot leave duplicates behind.
     */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: AiScanRecord, seats: List<AiSeatRecord>) {
        delete(tenantId, jobId)
        jdbc.sql(
            """insert into ai_scan (scan_job_id, tenant_id, assignments_fetched, activity_fetched, unavailable_reason,
                                    window_start, window_end, window_degraded, unmatched_assignments)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(
            jobId, tenantId, scan.assignmentsFetched, scan.activityFetched, scan.unavailableReason,
            scan.windowStart?.let(Timestamp::from), scan.windowEnd?.let(Timestamp::from),
            scan.windowDegraded, scan.unmatchedAssignments,
        ).update()
        seats.forEach { seat ->
            jdbc.sql(
                """insert into ai_seat (scan_job_id, seat_id, tenant_id, product_id, sku_id, sku_name, verdict,
                                        not_judged_reason, gemini_event_count, last_gemini_activity_at,
                                        monthly_amount_minor, currency, price_provenance)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).params(
                jobId, seat.seatId, tenantId, seat.productId, seat.skuId, seat.skuName, seat.verdict.name,
                seat.notJudgedReason?.name, seat.geminiEventCount, seat.lastGeminiActivityAt?.let(Timestamp::from),
                seat.monthlyAmountMinor, seat.currency.name, seat.provenance.name,
            ).update()
        }
    }

    fun scan(tenantId: UUID, jobId: UUID): AiScanRecord? =
        jdbc.sql(
            """select assignments_fetched, activity_fetched, unavailable_reason, window_start, window_end,
                      window_degraded, unmatched_assignments
               from ai_scan where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId).query { rs, _ ->
            AiScanRecord(
                assignmentsFetched = rs.getBoolean("assignments_fetched"),
                activityFetched = rs.getBoolean("activity_fetched").let { if (rs.wasNull()) null else it },
                unavailableReason = rs.getString("unavailable_reason"),
                windowStart = rs.getTimestamp("window_start")?.toInstant(),
                windowEnd = rs.getTimestamp("window_end")?.toInstant(),
                windowDegraded = rs.getBoolean("window_degraded"),
                unmatchedAssignments = rs.getInt("unmatched_assignments"),
            )
        }.optional().orElse(null)

    /** Joined to `seat` for the address; ordered so a list is stable between reads. */
    fun seats(tenantId: UUID, jobId: UUID): List<AiSeatRecord> =
        jdbc.sql(
            """select a.seat_id, s.primary_email, a.product_id, a.sku_id, a.sku_name, a.verdict, a.not_judged_reason,
                      a.gemini_event_count, a.last_gemini_activity_at, a.monthly_amount_minor, a.currency, a.price_provenance
               from ai_seat a
               join seat s on s.id = a.seat_id and s.tenant_id = a.tenant_id
               where a.tenant_id = ? and a.scan_job_id = ?
               order by s.primary_email, a.sku_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            AiSeatRecord(
                seatId = rs.getObject("seat_id", UUID::class.java),
                primaryEmail = rs.getString("primary_email"),
                productId = rs.getString("product_id"),
                skuId = rs.getString("sku_id"),
                skuName = rs.getString("sku_name"),
                verdict = AiSeatVerdict.valueOf(rs.getString("verdict")),
                notJudgedReason = rs.getString("not_judged_reason")?.let(NotJudgedReason::valueOf),
                geminiEventCount = rs.getInt("gemini_event_count").let { if (rs.wasNull()) null else it },
                lastGeminiActivityAt = rs.getTimestamp("last_gemini_activity_at")?.toInstant(),
                monthlyAmountMinor = rs.getLong("monthly_amount_minor").let { if (rs.wasNull()) null else it },
                currency = Currency.valueOf(rs.getString("currency").trim()),
                provenance = PriceProvenance.valueOf(rs.getString("price_provenance")),
            )
        }.list()

    /** Part of a failed job's cleanup: a FAILED scan must not keep an AI view behind it. */
    /** (seat, sku) of every AI seat [jobId] holds -- what a price override has to re-resolve. */
    fun seatSkus(tenantId: UUID, jobId: UUID): List<Pair<UUID, String>> =
        jdbc.sql("select seat_id, sku_id from ai_seat where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId)
            .query { rs, _ -> rs.getObject("seat_id", UUID::class.java) to rs.getString("sku_id") }
            .list()

    /** Re-prices one AI seat in place after a price override; verdicts and activity are untouched. */
    fun reprice(tenantId: UUID, jobId: UUID, seatId: UUID, skuId: String, monthlyAmountMinor: Long?, provenance: PriceProvenance) {
        jdbc.sql(
            """update ai_seat set monthly_amount_minor = ?, price_provenance = ?
               where tenant_id = ? and scan_job_id = ? and seat_id = ? and sku_id = ?""",
        ).params(monthlyAmountMinor, provenance.name, tenantId, jobId, seatId, skuId).update()
    }

    fun delete(tenantId: UUID, jobId: UUID) {
        jdbc.sql("delete from ai_seat where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from ai_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
    }
}
