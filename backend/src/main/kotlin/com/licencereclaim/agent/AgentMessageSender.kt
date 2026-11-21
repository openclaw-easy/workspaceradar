package com.licencereclaim.agent

import com.licencereclaim.insight.TextChecks
import com.licencereclaim.mail.MailSendFailed
import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.OutgoingEmail
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.QueuedMessage
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * Drains `agent_message` (spec §2.4, §3.3). Delivery is at-least-once: a crash between SES
 * accepting a message and [AgentMessageRepository.markSent] can send it twice, which is accepted.
 *
 * Consent is checked again at send time, not only when queued: a routine switched off, or now
 * addressed to someone else, stops a message already waiting. The sample needs no routine, and is
 * stopped by one: whoever switched a routine on or off meanwhile has stated what they want.
 *
 * A renewal countdown still waiting once its renewal date has passed in the tenant's zone is dropped: a retry can run for days,
 * and a reminder to act before a day gone by is worse than none.
 *
 * What was frozen when queued is judged again too: a message that names seats loses the names when
 * the admin has since switched them off, and a subject that is blank or broken across lines (model
 * words queued before the validator refused them) is never sent. Either way the message is rendered
 * again from its frozen facts by the template, which needs no model, and the row keeps what was sent.
 */
@Component
class AgentMessageSender(
    private val props: AgentProperties,
    private val messages: AgentMessageRepository,
    private val routines: AgentRoutineRepository,
    private val composer: BriefingComposer,
    private val tenants: TenantRepository,
    private val mailSender: ObjectProvider<MailSender>,
    private val clock: Clock = Clock.systemUTC(),
    /** Admin-log poll spec (2026-11-21) §4.3: an alert queued while the flag was on is not sent once it is off (ruling 876). */
    private val adminLogPoll: com.licencereclaim.adminlog.AdminLogPollProperties = com.licencereclaim.adminlog.AdminLogPollProperties(),
) {
    private val log = LoggerFactory.getLogger(AgentMessageSender::class.java)

    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = SWEEP_INTERVAL_MS)
    fun sweep() {
        runCatching { sendDue() }
            .onFailure { log.error("agent send sweep failed: {} at {}", it.javaClass.simpleName, it.stackTrace.firstOrNull()) }
    }

    /** Sends every due message; returns how many were sent. */
    fun sendDue(): Int {
        if (!props.enabled) return 0
        val sender = mailSender.ifAvailable ?: return 0
        return messages.claimDue(BATCH, MAX_ATTEMPTS, MAX_AGE, RETRY_AFTER).count { sendOne(sender, it) }
    }

    private fun sendOne(sender: MailSender, row: QueuedMessage): Boolean = try {
        if (if (row.sample) routines.list(row.tenantId).isNotEmpty() else !stillWanted(row)) {
            messages.markSkipped(row.id, "RECIPIENT_CHANGED")
            false
        } else if (renewalPassed(row)) {
            messages.markSkipped(row.id, RENEWAL_DATE_PASSED)
            false
        } else if (row.routineKind == RoutineKind.ADMIN_ALERT && alertDropped(row) != null) {
            messages.markSkipped(row.id, alertDropped(row)!!)
            false
        } else {
            val body = if (mustRenderAgain(row)) composer.renderAgain(row).also { messages.replaceBody(row.id, it.subject, it.text, it.html) } else null
            val email = OutgoingEmail(
                to = row.recipient,
                subject = body?.subject ?: row.subject,
                text = body?.text ?: row.renderedText,
                html = body?.html ?: row.renderedHtml,
                headers = mapOf(
                    "List-Unsubscribe" to "<${composer.unsubscribeUrl(row.tenantId, row.recipient)}>",
                    "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
                ),
                from = from(),
            )
            messages.markSent(row.id, sender.send(email))
            true
        }
    } catch (e: Exception) {
        // Neither the exception's message nor its stack trace is logged or stored: either can carry
        // the recipient's address (DATA-INVENTORY gap 6). MailSendFailed's message is built to be
        // safe; anything else is named by its type and where it was thrown.
        val reason = if (e is MailSendFailed) "MailSendFailed: ${e.message}" else e.javaClass.simpleName
        log.warn("agent message {} for tenant {} failed on attempt {}: {} at {}", row.id, row.tenantId, row.attempts, reason, e.stackTrace.firstOrNull())
        messages.markFailed(row.id, reason)
        false
    }

    /** Ruling 876: why a same-day alert is not sent, or null to send it. */
    private fun alertDropped(row: QueuedMessage): String? = when {
        !adminLogPoll.enabled -> ADMIN_ALERTS_OFF
        row.createdAt.isBefore(clock.instant().minus(ALERT_MAX_AGE)) -> ALERT_TOO_OLD
        else -> null
    }

    private fun mustRenderAgain(row: QueuedMessage): Boolean {
        // Ruling 876: an alert's facts are not a briefing's, and its body names nobody: it stands as queued.
        if (row.routineKind == RoutineKind.ADMIN_ALERT) return false
        if (row.periodKey == row.scanJobId?.let(BriefingComposer::pausedPeriod)) return false // fixed text, built from the domain alone
        val namesSwitchedOff = row.namesSeats && tenants.find(row.tenantId)?.namesInEmail != true
        return namesSwitchedOff || row.subject.isBlank() || TextChecks.hasLineBreak(row.subject)
    }

    private fun renewalPassed(row: QueuedMessage): Boolean {
        if (row.routineKind != RoutineKind.RENEWAL_COUNTDOWN) return false
        val renewal = RoutineClock.renewalDateOf(row.periodKey) ?: return false
        val zone = tenants.find(row.tenantId)?.timeZone ?: return false
        return renewal.isBefore(clock.instant().atZone(zone).toLocalDate())
    }

    private fun stillWanted(row: QueuedMessage): Boolean {
        val routine = routines.find(row.tenantId, row.routineKind) ?: return false
        return routine.enabled && routine.recipient.trim().equals(row.recipient, ignoreCase = true)
    }

    /** `Name <address>` when the persona's name needs no quoting, else the bare address. */
    private fun from(): String =
        if (PLAIN_NAME.matches(props.agentName)) "${props.agentName} <${props.from}>" else props.from

    companion object {
        const val SWEEP_INTERVAL_MS = 5 * 60 * 1000L
        const val RENEWAL_DATE_PASSED = "RENEWAL_DATE_PASSED"
        const val ADMIN_ALERTS_OFF = "ADMIN_ALERTS_OFF"
        const val ALERT_TOO_OLD = "ALERT_TOO_OLD"
        /** A same-day alert that has not gone after this long is dropped: days late, it is worse than none. */
        val ALERT_MAX_AGE: Duration = Duration.ofHours(24)
        const val BATCH = 20
        /** With [RETRY_AFTER] doubling after each failure, eight attempts span about two and a half days. */
        const val MAX_ATTEMPTS = 8
        val MAX_AGE: Duration = Duration.ofDays(7)
        val RETRY_AFTER: Duration = Duration.ofMinutes(30)
        private val PLAIN_NAME = Regex("[A-Za-z0-9][A-Za-z0-9 ]{0,62}")
    }
}
