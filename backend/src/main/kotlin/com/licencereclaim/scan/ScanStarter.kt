package com.licencereclaim.scan

import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.billing.BillingService
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.util.UUID

/** What [com.licencereclaim.auth.TenantProvisioner] calls once a security-read grant added a scope (ruling 390). */
fun interface GrantScanStarter {
    /** Never throws: the grant is stored whatever happens here. Returns the scan now running, if there is one. */
    fun startAfterGrant(tenantId: UUID): UUID?

    companion object {
        val NONE = GrantScanStarter { null }
    }
}

/**
 * Settings audit spec §5, ruling 390: a `SECURITY_READ` grant that added a scope starts a scan at once, so Security fills
 * without a second click. It is the admin's own start ([ScanTrigger.MANUAL]) at the threshold of the tenant's last finished
 * scan (consecutive scans compare). No rate limit applies (the app has no daily manual-scan limit, for a click either); what
 * bounds it is that each start needs a Google consent screen the admin completed and that added a scope, one scan at a time
 * per tenant ([ScanOrchestrator.startIfIdle]), and the free-scan rule below.
 *
 * Two cases start nothing here (ruling 516): a scan already running, and a free tenant whose free scan is used, as a click
 * would be refused (billing spec §4.3); the grant is kept either way. A running scan cannot use the grant (its token was
 * minted before it, ruling 538): it reads the scopes it started with, and once finished asks this starter for one more
 * scan ([ScanOrchestrator]), under the same free-scan rule.
 */
@Component
class ScanStarter(
    // Lazy: the orchestrator's graph reaches the provisioner that holds this.
    @Lazy private val orchestrator: ScanOrchestrator,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    @Lazy private val oauth: GoogleOAuthService,
    private val restClient: RestClient,
    @Lazy private val billing: BillingService,
    /** The scan's date, as for an admin's click: Google's report day. */
    private val calendar: BusinessCalendar = BusinessCalendar(),
) : GrantScanStarter {
    private val log = LoggerFactory.getLogger(ScanStarter::class.java)

    override fun startAfterGrant(tenantId: UUID): UUID? = try {
        val tenant = tenants.find(tenantId)
        when {
            tenant == null -> null
            billing.freeScanBlock(tenant) != null -> {
                log.info("tenant {}: security-read grant stored; no scan started, the free scan is used", tenantId)
                null
            }
            else -> {
                val threshold = jobs.latestFinished(tenantId)?.thresholdDays ?: DormancyEngine.DEFAULT_THRESHOLD_DAYS
                val clientFor = orchestrator.httpClientFor(restClient, oauth.accessTokenSource(tenantId), tenant.googleCustomerId)
                when (val outcome = orchestrator.startIfIdle(tenantId, threshold, ScanTrigger.MANUAL, clientFor, calendar.reportDay())) {
                    is ScanOrchestrator.StartOutcome.Started -> outcome.job.id.also { log.info("tenant {}: scan {} started after a security-read grant", tenantId, it) }
                    is ScanOrchestrator.StartOutcome.Busy -> outcome.inFlight.id
                }
            }
        }
    } catch (e: Exception) {
        log.warn("tenant {}: no scan started after a security-read grant ({})", tenantId, e.javaClass.simpleName)
        null
    }
}
