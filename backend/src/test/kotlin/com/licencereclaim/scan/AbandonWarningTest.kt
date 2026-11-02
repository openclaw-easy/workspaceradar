package com.licencereclaim.scan

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.RecordingMailSender
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.whenever
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.test.web.servlet.get
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The privacy policy used to say "we cannot warn you" although the connecting admin's address is on
 * `oauth_credential`, and a paying admin who read the emails and never opened the app was deleted at
 * 12 months. One warning 30 days ahead; a paid subscription is never deleted this way (review 2026-11-02, E3).
 */
class AbandonWarningTest : AgentTestBase() {
    @Autowired lateinit var scheduler: RetentionScheduler
    @Autowired lateinit var credentials: CredentialRepository

    /** Spied, never called for real: a test must not revoke a token at the real Google. */
    @SpyBean lateinit var oauth: GoogleOAuthService

    @BeforeEach
    fun noGoogle() {
        doReturn(true).whenever(oauth).revoke(any())
    }

    private val now = Instant.now()
    private fun daysAgo(days: Long) = now.minus(Duration.ofDays(days))

    private fun connected(tag: String, seenDaysAgo: Long, warnedDaysAgo: Long? = null): UUID {
        val tenant = tenants.create("C-$tag", "$tag.test")
        credentials.save(tenant.id, "admin@$tag.test", "refresh-$tag", listOf("scope"))
        tenants.backdateAdminSeen(tenant.id, daysAgo(seenDaysAgo))
        if (warnedDaysAgo != null) warned(tenant.id, daysAgo(warnedDaysAgo))
        return tenant.id
    }

    private fun warned(tenantId: UUID, at: Instant) {
        jdbc.sql("update tenant set abandon_warned_at = ? where id = ?").params(Timestamp.from(at), tenantId).update()
    }

    private fun warnedAt(tenantId: UUID): Instant? =
        jdbc.sql("select abandon_warned_at from tenant where id = ?").param(tenantId)
            .query { rs, _ -> rs.getTimestamp(1)?.toInstant() }.single()

    private fun subscription(tag: String, status: String, periodEndsInDays: Long = 20) {
        jdbc.sql(
            """insert into billing_account (google_customer_id, stripe_customer_id, stripe_subscription_id, status,
                                            price_lookup_key, current_period_end, cancel_at_period_end, stripe_synced_at)
               values (?, ?, ?, ?, 'wr_small_month', ?, false, now())""",
        ).params("C-$tag", "cus_$tag", "sub_$tag", status, Timestamp.from(now.plus(Duration.ofDays(periodEndsInDays)))).update()
    }

    private fun exists(tenantId: UUID) = tenants.find(tenantId) != null

