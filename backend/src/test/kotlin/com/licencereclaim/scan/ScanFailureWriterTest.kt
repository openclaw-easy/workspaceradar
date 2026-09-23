package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

/**
 * README known gap 2, closed. The old delete-then-mark ordering in both failure paths could
 * strip a `COMPLETE` job's evidence and then decline to fail the job -- leaving a scan that
 * still claims success with nothing behind it. These tests pin the outcome of that interleave
 * directly rather than trying to hit the millisecond window: a job that is already terminal is
 * exactly the state the losing racer observes when its guarded UPDATE is refused.
 */
class ScanFailureWriterTest(
    @Autowired val failures: ScanFailureWriter,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val tenants: TenantRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    @SpyBean
    lateinit var jobs: ScanJobRepository

    @SpyBean
    lateinit var results: ScanResultRepository

    private fun evidenceRowCount(tenantId: UUID, jobId: UUID): Int =
        listOf("seat_activity", "dormancy_verdict", "savings_line").sumOf { table ->
            jdbc.sql("select count(*) from $table where tenant_id = ? and scan_job_id = ?")
                .params(tenantId, jobId).query(Int::class.java).single()
        }

    /** A real fixture scan, run to COMPLETE, with verdicts and savings lines behind it. */
    private fun completedScan(tag: String): Pair<UUID, UUID> {
        val tenant = tenants.create("C-fail-$tag", "fail-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    @Test
    fun `a job that already finished keeps its evidence when a loser tries to fail it`() {
        val (tenantId, jobId) = completedScan("complete")
        val before = evidenceRowCount(tenantId, jobId)
        assertThat(before).describedAs("the fixture scan must actually produce evidence").isGreaterThan(0)

        val reaped = failures.failAndClear(tenantId, jobId, StaleJobReaper.ERROR_CODE, "swept")

        assertThat(reaped).describedAs("the guarded UPDATE must refuse a terminal job").isFalse()
        assertThat(jobs.find(tenantId, jobId)!!.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(evidenceRowCount(tenantId, jobId))
            .describedAs("this is the bug: a COMPLETE job must never lose its evidence to a losing reaper")
            .isEqualTo(before)
    }

    @Test
    fun `a job still in flight is failed and its evidence cleared`() {
        val tenant = tenants.create("C-fail-inflight", "fail-inflight.test")
        val job = jobs.create(tenant.id, 90)

        val reaped = failures.failAndClear(tenant.id, job.id, StaleJobReaper.ERROR_CODE, "swept")

        assertThat(reaped).isTrue()
        val after = jobs.find(tenant.id, job.id)!!
        assertThat(after.status).isEqualTo(ScanStatus.FAILED)
        assertThat(after.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
        assertThat(evidenceRowCount(tenant.id, job.id)).isZero()
    }

    @Test
    fun `if clearing the evidence throws, the FAILED mark rolls back with it`() {
        val (tenantId, jobId) = completedScan("rollback")
        // Force the job in-flight again so the guarded UPDATE will claim it, then make the
        // delete that follows explode inside the same transaction.
        jdbc.sql("update scan_job set status = ?, finished_at = null where id = ?")
            .params(ScanStatus.ROSTER_READY.name, jobId).update()
        val before = evidenceRowCount(tenantId, jobId)
        assertThat(before).isGreaterThan(0)

        // doThrow().whenever(spy) rather than whenever(spy.call()) -- the latter invokes the
        // real method with Mockito's null matchers while stubbing, which a Kotlin non-null
        // parameter rejects before the stub is ever installed.
        doThrow(RuntimeException("delete blew up")).whenever(results).deleteResults(any(), any())

        assertThatThrownBy { failures.failAndClear(tenantId, jobId, StaleJobReaper.ERROR_CODE, "swept") }
            .hasMessageContaining("delete blew up")

        assertThat(jobs.find(tenantId, jobId)!!.status)
            .describedAs("a half-applied failure is the state the transaction exists to prevent")
            .isEqualTo(ScanStatus.ROSTER_READY)
        assertThat(evidenceRowCount(tenantId, jobId)).isEqualTo(before)
    }
}
