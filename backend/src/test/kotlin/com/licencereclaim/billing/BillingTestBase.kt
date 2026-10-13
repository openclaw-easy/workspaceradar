package com.licencereclaim.billing

import com.licencereclaim.analytics.RecordingAnalytics
import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.Tenant
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.TestPropertySource
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Stripe and GA4 replaced by in-memory fakes; `@Primary` wins over the real beans of the same type. */
@TestConfiguration
class FakeStripeConfig {
    @Bean @Primary fun fakeStripeGateway() = FakeStripeGateway()
    @Bean @Primary fun recordingAnalytics() = RecordingAnalytics()
}

/**
 * The API with billing switched on and charges already started. One Spring context shared by
 * every subclass (same properties, same imports). The real StripeSdkGateway bean is still built
 * from the dummy key, but nothing is wired to it: every StripeGateway injection gets the fake.
 */
@TestPropertySource(
    properties = [
        "billing.enabled=true",
        "billing.stripe-secret-key=sk_test_fake",
        "billing.stripe-webhook-secret=whsec_test_secret",
        "billing.charges-from=2026-01-01",
        "billing.app-base-url=https://app.test",
        "billing.comp-customer-ids=C-comp-1",
    ],
)
@Import(FakeStripeConfig::class)
abstract class BillingTestBase : ApiTestBase() {

    @Autowired protected lateinit var stripe: FakeStripeGateway
    @Autowired protected lateinit var analytics: RecordingAnalytics
    @Autowired protected lateinit var accounts: BillingAccountRepository
    @Autowired protected lateinit var billing: BillingService

    @BeforeEach
    fun resetFakes() {
        stripe.reset()
        analytics.events.clear()
    }

    /** A tenant `C-<tag>` whose latest finished scan has [licensedUsers] licensed users. */
    protected fun tenantWithScan(
        tag: String,
        licensedUsers: Int,
        status: ScanStatus = ScanStatus.COMPLETE,
        trigger: ScanTrigger = ScanTrigger.MANUAL,
        startedAt: Instant = Instant.now(),
        errorCode: String? = null,
    ): Pair<Tenant, UUID> {
        val tenant = tenants.create("C-$tag", "$tag.test")
        return tenant to seedFinishedScan(jdbc, tenant.id, licensedUsers, status, trigger, startedAt, errorCode)
    }

    /** A subscription Stripe holds for [googleCustomerId], already stored as a webhook would have. */
    protected fun subscribe(
        googleCustomerId: String,
        status: String = "active",
        lookupKey: String = "wr_small_month",
        // Whole seconds, as Stripe sends them. A nanosecond Instant (Linux clocks) is rounded by Postgres to
        // the microsecond, so a test comparing it back failed on CI about half the time (2026-10-13).
        periodEnd: Instant = Instant.now().plus(Duration.ofDays(20)).truncatedTo(ChronoUnit.SECONDS),
        cancelAtPeriodEnd: Boolean = false,
    ): StripeSubscription {
        val customerId = "cus_$googleCustomerId"
        val sub = stripe.putSubscription(customerId, googleCustomerId, status, lookupKey, periodEnd, cancelAtPeriodEnd)
        accounts.createIfAbsent(googleCustomerId, customerId, Instant.now().minusSeconds(60))
        accounts.storeSubscription(googleCustomerId, sub, Instant.now().minusSeconds(30))
        return sub
    }
}
