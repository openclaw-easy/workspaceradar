package com.licencereclaim.billing

import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Billing's decisions, for every gate and the billing endpoints (spec §4). [isPaid] is the one
 * place a gate asks; while billing is not active for a tenant it answers true.
 */
@Service
class BillingService(
    private val props: BillingProperties,
    private val accounts: BillingAccountRepository,
    private val catalog: PriceCatalog,
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
) : Entitlement {

    override fun isPaid(tenant: Tenant): Boolean = isPaid(tenant, Instant.now())

    fun isPaid(tenant: Tenant, now: Instant): Boolean {
        val active = active(tenant, now)
        return paid(tenant, active, if (active) accounts.find(tenant.googleCustomerId) else null, now)
    }

    /** The one entitlement decision, shared by [isPaid] and [status]. */
    private fun paid(tenant: Tenant, active: Boolean, account: BillingAccount?, now: Instant): Boolean =
        !active || EntitlementRules.isPaid(true, complimentary(tenant), account, now)

    /** Distinct seats holding a licence in the latest COMPLETE or PARTIAL scan; null before one exists. */
    fun licensedUsers(tenantId: UUID): Int? =
        jobs.latestFinished(tenantId)?.let { results.licensedUserCount(tenantId, it.id) }

    /** Why a manual scan is refused, or null when it may start (spec §4.3). */
    fun freeScanBlock(tenant: Tenant, now: Instant = Instant.now()): FreeScanBlock? {
        if (isPaid(tenant, now)) return null
        val next = EntitlementRules.nextFreeScanAt(jobs.lastCompletedManualStart(tenant.id), now) ?: return null
        return FreeScanBlock(next, jobs.latestFinished(tenant.id)?.id)
    }

    fun status(tenant: Tenant, now: Instant = Instant.now()): BillingStatus {
        val active = active(tenant, now)
        val users = licensedUsers(tenant.id)
        val account = if (active) accounts.find(tenant.googleCustomerId) else null
        val paid = paid(tenant, active, account, now)
        return BillingStatus(
            active = active,
            paid = paid,
            complimentary = active && complimentary(tenant),
            tier = users?.let(Tier::forLicensedUsers),
            licensedUsers = users,
            account = account,
            nextFreeScanAt = if (active && !paid) EntitlementRules.nextFreeScanAt(jobs.lastCompletedManualStart(tenant.id), now) else null,
            chargesFrom = props.chargesFrom?.takeIf { props.noticeShownOn(utcDay(now)) },
            prices = if (active) catalog.all else emptyList(),
        )
    }

    private fun active(tenant: Tenant, now: Instant): Boolean = props.activeFor(tenant.googleCustomerId, utcDay(now))

    private fun complimentary(tenant: Tenant): Boolean = tenant.googleCustomerId in props.compCustomerIds

    private fun utcDay(now: Instant): LocalDate = now.atZone(ZoneOffset.UTC).toLocalDate()
}
