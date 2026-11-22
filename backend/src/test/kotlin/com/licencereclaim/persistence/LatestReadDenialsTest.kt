package com.licencereclaim.persistence

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.auth.GrantFeature
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Rulings 933 and 1041 (final review M-3): each read grant's "Google refused the latest read" is answered by that read's own row on
 * the latest finished scan, and by nothing else.
 */
class LatestReadDenialsTest : ApiTestBase() {
    @Autowired lateinit var denials: LatestReadDenials

    private val at = Timestamp.from(Instant.parse("2026-11-21T08:00:00Z"))

    private fun device(t: UUID, j: UUID, status: String, reason: String?) {
        jdbc.sql("delete from mobile_device_scan where scan_job_id = ?").param(j).update()
        jdbc.sql("insert into mobile_device_scan (scan_job_id, tenant_id, status, reason, read_at, devices_seen, pages, unmatched_devices) values (?, ?, ?, ?, ?, 0, 1, 0)")
            .params(j, t, status, reason, at).update()
    }

    private fun groups(t: UUID, j: UUID, list: String, settings: String, members: String) {
        jdbc.sql("delete from groups_audit_scan where scan_job_id = ?").param(j).update()
        jdbc.sql(
            """insert into groups_audit_scan (scan_job_id, tenant_id, list_status, settings_status, members_status, reason, groups_listed,
                                              list_complete, groups_examined, settings_read, members_read, members_partial, read_at, absent_groups)
               values (?, ?, ?, ?, ?, null, 0, false, 0, 0, 0, 0, ?, '{}'::text[])""",
        ).params(j, t, list, settings, members, at).update()
    }

    private fun alerts(t: UUID, j: UUID, state: String, reason: String?) {
        jdbc.sql("delete from alert_center_scan where scan_job_id = ?").param(j).update()
        jdbc.sql("insert into alert_center_scan (scan_job_id, tenant_id, read_state, reason, window_start, window_end) values (?, ?, ?, ?, ?, ?)")
            .params(j, t, state, reason, at, at).update()
    }

    private fun denied(t: UUID) = GrantFeature.entries.filter { denials.latestReadDenied(t, it) }.toSet()

    @Test
    fun `each read answers only from its own row, and nothing read means no retry`() {
        val (t, j) = runFixtureScan("read-denials")
        assertThat(denied(t)).describedAs("no read row at all").isEmpty()

        device(t, j, "REFUSED", "PERMISSION_DENIED")
        assertThat(denied(t)).containsExactly(GrantFeature.DEVICES_READ)
        device(t, j, "REFUSED", "SERVICE_DISABLED")
        assertThat(denied(t)).describedAs("only Google's PERMISSION_DENIED").isEmpty()
        device(t, j, "READ", null)

        groups(t, j, "READ", "PERMISSION_DENIED", "READ")
        assertThat(denied(t)).describedAs("any part refused").containsExactly(GrantFeature.GROUPS_READ)
        groups(t, j, "PERMISSION_DENIED", "PERMISSION_DENIED", "PERMISSION_DENIED")
        assertThat(denied(t)).containsExactly(GrantFeature.GROUPS_READ)
        groups(t, j, "READ", "READ", "FAILED")
        assertThat(denied(t)).isEmpty()

        alerts(t, j, "UNREAD", "PERMISSION_DENIED")
        assertThat(denied(t)).containsExactly(GrantFeature.ALERT_CENTER)
    }
}
