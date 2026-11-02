package com.licencereclaim.scan

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.legal.PublicPage
import com.licencereclaim.mail.MailSendFailed
import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.OutgoingEmail
import com.licencereclaim.persistence.AbandonCandidate
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The one email before [RetentionScheduler] deletes an abandoned domain, to the admin who connected
 * it, at the address they sign in with. Recorded only once SES accepted it, so a failure is retried
 * at the next sweep; a crash in between can send it twice, which is harmless. No mail sender, or no
 * address on file: nothing is sent, and the sweep's upper limit decides ([RetentionScheduler]).
 */
@Component
class AbandonWarning(
    private val tenants: TenantRepository,
    private val credentials: CredentialRepository,
    private val agent: AgentProperties,
    private val mail: ObjectProvider<MailSender>,
) {
    private val log = LoggerFactory.getLogger(AbandonWarning::class.java)

    fun sendDue(now: Instant, seenBefore: Instant) {
        val sender = mail.ifAvailable ?: return
        tenants.dueForAbandonWarning(seenBefore).forEach { tenant ->
            val to = credentials.adminEmail(tenant.id) ?: return@forEach
            try {
                sender.send(email(to, tenant, now))
                tenants.markAbandonWarned(tenant.id, now)
                log.info("warned tenant {} before deleting it as abandoned", tenant.id)
            } catch (e: Exception) {
                // Never the exception's own text: it can name the recipient (DATA-INVENTORY gap 6).
                val reason = if (e is MailSendFailed) e.message else e.javaClass.simpleName
                log.warn("could not warn tenant {} before deleting it; retried at the next sweep: {}", tenant.id, reason)
            }
        }
    }

    private fun email(to: String, tenant: AbandonCandidate, now: Instant): OutgoingEmail {
        // Never sooner than the sweep will act: a late warning still gives the full notice.
        val deletion = maxOf(
            tenant.lastAdminSeenAt.plus(RetentionScheduler.ABANDONED_AFTER),
            now.plus(RetentionScheduler.ABANDON_NOTICE),
        )
        val domain = tenant.primaryDomain
        val base = agent.appBaseUrl.ifBlank { PublicPage.SITE }.trimEnd('/')
        val paragraphs = listOf(
            "Nobody from $domain has opened WorkspaceRadar since ${day(tenant.lastAdminSeenAt)}. " +
                "From ${day(deletion)}, the app will withdraw its access at Google and delete all of the domain's data, " +
                "as section 5 of the privacy policy says.",
            "To keep it, sign in once before then: $base",
            "To let it go, do nothing. You can also delete it now, under Settings, Disconnect this domain.",
            "You get this email because you connected $domain. This is the only reminder. " +
                "Questions: $base/support",
        )
        return OutgoingEmail(
            to = to,
            subject = "WorkspaceRadar will delete the data of $domain from ${day(deletion)}",
            text = paragraphs.joinToString("\n\n") + "\n",
            html = paragraphs.joinToString("") { "<p>${PublicPage.esc(it)}</p>" },
        )
    }

    private fun day(at: Instant) = DAY.format(at.atZone(ZoneOffset.UTC))

    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)
    }
}
