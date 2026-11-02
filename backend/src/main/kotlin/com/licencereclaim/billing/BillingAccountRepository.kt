package com.licencereclaim.billing

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant

/** `billing_account` and `stripe_event` (V21). See the migration for why neither hangs off `tenant`. */
@Repository
class BillingAccountRepository(private val jdbc: JdbcClient) {

    fun find(googleCustomerId: String): BillingAccount? =
        jdbc.sql("$SELECT where google_customer_id = ?").param(googleCustomerId)
            .query(::map).optional().orElse(null)

    fun findByStripeCustomer(stripeCustomerId: String): BillingAccount? =
        jdbc.sql("$SELECT where stripe_customer_id = ?").param(stripeCustomerId)
            .query(::map).optional().orElse(null)

    /** The Stripe customer made for a domain's first checkout. An existing row is kept as it is. */
    fun createIfAbsent(googleCustomerId: String, stripeCustomerId: String, now: Instant): BillingAccount {
        jdbc.sql(
            """insert into billing_account (google_customer_id, stripe_customer_id, stripe_synced_at)
               values (?, ?, ?) on conflict (google_customer_id) do nothing""",
        ).params(googleCustomerId, stripeCustomerId, Timestamp.from(now)).update()
        return find(googleCustomerId)!!
    }

    /**
     * Stores [subscription] as fetched from Stripe at [fetchedAt]. A fetch older than the stored one
     * changes nothing and returns false: two webhooks handled at once can finish in either order,
     * and the later fetch is the truer one (spec §4.5, "the fetched object is current by definition").
     *
     * A new subscription or a new period end starts a period at the price Stripe now holds; any other
     * store keeps the price the period began with, so a switch for the next renewal doesn't read as
     * this period's price.
     */
    fun storeSubscription(googleCustomerId: String, subscription: StripeSubscription, fetchedAt: Instant): Boolean =
        jdbc.sql(
            """insert into billing_account as b
                 (google_customer_id, stripe_customer_id, stripe_subscription_id, status, price_lookup_key,
                  current_period_end, cancel_at_period_end, stripe_synced_at, period_price_lookup_key)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?)
               on conflict (google_customer_id) do update set
                 stripe_customer_id = excluded.stripe_customer_id,
                 stripe_subscription_id = excluded.stripe_subscription_id,
                 status = excluded.status,
                 price_lookup_key = excluded.price_lookup_key,
                 current_period_end = excluded.current_period_end,
                 cancel_at_period_end = excluded.cancel_at_period_end,
                 stripe_synced_at = excluded.stripe_synced_at,
                 period_price_lookup_key = case
                   when b.stripe_subscription_id is distinct from excluded.stripe_subscription_id
                     or b.current_period_end is distinct from excluded.current_period_end
                   then excluded.price_lookup_key
                   else coalesce(b.period_price_lookup_key, b.price_lookup_key, excluded.price_lookup_key)
                 end
               where b.stripe_synced_at <= excluded.stripe_synced_at""",
        ).params(
            googleCustomerId, subscription.customerId, subscription.id, subscription.status,
            subscription.priceLookupKey, subscription.currentPeriodEnd?.let(Timestamp::from),
            subscription.cancelAtPeriodEnd, Timestamp.from(fetchedAt), subscription.priceLookupKey,
        ).update() > 0

    /** Records a webhook's event id; false when it was already recorded (a redelivery). */
    fun recordEvent(eventId: String, type: String, receivedAt: Instant): Boolean =
        jdbc.sql("insert into stripe_event (id, type, received_at) values (?, ?, ?) on conflict (id) do nothing")
            .params(eventId, type, Timestamp.from(receivedAt)).update() > 0

    fun pruneEvents(olderThan: Instant): Int =
        jdbc.sql("delete from stripe_event where received_at < ?").param(Timestamp.from(olderThan)).update()

    /**
     * Every account whose Google customer has no tenant row, whatever its stored status (spec §4.7).
     * The stored subscription id may be missing or stale (a lost webhook, two tabs that both paid),
     * so the sweep asks Stripe about the customer rather than trusting this row.
     */
    fun ofGoneDomains(): List<BillingAccount> =
        jdbc.sql(
            """$SELECT where not exists (select 1 from tenant t where t.google_customer_id = billing_account.google_customer_id)
               order by google_customer_id""",
        ).query(::map).list()

    /**
     * Accounts of domains no longer connected whose stored subscription ended before [cutoff] (owner
     * decision 2026-10-10). Candidates only: BillingService deletes one after Stripe confirms its
     * customer has no live subscription left.
     */
    fun endedOfGoneDomains(cutoff: Instant): List<BillingAccount> =
        jdbc.sql(
            """$SELECT where (status is null or status not in (${EntitlementRules.LIVE_STATUSES.joinToString { "'$it'" }}))
                 and coalesce(current_period_end, stripe_synced_at) < ?
                 and not exists (select 1 from tenant t where t.google_customer_id = billing_account.google_customer_id)
               order by google_customer_id""",
        ).param(Timestamp.from(cutoff)).query(::map).list()

    /** Accounts stored as holding a live subscription whose period ended before [cutoff]: a webhook may be lost. */
    fun liveWithPeriodBefore(cutoff: Instant): List<BillingAccount> =
        jdbc.sql(
            """$SELECT where stripe_subscription_id is not null
                 and status in (${EntitlementRules.LIVE_STATUSES.joinToString { "'$it'" }})
                 and current_period_end < ?
               order by google_customer_id""",
        ).param(Timestamp.from(cutoff)).query(::map).list()

    /** Deletes the account, unless its domain has reconnected meanwhile. True when it was deleted. */
    fun deleteOfGoneDomain(googleCustomerId: String): Boolean =
        jdbc.sql(
            """delete from billing_account b where b.google_customer_id = ?
                 and not exists (select 1 from tenant t where t.google_customer_id = b.google_customer_id)""",
        ).param(googleCustomerId).update() > 0

    private fun map(rs: ResultSet, @Suppress("UNUSED_PARAMETER") rowNum: Int) = BillingAccount(
        googleCustomerId = rs.getString("google_customer_id"),
        stripeCustomerId = rs.getString("stripe_customer_id"),
        stripeSubscriptionId = rs.getString("stripe_subscription_id"),
        status = rs.getString("status"),
        priceLookupKey = rs.getString("price_lookup_key"),
        currentPeriodEnd = rs.getTimestamp("current_period_end")?.toInstant(),
        cancelAtPeriodEnd = rs.getBoolean("cancel_at_period_end"),
        stripeSyncedAt = rs.getTimestamp("stripe_synced_at").toInstant(),
        periodPriceLookupKey = rs.getString("period_price_lookup_key"),
    )

    companion object {
        private const val SELECT = """select google_customer_id, stripe_customer_id, stripe_subscription_id, status,
                                     price_lookup_key, current_period_end, cancel_at_period_end, stripe_synced_at,
                                     period_price_lookup_key
                              from billing_account"""

        /** How long an ended, disconnected account is kept after its last paid day (Task 9). */
        val ENDED_RETENTION: Duration = Duration.ofDays(30)
    }
}
