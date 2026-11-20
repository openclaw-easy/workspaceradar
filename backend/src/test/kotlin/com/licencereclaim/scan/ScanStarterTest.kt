package com.licencereclaim.scan

import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.billing.BillingService
import com.licencereclaim.billing.FreeScanBlock
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.web.client.RestClient
import java.time.Instant
import java.util.UUID

/** Ruling 390, 516: the scan a security-read grant starts. */
class ScanStarterTest {
    private val orchestrator: ScanOrchestrator = mock()
    private val tenants: TenantRepository = mock()
    private val jobs: ScanJobRepository = mock()
    private val oauth: GoogleOAuthService = mock()
    private val billing: BillingService = mock()
    private val starter = ScanStarter(orchestrator, tenants, jobs, oauth, RestClient.builder().build(), billing)
    private val tenant = Tenant(UUID.randomUUID(), "C-start", "start.test", Currency.EUR, PlanType.UNKNOWN, null)

    private fun job(threshold: Int) = ScanJob(UUID.randomUUID(), tenant.id, ScanStatus.COMPLETE, null, threshold, null, null, null, null, null, null)

    @Test
    fun `starts the admin's own scan at the last finished scan's threshold`() {
        whenever(tenants.find(tenant.id)).thenReturn(tenant)
        whenever(jobs.latestFinished(tenant.id)).thenReturn(job(60))
        whenever(oauth.accessTokenSource(eq(tenant.id), any())).thenReturn { "t" }
        whenever(orchestrator.httpClientFor(any(), any(), eq("C-start"))).thenReturn { _ -> error("never built here") }
        val started = job(60)
        whenever(orchestrator.startIfIdle(eq(tenant.id), eq(60), eq(ScanTrigger.MANUAL), any(), any())).thenReturn(ScanOrchestrator.StartOutcome.Started(started))

        assertThat(starter.startAfterGrant(tenant.id)).isEqualTo(started.id)
    }

    @Test
    fun `uses the default threshold before any scan, and answers the running scan when one is in flight`() {
        whenever(tenants.find(tenant.id)).thenReturn(tenant)
        whenever(oauth.accessTokenSource(eq(tenant.id), any())).thenReturn { "t" }
        whenever(orchestrator.httpClientFor(any(), any(), any())).thenReturn { _ -> error("never built here") }
        val running = job(DormancyEngine.DEFAULT_THRESHOLD_DAYS)
        whenever(orchestrator.startIfIdle(eq(tenant.id), eq(DormancyEngine.DEFAULT_THRESHOLD_DAYS), eq(ScanTrigger.MANUAL), any(), any()))
            .thenReturn(ScanOrchestrator.StartOutcome.Busy(running))

        assertThat(starter.startAfterGrant(tenant.id)).isEqualTo(running.id)
    }

    @Test
    fun `starts nothing for a free tenant whose free scan is used, for a tenant gone, or when starting fails`() {
        whenever(tenants.find(tenant.id)).thenReturn(tenant)
        whenever(billing.freeScanBlock(eq(tenant), any())).thenReturn(FreeScanBlock(Instant.now().plusSeconds(3600), null))
        assertThat(starter.startAfterGrant(tenant.id)).isNull()
        verify(orchestrator, never()).startIfIdle(any(), any(), any(), any(), any())

        assertThat(starter.startAfterGrant(UUID.randomUUID())).describedAs("no such tenant").isNull()

        whenever(billing.freeScanBlock(eq(tenant), any())).thenReturn(null)
        whenever(oauth.accessTokenSource(eq(tenant.id), any())).thenThrow(IllegalStateException("boom"))
        assertThat(starter.startAfterGrant(tenant.id)).describedAs("never throws to the grant").isNull()
    }
}
