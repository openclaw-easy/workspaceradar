package com.licencereclaim.persistence

import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.google.DeviceEncryption
import com.licencereclaim.google.DeviceStatus
import com.licencereclaim.google.DeviceType
import com.licencereclaim.google.MobileDeviceParsing
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** Mobile devices spec §4: one scan's device read as a whole. */
enum class MobileDeviceScanStatus { READ, PARTIAL, NOT_GRANTED, REFUSED, FAILED }

/** The seat's state in the roster the scan read (ruling 1005). */
enum class DeviceAccountState { ACTIVE, SUSPENDED, ARCHIVED }

data class MobileDeviceScanRecord(
    val status: MobileDeviceScanStatus,
    val reason: String?,
    val readAt: Instant,
    val devicesSeen: Int,
    val pages: Int,
    val unmatchedDevices: Int,
) {
    /** Rows exist and can be shown: every page, or what a stopped read got. */
    val shown: Boolean get() = status == MobileDeviceScanStatus.READ || status == MobileDeviceScanStatus.PARTIAL
}

/** One `mobile_device_seen` row: no identifier, no address (ruling 1010). */
data class MobileDeviceRow(
    val seatId: UUID,
    val accountState: DeviceAccountState,
    val type: DeviceType,
    val model: String?,
    val os: String?,
    val status: DeviceStatus,
    val lastSyncAt: Instant?,
    val compromised: DeviceCompromised,
    val encryption: DeviceEncryption,
)

@Repository
class MobileDeviceRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** The scan row and its device rows, replacing the job's earlier ones; only while the job is in flight, under its row lock. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: MobileDeviceScanRecord, rows: List<MobileDeviceRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        deleteRows(jdbc, tenantId, jobId)
        jdbc.sql(
            """insert into mobile_device_scan (scan_job_id, tenant_id, status, reason, read_at, devices_seen, pages, unmatched_devices)
               values (?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(
            jobId, tenantId, scan.status.name, scan.reason?.take(MAX_REASON), Timestamp.from(scan.readAt),
            scan.devicesSeen.coerceAtLeast(0), scan.pages.coerceAtLeast(0), scan.unmatchedDevices.coerceAtLeast(0),
        ).update()
        if (rows.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into mobile_device_seen (tenant_id, scan_job_id, seat_id, account_state, device_type, model, os, status, last_sync_at,
                                               compromised, encryption)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            rows.map { r ->
                arrayOf<Any?>(
                    tenantId, jobId, r.seatId, r.accountState.name, r.type.name, MobileDeviceParsing.text(r.model), MobileDeviceParsing.text(r.os),
                    r.status.name, r.lastSyncAt?.let(Timestamp::from), r.compromised.name, r.encryption.name,
                )
            },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): MobileDeviceScanRecord? =
        jdbc.sql("select status, reason, read_at, devices_seen, pages, unmatched_devices from mobile_device_scan where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).query { rs, _ ->
                MobileDeviceScanRecord(
                    MobileDeviceScanStatus.valueOf(rs.getString("status")), rs.getString("reason"), rs.getTimestamp("read_at").toInstant(),
                    rs.getInt("devices_seen"), rs.getInt("pages"), rs.getInt("unmatched_devices"),
                )
            }.optional().orElse(null)

    /**
     * Ruling 1041 (final review M-3, ruling 933 carried over): whether the tenant's latest finished scan asked Google for the devices and
     * was told the token may not read them (REFUSED `PERMISSION_DENIED`, ruling 1031). Then "Allow again" starts a scan at once.
     */
    fun latestReadDenied(tenantId: UUID): Boolean =
        jdbc.sql(
            """select s.status = 'REFUSED' and s.reason = ? from scan_job j
               left join mobile_device_scan s on s.tenant_id = j.tenant_id and s.scan_job_id = j.id
               where j.tenant_id = ? and j.status in ('COMPLETE', 'PARTIAL') order by j.started_at desc limit 1""",
        ).params(com.licencereclaim.google.MobileDeviceRead.PERMISSION_DENIED, tenantId).query { rs, _ -> rs.getBoolean(1) }.optional().orElse(false)

    /** The scan's rows, in a stable order (seat, then last sync, newest first). */
    fun devices(tenantId: UUID, jobId: UUID): List<MobileDeviceRow> =
        jdbc.sql(
            """select seat_id, account_state, device_type, model, os, status, last_sync_at, compromised, encryption
               from mobile_device_seen where tenant_id = ? and scan_job_id = ?
               order by seat_id, last_sync_at desc nulls last, device_type, model nulls last, os nulls last""",
        ).params(tenantId, jobId).query { rs, _ ->
            MobileDeviceRow(
                seatId = rs.getObject("seat_id", UUID::class.java),
                accountState = DeviceAccountState.valueOf(rs.getString("account_state")),
                type = DeviceType.valueOf(rs.getString("device_type")),
                model = rs.getString("model"), os = rs.getString("os"),
                status = DeviceStatus.valueOf(rs.getString("status")),
                lastSyncAt = rs.getTimestamp("last_sync_at")?.toInstant(),
                compromised = DeviceCompromised.valueOf(rs.getString("compromised")),
                encryption = DeviceEncryption.valueOf(rs.getString("encryption")),
            )
        }.list()

    /**
     * People's count (ruling 1018, review N-3): devices per seat among [seatIds], for this scan, leaving out devices whose account was
     * wiped or is being wiped, so the line never reads "still on a phone" for them. A seat with none is absent.
     */
    fun countsBySeat(tenantId: UUID, jobId: UUID, seatIds: Collection<UUID>): Map<UUID, Int> =
        if (seatIds.isEmpty()) emptyMap()
        else jdbc.sql(
            """select seat_id, count(*) as n from mobile_device_seen
               where tenant_id = ? and scan_job_id = ? and seat_id = any(?) and status not in ('WIPED', 'WIPING') group by seat_id""",
        ).params(tenantId, jobId, seatIds.toTypedArray()).query { rs, _ -> rs.getObject("seat_id", UUID::class.java) to rs.getInt("n") }.list().toMap()

    companion object {
        const val MAX_REASON = 120

        /** The two tables, children first: what [ScanResultRepository.deleteResults] clears for a failed scan. */
        val TABLES = listOf("mobile_device_seen", "mobile_device_scan")

        fun deleteRows(jdbc: JdbcClient, tenantId: UUID, jobId: UUID) {
            TABLES.forEach { table -> jdbc.sql("delete from $table where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update() }
        }
    }
}
