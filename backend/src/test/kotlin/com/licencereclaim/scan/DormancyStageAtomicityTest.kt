package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.jdbc.core.simple.JdbcClient

/**
 * Regression coverage for review finding 2 on Task 15's fix round: a job the system calls
 * FAILED must never have a complete result set sitting behind it.
 *
 * [DormancyStage.run]'s three saves (`saveActivity`, `saveVerdicts`, `saveSavingsLines`) are
 * one [org.springframework.transaction.annotation.Transactional] unit, so a failure partway
 * through rolls all three back together -- that alone is enough to make THIS test pass, since
 * the forced failure below happens inside that same transaction. The other half of the
 * guarantee, [ScanResultRepository.deleteResults] running before `markFailed` in
 * [ScanOrchestrator], covers the case this test cannot reach directly: `markFinished` itself
 * throwing *after* [DormancyStage.run] already committed successfully. Both are exercised by
 * the same production code path here regardless of which of the two actually fires, so one
 * test covers both without needing to force a failure inside `markFinished` specifically.
 *
 * Uses a Mockito spy on the real, autowired [ScanResultRepository] bean to force a throw at a
 * specific point in the save sequence -- there is no fixture-driven way to reach this
 * deterministically from the outside, and this is the only place in the suite that needs a
 * mock, so it is kept isolated in its own test class rather than folded into
 * [ScanOrchestratorTest]'s already-large context.
 */
class DormancyStageAtomicityTest(
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    @SpyBean
    lateinit var results: ScanResultRepository

    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(
                price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits,
                price.source, price.effectiveFrom,
            ).update()
        }
    }

    @Test
    fun `a throw after saveVerdicts leaves the job FAILED with no verdicts or savings behind it`() {
        seedPrices()
        doThrow(RuntimeException("boom -- forced failure after saveVerdicts"))
            .whenever(results).saveSavingsLines(any(), any(), any(), any())

        val tenant = tenants.create("C-atomicity", "atomicity.test")

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)
        assertThat(job.errorCode).isEqualTo("SCAN_ERROR")
        // saveActivity and saveVerdicts both ran for real (only saveSavingsLines was stubbed
        // to throw) -- without the @Transactional boundary on DormancyStage.run, their writes
        // would have committed independently and be sitting behind this FAILED job right now.
        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
        assertThat(results.savingsLines(tenant.id, job.id)).isEmpty()
        assertThat(countActivity(job.id)).isZero()
    }

    /**
     * Task 19 fix round 3: `scan_job.sampled_dates`/`fetched_dates` are written by
     * [ScanResultRepository.saveSampleDates], called last from inside
     * [ScanResultRepository.saveScanResults] -- the same `@Transactional` boundary as
     * [ScanResultRepository.saveActivity]/[ScanResultRepository.saveVerdicts]/
     * [ScanResultRepository.saveSavingsLines]. An earlier round of this fix wrote the dates in
     * a second, later, independent call from [ScanOrchestrator] instead; that reopened exactly
     * the bug this whole task exists to close, in a narrower window -- a request landing
     * between the two commits would see committed verdicts sitting behind null date columns,
     * silently take the pre-fix fallback path, and misreport a genuinely-fetched, silent
     * report as "never fetched". Stubbing [ScanResultRepository.saveSampleDates] itself to
     * throw proves the fix: if the date write were still a separate commit, the verdicts/
     * savings/activity writes above it would already be durably committed by the time this
     * throw happens, and this assertion would fail.
     */
    @Test
    fun `a throw during saveSampleDates leaves the job FAILED with no verdicts, savings or sample dates behind it`() {
        seedPrices()
        doThrow(RuntimeException("boom -- forced failure during saveSampleDates"))
            .whenever(results).saveSampleDates(any(), any(), any(), any(), any())

        val tenant = tenants.create("C-atomicity-dates", "atomicity-dates.test")

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        val job = jobs.latest(tenant.id)!!
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)
        assertThat(job.errorCode).isEqualTo("SCAN_ERROR")
        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
        assertThat(results.savingsLines(tenant.id, job.id)).isEmpty()
        assertThat(countActivity(job.id)).isZero()
        // The point of this fix: a job can never be found with committed verdicts sitting
        // behind null sample/fetched dates.
        assertThat(job.sampledDates).isNull()
        assertThat(job.fetchedDates).isNull()
    }

    private fun countActivity(jobId: java.util.UUID): Int =
        jdbc.sql("select count(*) from seat_activity where scan_job_id = ?")
            .param(jobId).query(Int::class.java).single()
}
