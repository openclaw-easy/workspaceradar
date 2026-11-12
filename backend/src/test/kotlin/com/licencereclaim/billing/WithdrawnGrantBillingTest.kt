package com.licencereclaim.billing

import com.licencereclaim.agent.RecordingMailConfig
import com.licencereclaim.agent.RecordingMailSender
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.auth.OAuthClientConfigurationException
import com.licencereclaim.google.GoogleCredentialRejectedException
import com.licencereclaim.google.RetryableGoogleException
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.scan.WithdrawnGrantBilling
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.context.annotation.Import
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * A paying admin who removes the app in the Google Admin console, instead of Settings, Disconnect,
 * must not be charged for ever (billing audit 2026-11-12, finding 1; spec §4.7's promise). Google
 * refusing the grant every day for [WithdrawnGrantBilling.GRACE] ends billing as a disconnect would,
 * keeps the domain, and tells the connecting admin once.
 */
@Import(RecordingMailConfig::class)
class WithdrawnGrantBillingTest : BillingTestBase() {

    @Autowired lateinit var withdrawn: WithdrawnGrantBilling
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var mail: RecordingMailSender

    /** Spied, never called for real: a test must not reach Google's token endpoint. */
    @SpyBean lateinit var oauth: GoogleOAuthService

    // Whole seconds: Postgres rounds a nanosecond Instant (Linux clocks) to the microsecond, so a truncated
    // comparison failed on CI only (as BillingTestBase.subscribe notes).
    private val now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)

    @BeforeEach
    fun quiet() {
        mail.reset()
        doReturn(true).whenever(oauth).revoke(any())
        // Tenants of earlier tests stay in the database: none of them may reach the real Google.
        doThrow(RetryableGoogleException("not asked in this test")).whenever(oauth).accessToken(any())
        jdbc.sql("update tenant set google_refused_since = null, grant_loss_notice_pending = false").update()
    }

    private fun payer(tag: String, status: String = "active", cancelAtPeriodEnd: Boolean = false): Pair<UUID, StripeSubscription> {
        val (tenant, _) = tenantWithScan(tag, licensedUsers = 3)
        credentials.save(tenant.id, "admin@$tag.test", "refresh-$tag", listOf("scope"))
        return tenant.id to subscribe(tenant.googleCustomerId, status = status, cancelAtPeriodEnd = cancelAtPeriodEnd)
    }

    private fun googleRefuses(tenantId: UUID) =
        doThrow(GoogleCredentialRejectedException("invalid_grant")).whenever(oauth).accessToken(tenantId)

    private fun googleAccepts(tenantId: UUID) = doReturn("access-token").whenever(oauth).accessToken(tenantId)

    private fun refusedSince(tenantId: UUID, at: Instant?) {
        jdbc.sql("update tenant set google_refused_since = ? where id = ?").params(at?.let(Timestamp::from), tenantId).update()
    }

    private fun refusedSince(tenantId: UUID): Instant? =
        jdbc.sql("select google_refused_since from tenant where id = ?").param(tenantId)
            .query { rs, _ -> rs.getTimestamp(1)?.toInstant() }.single()

    private val longEnough = now.minus(WithdrawnGrantBilling.GRACE).minus(Duration.ofHours(1))

    @Test
    fun `the first refusal only starts the clock`() {
        val (tenant, _) = payer("first")
        googleRefuses(tenant)

        withdrawn.sweep(now)

        assertThat(refusedSince(tenant)).isEqualTo(now)
        assertThat(stripe.cancelled).isEmpty()
        assertThat(mail.sent).isEmpty()
    }

    @Test
    fun `a refusal that lasts sets the plan to end with the period paid, and the admin is told once`() {
        val (tenant, sub) = payer("removed")
        googleRefuses(tenant)
        refusedSince(tenant, longEnough)

        withdrawn.sweep(now)
        withdrawn.sweep(now.plus(Duration.ofDays(1)))

        assertThat(stripe.cancelled).containsExactly(sub.id)
        assertThat(stripe.cancelledNow).isEmpty()
        val account = accounts.find("C-removed")!!
        assertThat(account.cancelAtPeriodEnd).isTrue()
        assertThat(account.status).isEqualTo("active")
        assertThat(tenants.find(tenant)).describedAs("the domain is kept: only billing ends").isNotNull()
        val email = mail.sent.single()
        assertThat(email.to).isEqualTo("admin@removed.test")
        assertThat(email.subject).contains("removed.test")
        assertThat(email.text).contains("won't be charged again").contains("https://app.test")
            .contains("set to end on ${DAY.format(sub.currentPeriodEnd!!.atZone(ZoneOffset.UTC))}")
            .contains("Settings, Manage subscription")
        assertThat(email.subject).contains(DAY.format(sub.currentPeriodEnd!!.atZone(ZoneOffset.UTC)))
    }

    @Test
    fun `an overdue plan ends now, as on disconnect, so a retry can't collect after the promise`() {
        val (tenant, sub) = payer("overdue", status = "past_due")
        googleRefuses(tenant)
        refusedSince(tenant, longEnough)

        withdrawn.sweep(now)

        assertThat(stripe.cancelledNow).containsExactly(sub.id)
        assertThat(mail.sent.single().text).contains("has ended").contains("won't be charged again")
            .contains("Upgrade").doesNotContain("Manage subscription")
    }

    @Test
    fun `a grant that works again clears the clock, and nothing ends`() {
        val (tenant, _) = payer("back")
        googleAccepts(tenant)
        refusedSince(tenant, longEnough)

        withdrawn.sweep(now)

        assertThat(refusedSince(tenant)).isNull()
        assertThat(stripe.cancelled).isEmpty()
        assertThat(mail.sent).isEmpty()
    }

    /** Only Google's own refusal of the grant counts: an outage or our OAuth client's setup says nothing about the domain. */
    @Test
    fun `Google unreachable, or our own client refused, neither ends a plan nor moves the clock`() {
        val (down, _) = payer("down")
        val (misconfigured, _) = payer("misconfigured")
        doThrow(RetryableGoogleException("Google token endpoint returned HTTP 503")).whenever(oauth).accessToken(down)
        doThrow(OAuthClientConfigurationException("invalid_client")).whenever(oauth).accessToken(misconfigured)
        refusedSince(down, longEnough)
        refusedSince(misconfigured, longEnough)

        withdrawn.sweep(now)

        assertThat(stripe.cancelled).isEmpty()
        assertThat(mail.sent).isEmpty()
        assertThat(refusedSince(down)).isEqualTo(longEnough)
        assertThat(refusedSince(misconfigured)).isEqualTo(longEnough)
    }

    @Test
    fun `a plan the customer already set to end is left alone, and nobody is emailed`() {
        val (tenant, _) = payer("leaving", cancelAtPeriodEnd = true)
        googleRefuses(tenant)
        refusedSince(tenant, longEnough)

        withdrawn.sweep(now)

        assertThat(stripe.cancelled).isEmpty()
        assertThat(mail.sent).isEmpty()
        verify(oauth, never()).accessToken(tenant)
    }

    @Test
    fun `a domain with no live subscription is never asked about`() {
        val (tenant, _) = tenantWithScan("free", licensedUsers = 3)
        credentials.save(tenant.id, "admin@free.test", "refresh-free", listOf("scope"))

        withdrawn.sweep(now)

        verify(oauth, never()).accessToken(tenant.id)
    }

    @Test
    fun `an email that fails is sent at the next sweep, and the plan is ended only once`() {
        val (tenant, sub) = payer("mailfail")
        googleRefuses(tenant)
        refusedSince(tenant, longEnough)
        mail.failures += RecordingMailSender.throttled()

        withdrawn.sweep(now)
        assertThat(mail.sent).isEmpty()
        withdrawn.sweep(now.plus(Duration.ofDays(1)))

        assertThat(stripe.cancelled).containsExactly(sub.id)
        assertThat(mail.sent).hasSize(1)
    }

    @Test
    fun `Stripe failing leaves the plan for the next sweep and tells nobody yet`() {
        val (tenant, sub) = payer("stripedown")
        googleRefuses(tenant)
        refusedSince(tenant, longEnough)
        stripe.failLiveSubscriptions = { true }

        withdrawn.sweep(now)
        assertThat(stripe.cancelled).isEmpty()
        assertThat(mail.sent).isEmpty()

        stripe.failLiveSubscriptions = { false }
        withdrawn.sweep(now.plus(Duration.ofDays(1)))
        assertThat(stripe.cancelled).containsExactly(sub.id)
        assertThat(mail.sent).hasSize(1)
    }

    @Test
    fun `refusals for less than the grace end nothing`() {
        val (tenant, _) = payer("sixdays")
        googleRefuses(tenant)
        refusedSince(tenant, now.minus(WithdrawnGrantBilling.GRACE).plus(Duration.ofMinutes(5)))

        withdrawn.sweep(now)

        assertThat(stripe.cancelled).isEmpty()
        assertThat(mail.sent).isEmpty()
    }

    @Test
    fun `a notice still due is dropped if the plan was renewed since`() {
        val (tenant, _) = payer("renewed")
        jdbc.sql("update tenant set grant_loss_notice_pending = true where id = ?").param(tenant).update()

        withdrawn.sweep(now)

        assertThat(mail.sent).isEmpty()
        assertThat(jdbc.sql("select grant_loss_notice_pending from tenant where id = ?").param(tenant).query(Boolean::class.java).single()).isFalse()
    }

    @Test
    fun `a clock left on a domain no longer checked is cleared, so a renewal starts the grace again`() {
        val (tenant, _) = payer("stale", cancelAtPeriodEnd = true)
        refusedSince(tenant, longEnough)

        withdrawn.sweep(now)

        assertThat(refusedSince(tenant)).isNull()
    }

    /** Google refusing most paying domains at once is our side's fault (the OAuth app, a key): nobody is ended. */
    @Test
    fun `if Google refuses most paying domains in one sweep, nothing ends`() {
        val tenants = listOf("all1", "all2", "all3").map { payer(it).first }
        tenants.forEach { googleRefuses(it); refusedSince(it, longEnough) }

        withdrawn.sweep(now)

        assertThat(stripe.cancelled).isEmpty()
        assertThat(mail.sent).isEmpty()
    }

    @Test
    fun `one domain failing does not stop the others`() {
        val (broken, _) = payer("broken")
        val (removed, sub) = payer("removed2")
        doThrow(IllegalStateException("database hiccup")).whenever(oauth).accessToken(broken)
        googleRefuses(removed)
        refusedSince(removed, longEnough)

        withdrawn.sweep(now)

        assertThat(stripe.cancelled).containsExactly(sub.id)
    }

    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)
    }
}
