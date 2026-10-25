package com.licencereclaim.digest

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.MailSendFailed
import com.licencereclaim.persistence.DigestOutboxRepository
import com.licencereclaim.persistence.DigestOutboxRow
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.LocalDate

/**
 * Drains `digest_outbox` (spec §5). Delivery is at-least-once: a crash between SES accepting a
 * message and [DigestOutboxRepository.markSent] can send it twice, which is accepted.
 *
 * With `digest.enabled=false` there is no [MailSender] bean, and this does nothing at all.
 */
@Component
class DigestSender(
    private val props: DigestProperties,
    private val outbox: DigestOutboxRepository,
    private val tenants: TenantRepository,
    private val mailSender: ObjectProvider<MailSender>,
    private val calendar: BusinessCalendar,
) {
    private val log = LoggerFactory.getLogger(DigestSender::class.java)

    private val tokens by lazy { UnsubscribeTokens(props.unsubscribeKey) }

    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = SWEEP_INTERVAL_MS)
    fun sweep() {
        // Each step is guarded on its own, so a failure sending can't stop the pruning.
        runCatching { sendDue() }.onFailure { log.error("change digest send sweep failed", it) }
        runCatching { outbox.pruneOlderThan(PRUNE_AFTER) }.onFailure { log.error("change digest prune failed", it) }
    }

    /** Sends every due row; returns how many were sent. [today] is the admin's day: the email
     *  compares it with the renewal date they typed (audit 2026-10-10, finding 6). */
    fun sendDue(today: LocalDate = calendar.today()): Int {
        val sender = mailSender.ifAvailable ?: return 0
        return outbox.claimDue(BATCH, MAX_ATTEMPTS, MAX_AGE, RETRY_AFTER).count { row -> sendOne(sender, row, today) }
    }

    private fun sendOne(sender: MailSender, row: DigestOutboxRow, today: LocalDate): Boolean {
        // Consent is checked at send time, not only at queue time: switching the digest off, or
        // someone else switching it on for themselves, must stop an email already queued.
        val tenant = tenants.find(row.tenantId)
        if (tenant?.digestRecipient != row.recipient) {
            outbox.markSkipped(row.id, "RECIPIENT_CHANGED")
            return false
        }
        return try {
            val email = DigestEmail.render(
                facts = outbox.parseFacts(row),
                recipient = row.recipient,
                optedInOn = tenant.digestOptedInAt?.atZone(calendar.zone)?.toLocalDate(),
                links = links(row),
                today = today,
            )
            outbox.markSent(row.id, sender.send(email))
            true
        } catch (e: Exception) {
            // Neither the exception's message nor its stack trace is logged or stored: either can
            // carry the recipient's address (DATA-INVENTORY gap 6). MailSendFailed's message is
            // built to be safe; anything else is named by its type and where it was thrown.
            val reason = if (e is MailSendFailed) "MailSendFailed: ${e.message}" else e.javaClass.simpleName
            log.warn("change digest {} for tenant {} failed on attempt {}: {} at {}", row.id, row.tenantId, row.attempts, reason, e.stackTrace.firstOrNull())
            outbox.markFailed(row.id, reason)
            false
        }
    }

    private fun links(row: DigestOutboxRow): DigestEmail.Links {
        val base = props.appBaseUrl.trimEnd('/')
        val token = URLEncoder.encode(tokens.issue(row.tenantId, row.recipient), StandardCharsets.UTF_8)
        return DigestEmail.Links(history = "$base/?view=history", unsubscribe = "$base/digest/unsubscribe?t=$token")
    }

    companion object {
        const val SWEEP_INTERVAL_MS = 5 * 60 * 1000L
        const val BATCH = 20
        /** With [RETRY_AFTER] doubling after each failure, eight attempts span about two and a
         *  half days, so a mail outage of hours does not use up a week's digest. */
        const val MAX_ATTEMPTS = 8
        val MAX_AGE: Duration = Duration.ofDays(7)
        val RETRY_AFTER: Duration = Duration.ofMinutes(30)
        val PRUNE_AFTER: Duration = Duration.ofDays(30)
    }
}
