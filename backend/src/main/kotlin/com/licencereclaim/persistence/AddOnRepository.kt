package com.licencereclaim.persistence

import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.util.UUID

/** Spec 2026-11-19 §3: what one scan's add-on read could see. A product in [unreadProducts] or [notReadableProducts] is unknown. */
data class AddOnScanRecord(
    val fetched: Boolean,
    val unreadProducts: Set<String>,
    val notReadableProducts: Set<String>,
    val unmatchedAssignments: Int,
    val unavailableReason: String?,
) {
    /** Ruling 273: the products this read listed; none when the read did not run. NOT_READABLE is unread here too. */
    val readProducts: Set<String>
        get() = if (!fetched) emptySet() else AddOnProducts.IDS.toSet() - unreadProducts - notReadableProducts
}

/** One add-on licence on one seat at one scan, with the price it is costed at. */
data class AddOnLicenceRecord(
    val seatId: UUID,
    val productId: String,
    val skuId: String,
    val skuName: String,
    val monthlyAmountMinor: Long?,
    val currency: Currency,
    val provenance: PriceProvenance,
)

@Repository
class AddOnRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** The scan row and every line in one transaction, replacing the job's earlier ones; nothing behind a job no longer in flight. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: AddOnScanRecord, lines: List<AddOnLicenceRecord>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        delete(tenantId, jobId)
        jdbc.sql(
            """insert into addon_scan (scan_job_id, tenant_id, fetched, unread_products, not_readable_products, unmatched_assignments, unavailable_reason)
               values (?, ?, ?, ?::text[], ?::text[], ?, ?)""",
        ).params(
            jobId, tenantId, scan.fetched, scan.unreadProducts.sorted().toTypedArray(), scan.notReadableProducts.sorted().toTypedArray(),
            scan.unmatchedAssignments, scan.unavailableReason,
        ).update()
        val rows = lines.distinctBy { it.seatId to it.skuId }
        if (rows.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into addon_licence (scan_job_id, seat_id, tenant_id, product_id, sku_id, sku_name, monthly_amount_minor, currency, price_provenance)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            rows.map { arrayOf<Any?>(jobId, it.seatId, tenantId, it.productId, it.skuId, it.skuName, it.monthlyAmountMinor, it.currency.name, it.provenance.name) },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): AddOnScanRecord? =
        jdbc.sql("select $SCAN_COLUMNS from addon_scan where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).query { rs, _ -> scanRecord(rs) }.optional().orElse(null)

    /** Ruling 274: the add-on read of the newest finished scan that has one, fetched or not; null when no scan has one. */
    fun latestFinishedScan(tenantId: UUID): AddOnScanRecord? =
        jdbc.sql("select $SCAN_COLUMNS from addon_scan where tenant_id = ? and scan_job_id = ($LATEST_ADDON_SCAN)")
            .params(tenantId, tenantId).query { rs, _ -> scanRecord(rs) }.optional().orElse(null)

    /** Ruling 274: per add-on SKU, the Licensing product of its newest `addon_licence` row in any kept scan. */
    fun latestProductIds(tenantId: UUID): Map<String, String> =
        jdbc.sql(
            """select distinct on (o.sku_id) o.sku_id, o.product_id from addon_licence o
               join scan_job j on j.id = o.scan_job_id and j.tenant_id = o.tenant_id
               where o.tenant_id = ? order by o.sku_id, j.started_at desc""",
        ).params(tenantId).query { rs, _ -> rs.getString("sku_id") to rs.getString("product_id") }.list().toMap()

    private fun scanRecord(rs: ResultSet) = AddOnScanRecord(
        rs.getBoolean("fetched"), texts(rs, "unread_products"), texts(rs, "not_readable_products"), rs.getInt("unmatched_assignments"), rs.getString("unavailable_reason"),
    )

    fun licences(tenantId: UUID, jobId: UUID): List<AddOnLicenceRecord> =
        jdbc.sql(
            """select seat_id, product_id, sku_id, sku_name, monthly_amount_minor, currency, price_provenance
               from addon_licence where tenant_id = ? and scan_job_id = ? order by seat_id, sku_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            AddOnLicenceRecord(
                rs.getObject("seat_id", UUID::class.java), rs.getString("product_id"), rs.getString("sku_id"), rs.getString("sku_name"),
                rs.getLong("monthly_amount_minor").let { if (rs.wasNull()) null else it },
                Currency.valueOf(rs.getString("currency").trim()), PriceProvenance.valueOf(rs.getString("price_provenance")),
            )
        }.list()

    /** (seat, sku) of every add-on line [jobId] holds: what a price change re-resolves. */
    fun seatSkus(tenantId: UUID, jobId: UUID): List<Pair<UUID, String>> =
        jdbc.sql("select seat_id, sku_id from addon_licence where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId)
            .query { rs, _ -> rs.getObject("seat_id", UUID::class.java) to rs.getString("sku_id") }.list()

    /** Re-prices one line in place; the currency travels with the amount (a currency change reprices every kept scan). */
    fun reprice(tenantId: UUID, jobId: UUID, seatId: UUID, skuId: String, monthlyAmountMinor: Long?, currency: Currency, provenance: PriceProvenance) {
        jdbc.sql(
            """update addon_licence set monthly_amount_minor = ?, currency = ?, price_provenance = ?
               where tenant_id = ? and scan_job_id = ? and seat_id = ? and sku_id = ?""",
        ).params(monthlyAmountMinor, currency.name, provenance.name, tenantId, jobId, seatId, skuId).update()
    }

    /** The Licensing product [jobId] saw [skuId] under on [seatId]: the write path needs both ids (Task 12). */
    fun productId(tenantId: UUID, jobId: UUID, seatId: UUID, skuId: String): String? =
        jdbc.sql("select product_id from addon_licence where tenant_id = ? and scan_job_id = ? and seat_id = ? and sku_id = ?")
            .params(tenantId, jobId, seatId, skuId).query(String::class.java).optional().orElse(null)

    fun delete(tenantId: UUID, jobId: UUID) {
        jdbc.sql("delete from addon_licence where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from addon_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
    }

    private fun texts(rs: ResultSet, column: String): Set<String> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as String }?.toSet().orEmpty()

    companion object {
        /**
         * Ruling 274, the one rule for "the add-on read Settings speaks from": the job id of the tenant's newest finished (COMPLETE or
         * PARTIAL) scan with an `addon_scan` row, by `started_at`, fetched or not. A subquery; binds the tenant id once.
         */
        const val LATEST_ADDON_SCAN = """select s.scan_job_id from addon_scan s
               join scan_job j on j.id = s.scan_job_id and j.tenant_id = s.tenant_id
               where s.tenant_id = ? and j.status in ('COMPLETE', 'PARTIAL')
               order by j.started_at desc limit 1"""

        private const val SCAN_COLUMNS = "fetched, unread_products, not_readable_products, unmatched_assignments, unavailable_reason"
    }
}
