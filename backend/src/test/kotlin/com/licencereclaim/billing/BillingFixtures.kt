package com.licencereclaim.billing

import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * A finished scan with exactly [licensedUsers] seats holding a licence, written straight into the
 * tables a real scan writes. Billing reads only `scan_job` and `seat_licence`, so this is the whole
 * input it sees; a fixture-domain scan (316 licensed users) cannot sit on the 25/26 boundary.
 */
fun seedFinishedScan(
    jdbc: JdbcClient,
    tenantId: UUID,
    licensedUsers: Int,
    status: ScanStatus = ScanStatus.COMPLETE,
    trigger: ScanTrigger = ScanTrigger.MANUAL,
    startedAt: Instant = Instant.now(),
    errorCode: String? = null,
    unlicensedUsers: Int = 0,
    licencesPerUser: Int = 1,
): UUID {
    val jobId = UUID.randomUUID()
    jdbc.sql(
        """insert into scan_job (id, tenant_id, status, threshold_days, trigger, started_at, last_progress_at, error_code)
           values (?, ?, ?, 90, ?, ?, ?, ?)""",
    ).params(jobId, tenantId, status.name, trigger.name, Timestamp.from(startedAt), Timestamp.from(startedAt), errorCode).update()
    repeat(licensedUsers + unlicensedUsers) { i ->
        val seatId = UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time)
               values (?, ?, ?, ?, false, false, '/', now())""",
        ).params(seatId, tenantId, "u-$jobId-$i", "u$i-$jobId@seed.test").update()
        if (i < licensedUsers) {
            repeat(licencesPerUser) { k ->
                jdbc.sql(
                    """insert into seat_licence (id, tenant_id, scan_job_id, seat_id, product_id, sku_id, sku_name)
                       values (?, ?, ?, ?, 'Google-Apps', ?, ?)""",
                ).params(UUID.randomUUID(), tenantId, jobId, seatId, "sku-$k", "SKU $k").update()
            }
        }
    }
    return jobId
}
