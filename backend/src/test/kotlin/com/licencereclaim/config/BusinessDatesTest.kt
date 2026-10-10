package com.licencereclaim.config

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.report.ReportFactsLoader
import com.licencereclaim.scan.MonitoringScheduler
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.test.web.servlet.get
import java.time.LocalDate

/**
 * Audit 2026-10-10, finding 6: every "today" comes from [BusinessCalendar] -- the admin's day
 * for anything compared with a date they chose, Google's UTC day for anything asked of Google --
 * never from the JVM's default zone. The calendar is pinned to dates the wall clock is not on,
 * so a `LocalDate.now()` left anywhere on these paths shows up as a different date.
 */
class BusinessDatesTest : ApiTestBase() {

    @SpyBean lateinit var calendar: BusinessCalendar
    @SpyBean lateinit var loader: ReportFactsLoader
    @SpyBean lateinit var monitoring: MonitoringScheduler

    @Test
    fun `a scan started with no date samples Google's reports from the calendar's report day`() {
        doReturn(FixtureDomain.TODAY).whenever(calendar).reportDay()
        seedPrices()
        val tenant = tenants.create("C-dates-scan", "dates-scan.test")

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client)

        assertThat(job.status).describedAs("the fixture's data is only found from its own date").isEqualTo(ScanStatus.COMPLETE)
    }

    @Test
    fun `the report is dated with the business day`() {
        val (tenantId, jobId) = runFixtureScan("dates-report")
        val businessDay = LocalDate.of(2031, 1, 1)
        doReturn(businessDay).whenever(calendar).today()

        mockMvc.get("/api/v1/scans/$jobId/report.pdf") { signedIn(tenantId) }.andExpect { status { isOk() } }

        verify(loader).load(any(), any(), eq(businessDay))
    }

    @Test
    fun `the monitoring sweep scans as of the calendar's report day`() {
        val reportDay = LocalDate.of(2031, 1, 1)
        doReturn(reportDay).whenever(calendar).reportDay()

        monitoring.sweep()

        verify(monitoring).runDue(any(), eq(reportDay))
    }
}
