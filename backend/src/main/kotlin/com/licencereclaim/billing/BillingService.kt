package com.licencereclaim.billing

import com.licencereclaim.analytics.FunnelAnalytics
import com.licencereclaim.analytics.FunnelEvent
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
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
    private val gateway: StripeGateway,
    private val analytics: FunnelAnalytics,
    private val tenants: TenantRepository,
) : Entitlement, ScanBillingListener, DisconnectBilling {

    private val log = LoggerFactory.getLogger(BillingService::class.java)

    /**
     * Spec §4.7: the admin is leaving, so billing them further would be over-charging. A live
     * subscription is set to end with the period already paid. Throws on a Stripe failure; the
     * caller logs it, and [cancelOrphans] retries.
     */
    override fun tenantDisconnected(googleCustomerId: String) {
        if (!props.stripeConfigured) return
        val account = accounts.find(googleCustomerId) ?: return
        val subscriptionId = account.stripeSubscriptionId ?: return
        if (account.cancelAtPeriodEnd || account.status !in EntitlementRules.LIVE_STATUSES) return
        gateway.cancelAtPeriodEnd(subscriptionId)
        syncSubscription(subscriptionId, googleCustomerId)
        log.info("subscription {} of disconnected domain set to end with its period", subscriptionId)
    }

    /** Live subscriptions whose domain is gone (a disconnect that met a Stripe failure). Returns how many were ended. */
    fun cancelOrphans(): Int =
        accounts.orphanedLive().count { account ->
            try {
                tenantDisconnected(account.googleCustomerId)
                true
            } catch (e: Exception) {
                log.warn("could not end subscription {} of a disconnected domain; next sweep retries", account.stripeSubscriptionId, e)
                false
            }
        }

    fun pruneEvents(olderThan: Instant): Int = accounts.pruneEvents(olderThan)

    fun pruneEndedAccounts(now: Instant): Int = accounts.pruneEnded(now.minus(BillingAccountRepository.ENDED_RETENTION))

    sealed interface CheckoutOutcome {
        data class Redirect(val url: String) : CheckoutOutcome
        data object AlreadyPaid : CheckoutOutcome
        data object NoScanYet : CheckoutOutcome
        data object Unavailable : CheckoutOutcome
    }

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

    /**
     * A Stripe Checkout Session for the tier the latest scan implies (spec §4.4). The stored
     * subscription is re-fetched first: a payer whose webhook was lost is found paid and not sold a
     * second plan.
     */
    fun startCheckout(tenant: Tenant, interval: BillingInterval, now: Instant = Instant.now()): CheckoutOutcome {
        if (!active(tenant, now)) return CheckoutOutcome.Unavailable
        accounts.find(tenant.googleCustomerId)?.stripeSubscriptionId?.let { syncSubscription(it, tenant.googleCustomerId) }
        if (isPaid(tenant, now)) return CheckoutOutcome.AlreadyPaid
        val users = licensedUsers(tenant.id) ?: return CheckoutOutcome.NoScanYet
        // A customer may already have paid (webhooks lost, tab closed) or have a session open (double
        // click, two tabs): ask Stripe before selling again, or two live subscriptions could bill one customer.
        accounts.find(tenant.googleCustomerId)?.let { existing ->
            gateway.liveSubscriptions(existing.stripeCustomerId).firstOrNull()?.let {
                store(it, tenant.googleCustomerId)
                return CheckoutOutcome.AlreadyPaid
            }
            gateway.openCheckoutUrl(existing.stripeCustomerId)?.let { return CheckoutOutcome.Redirect(it) }
        }
        val lookupKey = LookupKeys.of(Tier.forLicensedUsers(users), interval)
        val account = accounts.find(tenant.googleCustomerId)
            ?: accounts.createIfAbsent(tenant.googleCustomerId, gateway.createCustomer(tenant.googleCustomerId, tenant.primaryDomain), now)
        val session = gateway.createCheckoutSession(
            CheckoutRequest(
                customerId = account.stripeCustomerId,
                priceId = catalog.price(lookupKey).id,
                googleCustomerId = tenant.googleCustomerId,
                successUrl = "${props.appBaseUrl}/?view=settings&checkout=success&session_id={CHECKOUT_SESSION_ID}",
                cancelUrl = "${props.appBaseUrl}/?view=settings&checkout=cancelled",
            ),
        )
        analytics.record(FunnelEvent.CHECKOUT_STARTED, null, LookupKeys.analyticsLabel(lookupKey))
        return CheckoutOutcome.Redirect(session.url ?: error("Stripe returned Checkout Session ${session.id} without a URL"))
    }

    /** The customer portal (spec §4.6), or null when billing is not active or there is no Stripe customer. */
    fun manageUrl(tenant: Tenant): String? {
        if (!active(tenant, Instant.now())) return null
        val account = accounts.find(tenant.googleCustomerId) ?: return null
        return gateway.portalSession(account.stripeCustomerId, "${props.appBaseUrl}/?view=settings")
    }

    /**
     * The success page's direct sync (spec §4.5): only a session whose `client_reference_id` is the
     * caller's own. False for anything else, which the controller answers as 404.
     */
    fun syncCheckout(tenant: Tenant, sessionId: String): Boolean {
        if (!active(tenant, Instant.now()) || !SESSION_ID.matches(sessionId)) return false
        val session = gateway.checkoutSession(sessionId) ?: return false
        if (session.clientReferenceId != tenant.googleCustomerId) return false
        session.subscriptionId?.let { syncSubscription(it, tenant.googleCustomerId) }
        return true
    }

    /**
     * Fetches [subscriptionId] from Stripe and stores what Stripe says now (spec §4.5 step 3): never
     * an event's snapshot. The domain is found by its Stripe customer, then the subscription's
     * metadata, then [googleCustomerIdHint]. An old subscription's late news never replaces a newer
     * live one. Records `subscription_started` / `subscription_ended` on a real transition.
     */
    fun syncSubscription(subscriptionId: String, googleCustomerIdHint: String?): BillingAccount? {
        return store(gateway.subscription(subscriptionId), googleCustomerIdHint)
    }

    private fun store(subscription: StripeSubscription, googleCustomerIdHint: String?): BillingAccount? {
        // Taken after the fetch, on the same clock as createIfAbsent's stamp, so a fresh row never outranks it.
        val fetchedAt = Instant.now()
        val googleCustomerId = accounts.findByStripeCustomer(subscription.customerId)?.googleCustomerId
            ?: subscription.googleCustomerId
            ?: googleCustomerIdHint
        if (googleCustomerId == null) {
            log.warn("Stripe subscription {} belongs to no known domain; ignored", subscription.id)
            return null
        }
        val before = accounts.find(googleCustomerId)
        val replacesLiveOne = before?.stripeSubscriptionId != null && before.stripeSubscriptionId != subscription.id &&
            before.status in EntitlementRules.LIVE_STATUSES
        if (replacesLiveOne && subscription.status !in EntitlementRules.LIVE_STATUSES) {
            log.info("ignored ended subscription {}: domain has a newer live one", subscription.id)
            return before
        }
        if (accounts.storeSubscription(googleCustomerId, subscription, fetchedAt)) recordTransition(before, subscription)
        return accounts.find(googleCustomerId)
    }

    private fun recordTransition(before: BillingAccount?, subscription: StripeSubscription) {
        val label = subscription.priceLookupKey?.let(LookupKeys::analyticsLabel)
        val sameSubscription = before?.stripeSubscriptionId == subscription.id
        val wasPaying = sameSubscription && before?.status in EntitlementRules.PAID_STATUSES
        val isPaying = subscription.status in EntitlementRules.PAID_STATUSES
        if (isPaying && !wasPaying && subscription.status != "past_due") analytics.record(FunnelEvent.SUBSCRIPTION_STARTED, null, label)
        if (wasPaying && !isPaying) analytics.record(FunnelEvent.SUBSCRIPTION_ENDED, null, label)
    }

    /** After a scan with results (ScanOrchestrator). Logs and swallows every failure: never fails a scan. */
    override fun scanFinished(tenantId: UUID) {
        try {
            syncTier(tenantId)
        } catch (e: Exception) {
            log.warn("could not update the billing tier of tenant {} after its scan", tenantId, e)
        }
    }

    /**
     * Spec §3: when the latest scan puts a paying domain in another tier, switch the subscription
     * item's price with no proration. The current period keeps its price; the next invoice uses the
     * new one. Both directions: a shrinking domain gets cheaper too. True when it switched.
     */
    fun syncTier(tenantId: UUID): Boolean {
        val tenant = tenants.find(tenantId) ?: return false
        if (!active(tenant, Instant.now())) return false
        val account = accounts.find(tenant.googleCustomerId) ?: return false
        val subscriptionId = account.stripeSubscriptionId ?: return false
        if (account.status !in EntitlementRules.PAID_STATUSES) return false
        val interval = LookupKeys.intervalOf(account.priceLookupKey) ?: return false
        val users = licensedUsers(tenantId) ?: return false
        val wanted = LookupKeys.of(Tier.forLicensedUsers(users), interval)
        if (wanted == account.priceLookupKey) return false
        val subscription = gateway.subscription(subscriptionId)
        if (subscription.priceLookupKey == wanted) return false.also { syncSubscription(subscriptionId, tenant.googleCustomerId) }
        val itemId = subscription.itemId ?: return false
        gateway.switchPrice(itemId, catalog.price(wanted).id)
        syncSubscription(subscriptionId, tenant.googleCustomerId)
        log.info("tenant {} now billed at {} from its next renewal ({} licensed users)", tenantId, wanted, users)
        return true
    }

    private fun active(tenant: Tenant, now: Instant): Boolean = props.activeFor(tenant.googleCustomerId, utcDay(now))

    private fun complimentary(tenant: Tenant): Boolean = tenant.googleCustomerId in props.compCustomerIds

    private fun utcDay(now: Instant): LocalDate = now.atZone(ZoneOffset.UTC).toLocalDate()

    private companion object {
        /** Stripe Checkout Session ids; anything else never reaches Stripe. */
        val SESSION_ID = Regex("cs_[A-Za-z0-9_]{1,200}")
    }
}
