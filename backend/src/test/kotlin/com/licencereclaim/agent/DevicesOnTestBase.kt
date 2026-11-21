package com.licencereclaim.agent

import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.google.DeviceEncryption
import com.licencereclaim.google.DeviceStatus
import com.licencereclaim.google.DeviceType
import com.licencereclaim.persistence.DeviceAccountState
import com.licencereclaim.persistence.MobileDeviceRepository
import com.licencereclaim.persistence.MobileDeviceRow
import com.licencereclaim.persistence.MobileDeviceScanRecord
import com.licencereclaim.persistence.MobileDeviceScanStatus
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.util.UUID

/**
 * The agent on with `MOBILE_DEVICES_ENABLED` on: every test that needs the device gate on in Spring shares this one context. Rows
 * are written through the repository for a finished scan, as the stage on the owner's tenant would have written them.
 */
@TestPropertySource(properties = ["licencereclaim.mobile-devices.enabled=true"])
abstract class DevicesOnTestBase : AgentTestBase() {
    @Autowired protected lateinit var deviceRepo: MobileDeviceRepository

    protected fun row(
        seat: UUID, state: DeviceAccountState = DeviceAccountState.ACTIVE, status: DeviceStatus = DeviceStatus.APPROVED,
        compromised: DeviceCompromised = DeviceCompromised.NOT_COMPROMISED, model: String? = "Pixel 8",
        lastSync: Instant? = Instant.parse("2026-11-18T10:00:00Z"), encryption: DeviceEncryption = DeviceEncryption.ENCRYPTED,
        type: DeviceType = DeviceType.ANDROID,
    ) = MobileDeviceRow(seat, state, type, model, "Android 15", status, lastSync, compromised, encryption)

    /** Replaces [job]'s device rows (the job must still be in flight or the lock refuses: the rows are written straight in). */
    protected fun seedDevices(
        tenantId: UUID, job: UUID, rows: List<MobileDeviceRow>, status: MobileDeviceScanStatus = MobileDeviceScanStatus.READ,
        reason: String? = null, unmatched: Int = 0, readAt: Instant = Instant.parse("2026-11-21T08:00:00Z"),
    ) {
        MobileDeviceRepository.deleteRows(jdbc, tenantId, job)
        jdbc.sql("insert into mobile_device_scan (scan_job_id, tenant_id, status, reason, read_at, devices_seen, pages, unmatched_devices) values (?, ?, ?, ?, ?, ?, 1, ?)")
            .params(job, tenantId, status.name, reason, java.sql.Timestamp.from(readAt), rows.size + unmatched, unmatched).update()
        rows.forEach { r ->
            jdbc.sql(
                """insert into mobile_device_seen (tenant_id, scan_job_id, seat_id, account_state, device_type, model, os, status, last_sync_at, compromised, encryption)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).params(tenantId, job, r.seatId, r.accountState.name, r.type.name, r.model, r.os, r.status.name, r.lastSyncAt?.let(java.sql.Timestamp::from), r.compromised.name, r.encryption.name).update()
        }
    }
}