    @Test
    fun `one warning goes to the connecting admin 30 days ahead, and only one`() {
        val tenant = connected("warned", seenDaysAgo = 336)

        scheduler.disconnectAbandonedTenants()
        scheduler.disconnectAbandonedTenants()

        val email = mail.sent.single()
        assertThat(email.to).isEqualTo("admin@warned.test")
        assertThat(email.subject).contains("warned.test")
        val date = java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.UK)
            .format(now.plus(Duration.ofDays(30)).atZone(java.time.ZoneOffset.UTC))
        assertThat(email.text).contains("warned.test", date, "https://app.test")
        assertThat(email.html).contains("warned.test", date, "https://app.test")
        assertThat(email.subject + email.text + email.html).doesNotContain("—")
        assertThat(warnedAt(tenant)).isNotNull()
        assertThat(exists(tenant)).isTrue()
    }

    @Test
    fun `no warning before the window opens`() {
        val tenant = connected("early", seenDaysAgo = 334)

        scheduler.disconnectAbandonedTenants()

        assertThat(mail.sent).isEmpty()
        assertThat(warnedAt(tenant)).isNull()
    }

    @Test
    fun `a domain is deleted once 12 months and the 30 days since the warning have both passed`() {
        val due = connected("due", seenDaysAgo = 366, warnedDaysAgo = 31)
        val warnedLate = connected("warned-late", seenDaysAgo = 366, warnedDaysAgo = 10)
        val notYear = connected("not-a-year", seenDaysAgo = 364, warnedDaysAgo = 31)

        scheduler.disconnectAbandonedTenants()

        assertThat(exists(due)).isFalse()
        assertThat(exists(warnedLate)).isTrue()
        assertThat(exists(notYear)).isTrue()
    }

    @Test
    fun `a warning sent late still gives the full 30 days in its date`() {
        connected("late", seenDaysAgo = 360)

        scheduler.disconnectAbandonedTenants()

        val date = java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.UK)
            .format(now.plus(Duration.ofDays(30)).atZone(java.time.ZoneOffset.UTC))
        assertThat(mail.sent.single().text).contains(date)
    }

    @Test
    fun `opening the app cancels the warning, so a later idle year warns again`() {
        val tenant = connected("returned", seenDaysAgo = 340, warnedDaysAgo = 5)

        mockMvc.get("/api/v1/session") { signedIn(tenant) }.andExpect { status { isOk() } }

        assertThat(warnedAt(tenant)).isNull()
    }

    @Test
    fun `a domain with a paid subscription is neither warned nor deleted, however long nobody opens the app`() {
        val paying = connected("paying", seenDaysAgo = 800)
        subscription("paying", "active")
        val pastDue = connected("past-due", seenDaysAgo = 800)
        subscription("past-due", "past_due")
        val cancelled = connected("paid-up", seenDaysAgo = 800)
        subscription("paid-up", "canceled", periodEndsInDays = 10)

        scheduler.disconnectAbandonedTenants()

        assertThat(listOf(paying, pastDue, cancelled).map(::exists)).containsOnly(true)
        assertThat(mail.sent).isEmpty()
    }

    @Test
    fun `a subscription that has ended no longer protects the domain`() {
        val ended = connected("ended", seenDaysAgo = 800)
        subscription("ended", "canceled", periodEndsInDays = -10)

        scheduler.disconnectAbandonedTenants()

        assertThat(mail.sent.map { it.to }).containsExactly("admin@ended.test")
        assertThat(exists(ended)).isTrue()
    }

    @Test
    fun `a warning from before someone paid does not count once they stop`() {
        val tenant = connected("paid-after-warning", seenDaysAgo = 800, warnedDaysAgo = 200)
        subscription("paid-after-warning", "active")

        scheduler.disconnectAbandonedTenants()
        assertThat(warnedAt(tenant)).isNull()

        jdbc.sql("update billing_account set status = 'canceled', current_period_end = ? where google_customer_id = ?")
            .params(Timestamp.from(daysAgo(1)), "C-paid-after-warning").update()
        scheduler.disconnectAbandonedTenants()

        assertThat(exists(tenant)).isTrue()
        assertThat(mail.sent.map { it.to }).containsExactly("admin@paid-after-warning.test")
    }

    @Test
    fun `a failed send is retried at the next sweep, stops nobody else, and never logs the address`() {
        val failing = connected("a-fails", seenDaysAgo = 337)
        val fine = connected("b-fine", seenDaysAgo = 336)
        mail.failures += RecordingMailSender.throttled()
        val logger = LoggerFactory.getLogger(AbandonWarning::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)

        try {
            scheduler.disconnectAbandonedTenants()
        } finally {
            logger.detachAppender(appender)
        }

        assertThat(warnedAt(failing)).isNull()
        assertThat(warnedAt(fine)).isNotNull()
        assertThat(appender.list).isNotEmpty()
        assertThat(appender.list.map { it.formattedMessage }).noneMatch { it.contains("a-fails.test") }

        scheduler.disconnectAbandonedTenants()
        assertThat(mail.sent.map { it.to }).containsExactly("admin@b-fine.test", "admin@a-fails.test")
    }

    @Test
    fun `a warning that cannot be sent holds the deletion 30 days at most`() {
        val failing = connected("still-failing", seenDaysAgo = 394)
        val overdue = connected("overdue", seenDaysAgo = 396)
        repeat(2) { mail.failures += RecordingMailSender.throttled() }

        scheduler.disconnectAbandonedTenants()

        assertThat(exists(failing)).isTrue()
        assertThat(exists(overdue)).isFalse()
    }

    @Test
    fun `a domain with no address on file waits the same 30 days, and then goes`() {
        val waits = tenants.create("C-no-grant-a", "no-grant-a.test").id
        tenants.backdateAdminSeen(waits, daysAgo(366))
        val goes = tenants.create("C-no-grant-b", "no-grant-b.test").id
        tenants.backdateAdminSeen(goes, daysAgo(396))

        scheduler.disconnectAbandonedTenants()

        assertThat(mail.sent).isEmpty()
        assertThat(exists(waits)).isTrue()
        assertThat(exists(goes)).isFalse()
    }
}
