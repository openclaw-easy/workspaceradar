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
     * Spec §4.7: the admin is leaving, so billing them further would be over-charging. A checkout tab
     * left open is expired, and every live subscription Stripe holds for the domain's customer is
     * ended, not only the stored one: a lost webhook leaves none stored, and two tabs that both paid
     * leave one unstored. Throws if Stripe can't list them; the caller logs it, and [cancelOrphans] retries.
     */
    override fun tenantDisconnected(googleCustomerId: String) {
        val ended = endBilling(googleCustomerId)
        if (ended > 0) log.info("{} subscription(s) of a disconnected domain set to end", ended)
    }

    /**
     * Google has refused the domain's grant for good (scan/WithdrawnGrantBilling): the admin removed
     * the app at Google instead of disconnecting here, so billing ends exactly as a disconnect ends it,
     * while the domain itself stays. Returns how many subscriptions it ended or set to end, and the
     * account as Stripe then left it. Throws if Stripe can't list them; the next sweep retries.
     */
    fun endForWithdrawnGrant(googleCustomerId: String): Pair<Int, BillingAccount?> {
        val ended = endBilling(googleCustomerId)
        return ended to accounts.find(googleCustomerId)
    }

    private fun endBilling(googleCustomerId: String): Int {
        if (!props.stripeConfigured) return 0
        val account = accounts.find(googleCustomerId) ?: return 0
        expireOpenCheckout(account)
        return endLiveSubscriptions(account)
    }

    /** So a checkout tab left open can't start a subscription for a domain that has gone. Never throws. */
    private fun expireOpenCheckout(account: BillingAccount) {
        try {
            gateway.openCheckoutSession(account.stripeCustomerId)?.let { gateway.expireCheckoutSession(it.id) }
        } catch (e: Exception) {
            log.warn("could not expire the open checkout of Stripe customer {}; the orphan sweep retries", account.stripeCustomerId, e)
        }
    }

    /**
     * Ends every live subscription of [account]'s Stripe customer and stores what Stripe then says.
     * Returns how many it ended or set to end now. One that refuses is logged, and the others still go.
     *
     * - Overdue or unpaid: cancelled now, even if already set to end. Set to end with its period it
     *   would stay live and Stripe could still collect the open invoice after "you won't be charged
     *   again"; cancelling stops that. Stored first, so [store] knows that period was never paid.
     * - Incomplete: left alone. Stripe lets only its metadata and default_source change, it can't
     *   charge by itself, and it expires within 23 hours.
     * - Any other: set to end with the period already paid, unless it already is.
     */
    private fun endLiveSubscriptions(account: BillingAccount): Int {
        val live = gateway.liveSubscriptions(account.stripeCustomerId)
        val ended = live.count { subscription ->
            try {
                when {
                    subscription.status == "incomplete" -> false
                    subscription.status in EntitlementRules.OVERDUE_STATUSES -> {
                        store(subscription, account.googleCustomerId)
                        gateway.cancelNow(subscription.id)
                        true
                    }
                    subscription.cancelAtPeriodEnd -> false
                    else -> {
                        gateway.cancelAtPeriodEnd(subscription.id)
                        true
                    }
                }
            } catch (e: Exception) {
                log.warn("could not end subscription {} of a disconnected domain; the orphan sweep retries", subscription.id, e)
                false
            }
        }
        // A stored one Stripe no longer lists as live has ended: refresh it, so the row can be pruned.
        account.stripeSubscriptionId
            ?.takeIf { stored -> account.status in EntitlementRules.LIVE_STATUSES && live.none { it.id == stored } }
            ?.let { syncSubscription(it, account.googleCustomerId) }
        // Oldest first, so the row ends up holding the newest.
        live.reversed().forEach { syncSubscription(it.id, account.googleCustomerId) }
        return ended
    }

    /**
     * The daily sweep of every domain that is gone (a disconnect that met a Stripe failure, or a
     * subscription the app never heard of). Returns how many subscriptions it actually set to end.
     */
    fun cancelOrphans(): Int {
        if (!props.stripeConfigured) return 0
        return accounts.ofGoneDomains().sumOf { account ->
            try {
                expireOpenCheckout(account)
                endLiveSubscriptions(account)
            } catch (e: Exception) {
                log.warn("could not end the subscriptions of Stripe customer {} of a disconnected domain; next sweep retries", account.stripeCustomerId, e)
                0
            }
        }
    }

    /**
     * Asks Stripe about every subscription stored as live whose period has already passed. Normally
     * a webhook moved it on, but Stripe stops retrying a webhook after three days, and the entitlement
     * never looks at the period end of an active subscription, so a lost `deleted` would be paid for
     * ever. Stripe unreachable changes nothing: when in doubt the domain stays paid. Returns how many
     * it refreshed; one failure doesn't stop the rest.
     */
    fun refreshStaleSubscriptions(now: Instant): Int {
        if (!props.stripeConfigured) return 0
        return accounts.liveWithPeriodBefore(now).count { account ->
            try {
                syncSubscription(account.stripeSubscriptionId!!, account.googleCustomerId) != null
            } catch (e: Exception) {
                log.warn("could not refresh subscription {}; next sweep retries", account.stripeSubscriptionId, e)
                false
            }
        }
    }

    fun pruneEvents(olderThan: Instant): Int = accounts.pruneEvents(olderThan)

    /**
     * Deletes the accounts of gone domains 30 days after their subscription ended, each only once
     * Stripe confirms its customer has no live subscription left (a lost webhook can leave a live
     * one the row doesn't show). One it still finds is set to end instead, and kept. A Stripe
     * failure keeps the row for the next sweep. Returns how many rows were deleted.
     */
    fun pruneEndedAccounts(now: Instant): Int {
        if (!props.stripeConfigured) return 0
        return accounts.endedOfGoneDomains(now.minus(BillingAccountRepository.ENDED_RETENTION)).count { account ->
            try {
                if (gateway.liveSubscriptions(account.stripeCustomerId).isEmpty()) {
                    accounts.deleteOfGoneDomain(account.googleCustomerId)
                } else {
                    endLiveSubscriptions(account)
                    false
                }
            } catch (e: Exception) {
                log.warn("could not check Stripe customer {} before deleting its ended account; next sweep retries", account.stripeCustomerId, e)
                false
            }
        }
    }

    sealed interface CheckoutOutcome {
        data class Redirect(val url: String) : CheckoutOutcome
        data object AlreadyPaid : CheckoutOutcome

        /** A live subscription exists but is not paid: 409 [BillingReasons.SUBSCRIPTION_NEEDS_ATTENTION]. */
        data object NeedsAttention : CheckoutOutcome
        data object NoScanYet : CheckoutOutcome
        data object Unavailable : CheckoutOutcome
    }

    override fun isPaid(tenant: Tenant): Boolean = isPaid(tenant, Instant.now())

    /**
     * Asked by Home on every visit until the weekly has a row, so it reads only what it needs: billing active, not
     * complimentary, and a stored subscription in [EntitlementRules.PAID_STATUSES] (which [EntitlementRules.isPaid] counts
     * as paid). A canceled one still inside its period is paid, but not a new upgrade.
     */
    override fun paidBySubscription(tenant: Tenant): Boolean {
        if (!active(tenant, Instant.now()) || complimentary(tenant)) return false
        return accounts.find(tenant.googleCustomerId)?.status in EntitlementRules.PAID_STATUSES
    }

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
        // Read even while billing is not active: switched off again after domains paid, Stripe still
        // charges them, so Settings must still show the subscription and its Manage button.
        val account = accounts.find(tenant.googleCustomerId)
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
     * second plan. Only a paid status answers [CheckoutOutcome.AlreadyPaid]. `unpaid` and `paused`
     * answer [CheckoutOutcome.NeedsAttention], and Settings offers the portal to fix the card.
     *
     * `incomplete` is what a card declined inside Checkout leaves: Stripe lets it change only its
     * metadata and default_source, so the portal can't help. The way out is the session it came from.
     * The same price goes back to that session, where the same subscription is paid. Another price
     * expires it, which is Stripe's documented way to cancel the session's subscription, and only
     * once Stripe no longer lists it is another sold. With no open session it could be a payment
     * still processing, so nothing is sold until Stripe has settled it, within 23 hours.
     */
    fun startCheckout(tenant: Tenant, interval: BillingInterval, now: Instant = Instant.now()): CheckoutOutcome {
        if (!active(tenant, now)) return CheckoutOutcome.Unavailable
        accounts.find(tenant.googleCustomerId)?.stripeSubscriptionId?.let { syncSubscription(it, tenant.googleCustomerId) }
        if (isPaid(tenant, now)) return CheckoutOutcome.AlreadyPaid
        val users = licensedUsers(tenant.id) ?: return CheckoutOutcome.NoScanYet
        val lookupKey = LookupKeys.of(Tier.forLicensedUsers(users), interval)
        // A customer may already have paid (webhooks lost, tab closed) or have a session open (double
        // click, two tabs): ask Stripe before selling again, or two live subscriptions could bill one customer.
        // Unpaid or paused is fixed in the portal, where the card can be changed; a second subscription
        // would bill the customer twice once it is.
        accounts.find(tenant.googleCustomerId)?.let { existing ->
            val live = gateway.liveSubscriptions(existing.stripeCustomerId)
            live.firstOrNull { it.status in EntitlementRules.PAID_STATUSES }?.let {
                store(it, tenant.googleCustomerId)
                return CheckoutOutcome.AlreadyPaid
            }
            live.firstOrNull { it.status != "incomplete" }?.let {
                store(it, tenant.googleCustomerId)
                return CheckoutOutcome.NeedsAttention
            }
            val incomplete = live.firstOrNull()?.also { store(it, tenant.googleCustomerId) }
            // An open session is reused only at the price wanted now: the admin may have switched to
            // yearly, or the latest scan moved the domain to another tier. Any other is expired first.
            val open = gateway.openCheckoutSession(existing.stripeCustomerId)
            if (open?.priceLookupKey == lookupKey && open.url != null) return CheckoutOutcome.Redirect(open.url)
            open?.let { gateway.expireCheckoutSession(it.id) }
            if (incomplete != null) {
                if (open == null) return CheckoutOutcome.NeedsAttention
                val after = gateway.liveSubscriptions(existing.stripeCustomerId)
                after.firstOrNull { it.status in EntitlementRules.PAID_STATUSES }?.let {
                    store(it, tenant.googleCustomerId)
                    return CheckoutOutcome.AlreadyPaid
                }
                if (after.isNotEmpty()) return CheckoutOutcome.NeedsAttention
            }
        }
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

    /**
     * The customer portal (spec §4.6), or null when Stripe isn't configured or the domain has no
     * Stripe customer. Not tied to billing being active: a subscription outlives a switch-off.
     */
    fun manageUrl(tenant: Tenant): String? {
        if (!props.stripeConfigured) return null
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
     * live one, and when the stored one ends, a paying one Stripe still holds takes its place. Records
     * `subscription_started` / `subscription_ended` on a real transition.
     */
    fun syncSubscription(subscriptionId: String, googleCustomerIdHint: String?): BillingAccount? {
        return store(gateway.subscription(subscriptionId), googleCustomerIdHint)
    }

    private fun store(fetched: StripeSubscription, googleCustomerIdHint: String?): BillingAccount? {
        // Taken after the fetch, on the same clock as createIfAbsent's stamp, so a fresh row never outranks it.
        val fetchedAt = Instant.now()
        val googleCustomerId = accounts.findByStripeCustomer(fetched.customerId)?.googleCustomerId
            ?: fetched.googleCustomerId
            ?: googleCustomerIdHint
        if (googleCustomerId == null) {
            log.warn("Stripe subscription {} belongs to no known domain; ignored", fetched.id)
            return null
        }
        val before = accounts.find(googleCustomerId)
        val sameSubscription = before?.stripeSubscriptionId == fetched.id
        // Canceled is final at Stripe, and below it may hold an earlier end than Stripe's: keep it.
        if (sameSubscription && before?.status == "canceled") return before
        // Stripe keeps a future period end on a cancelled subscription. If that period was never paid
        // (a declined first payment, an overdue renewal), there is nothing left to run on.
        val endedUnpaid = sameSubscription && fetched.status == "canceled" && before?.status in EntitlementRules.PERIOD_UNPAID_STATUSES
        val subscription = if (endedUnpaid) fetched.copy(currentPeriodEnd = fetchedAt) else fetched
        if (sameSubscription && before?.status in EntitlementRules.LIVE_STATUSES && subscription.status !in EntitlementRules.LIVE_STATUSES) {
            // Asked before anything is written: a Stripe failure here leaves the row, and the caller retries.
            val survivor = gateway.liveSubscriptions(subscription.customerId)
                .firstOrNull { it.id != subscription.id && it.status in EntitlementRules.PAID_STATUSES }
            if (survivor != null) {
                log.info("subscription {} ended; the domain keeps paying on {}", subscription.id, survivor.id)
                accounts.storeSubscription(googleCustomerId, survivor, Instant.now())
                return accounts.find(googleCustomerId)
            }
        }
        val replacesLiveOne = before?.stripeSubscriptionId != null && !sameSubscription &&
            before.status in EntitlementRules.LIVE_STATUSES
        if (replacesLiveOne && subscription.status !in EntitlementRules.LIVE_STATUSES) {
            log.info("ignored ended subscription {}: domain has a newer live one", subscription.id)
            return before
        }
        if (replacesLiveOne && before?.status in EntitlementRules.PAID_STATUSES && subscription.status !in EntitlementRules.PAID_STATUSES) {
            log.info("ignored unpaid subscription {}: domain is paying on {}", subscription.id, before?.stripeSubscriptionId)
            return before
        }
        if (replacesLiveOne && before?.status != "incomplete") {
            // Two tabs that both paid, or a lost webhook: one customer billed twice. The owner refunds one.
            log.warn(
                "Stripe customer {} has a second live subscription {} besides {}; one should be refunded",
                subscription.customerId, subscription.id, before?.stripeSubscriptionId,
            )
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
