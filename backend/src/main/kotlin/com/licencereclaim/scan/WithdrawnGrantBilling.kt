package com.licencereclaim.scan

import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.billing.BillingAccount
import com.licencereclaim.billing.BillingAccountRepository
import com.licencereclaim.billing.BillingProperties
import com.licencereclaim.billing.BillingService
import com.licencereclaim.billing.EntitlementRules
import com.licencereclaim.google.GoogleCredentialRejectedException
import com.licencereclaim.legal.PublicPage
import com.licencereclaim.mail.MailSendFailed
import com.licencereclaim.mail.MailSender
import com.licencereclaim.mail.OutgoingEmail
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.GrantCheckCandidate
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Billing audit 2026-11-12, finding 1. A paying admin who removes the app in the Google Admin
 * console, instead of using Settings, Disconnect, used to be charged for ever: nothing here noticed, and
 * a paying domain is never disconnected as abandoned. Spec §4.7 promises nobody is billed for a domain
 * they left.
 *
 * Once a day, for every domain billing would still charge, Google is asked for a fresh access token.
 * Only Google's own refusal of the grant (`invalid_grant`, [GoogleCredentialRejectedException]) counts:
 * Google unreachable, or our own OAuth client refused, says nothing about the domain and changes nothing.
 * Google accepting the grant clears the clock. A refusal at every check over [GRACE], and again on the
 * day, ends billing exactly as a disconnect does (BillingService.endForWithdrawnGrant): set to end with
 * the period already paid, an overdue one cancelled now. The domain and its data stay; reconnecting and
 * renewing under Settings, Manage subscription undoes it. The connecting admin is told once; a send that fails is
 * retried at the next sweep. A Stripe failure ends nothing and tells nobody, and the next sweep retries.
 */
@Component
class WithdrawnGrantBilling(
    private val tenants: TenantRepository,
    private val credentials: CredentialRepository,
    private val oauth: GoogleOAuthService,
    private val billing: BillingService,
    private val accounts: BillingAccountRepository,
    private val props: BillingProperties,
    private val mail: ObjectProvider<MailSender>,
) {
    private val log = LoggerFactory.getLogger(WithdrawnGrantBilling::class.java)

    @Scheduled(fixedDelay = RetentionScheduler.SWEEP_INTERVAL_MS, initialDelay = RetentionScheduler.FIRST_SWEEP_AFTER_MS)
    fun sweep() = sweep(Instant.now())

    private enum class Grant { ACCEPTED, REFUSED, UNKNOWN }

    /**
     * Every candidate is asked first, then billing ends only where the refusal has lasted [GRACE]. If
     * Google refuses most of them at once ([widespread]), the cause is on our side (the OAuth app, its
     * consent screen, a key), not in every customer's Admin console: nothing ends, the clocks keep
     * running, and it is logged at error. One domain failing never stops the sweep for the rest.
     */
    fun sweep(now: Instant) {
        if (!props.stripeConfigured) return
        val candidates = tenants.payingGrantCheckCandidates()
        tenants.clearStaleGoogleRefusals(candidates.map { it.id }.toSet())
        val answers = candidates.associateWith { candidate ->
            try {
                ask(candidate, now)
            } catch (e: Exception) {
                log.warn("could not check the Google grant of paying tenant {}; next sweep retries: {}", candidate.id, e.javaClass.simpleName)
                Grant.UNKNOWN
            }
        }
        val refused = answers.filterValues { it == Grant.REFUSED }.keys
        val known = answers.values.count { it != Grant.UNKNOWN }
        if (widespread(refused.size, known)) {
            log.error("Google refused {} of {} paying domains' grants in one sweep: likely our OAuth app, not the customers; no billing ended", refused.size, known)
        } else {
            refused.filter { !(it.refusedSince ?: now).isAfter(now.minus(GRACE)) }.forEach { end(it) }
        }
        sendPendingNotices()
    }

    /**
     * Google's answer for one domain today, recorded on the tenant. Only `invalid_grant`, or no stored
     * token at all (which only a deleted tenant has), counts as a refusal: an outage or our own OAuth
     * client's setup says nothing about the domain.
     */
    private fun ask(candidate: GrantCheckCandidate, now: Instant): Grant {
        val grant = try {
            oauth.accessToken(candidate.id)
            Grant.ACCEPTED
        } catch (e: GoogleCredentialRejectedException) {
            Grant.REFUSED
        } catch (e: Exception) {
            log.info("Google grant of paying tenant {} not checked today: {}", candidate.id, e.javaClass.simpleName)
            Grant.UNKNOWN
        }
        when (grant) {
            Grant.ACCEPTED -> if (candidate.refusedSince != null) {
                tenants.clearGoogleRefused(candidate.id)
                log.info("Google accepts the grant of paying tenant {} again", candidate.id)
            }
            Grant.REFUSED -> {
                tenants.markGoogleRefused(candidate.id, now)
                if (candidate.refusedSince == null) {
                    log.warn("Google refuses the grant of paying tenant {}; billing ends if it still does after {}", candidate.id, GRACE)
                }
            }
            Grant.UNKNOWN -> Unit
        }
        return grant
    }

    /**
     * The notice is flagged due first: if Stripe ends the plan and then fails to answer, the next sweep
     * finds it already set to end and ends nothing more, and the admin must still be told.
     * [sendPendingNotices] drops it if the plan turns out to be still charging.
     */
    private fun end(candidate: GrantCheckCandidate) {
        try {
            tenants.setGrantLossNoticePending(candidate.id, true)
            val (ended, _) = billing.endForWithdrawnGrant(candidate.googleCustomerId)
            log.warn("Google has refused the grant of paying tenant {} since {}: {} subscription(s) ended or set to end", candidate.id, candidate.refusedSince, ended)
        } catch (e: Exception) {
            log.warn("could not end the billing of tenant {} whose grant Google refuses; next sweep retries: {}", candidate.id, e.javaClass.simpleName)
        }
    }

    private fun sendPendingNotices() {
        val sender = mail.ifAvailable ?: return
        tenants.grantLossNoticesPending().forEach { tenant ->
            try {
                val account = accounts.find(tenant.googleCustomerId)
                val to = credentials.adminEmail(tenant.id)
                when {
                    // Renewed since (the admin came back), or nobody to write to: nothing true is left to say.
                    to == null || (account != null && stillCharging(account)) -> tenants.setGrantLossNoticePending(tenant.id, false)
                    // Overdue and only set to end: Stripe could still collect, so not yet; the next sweep cancels it now.
                    account != null && account.status in EntitlementRules.OVERDUE_STATUSES -> Unit
                    else -> {
                        sender.send(email(to, tenant, account))
                        tenants.setGrantLossNoticePending(tenant.id, false)
                        log.info("told tenant {} that billing ended because Google refuses its grant", tenant.id)
                    }
                }
            } catch (e: Exception) {
                // Never the exception's own text: it can name the recipient (DATA-INVENTORY gap 6).
                val reason = if (e is MailSendFailed) e.message else e.javaClass.simpleName
                log.warn("could not tell tenant {} that its billing ended; retried at the next sweep: {}", tenant.id, reason)
            }
        }
    }

    private fun stillCharging(account: BillingAccount) =
        account.status in EntitlementRules.LIVE_STATUSES && !account.cancelAtPeriodEnd

    private fun email(to: String, tenant: GrantCheckCandidate, account: BillingAccount?): OutgoingEmail {
        val domain = tenant.primaryDomain
        val base = props.appBaseUrl.ifBlank { PublicPage.SITE }.trimEnd('/')
        val endsOn = account?.takeIf { it.status in EntitlementRules.LIVE_STATUSES && it.cancelAtPeriodEnd }?.currentPeriodEnd
        val since = tenant.refusedSince?.let { "Since ${day(it)}, Google has refused" } ?: "Google refuses"
        val paragraphs = listOf(
            "$since WorkspaceRadar's access to $domain, for example because the app was removed in the Google Admin console. " +
                "Without that access, the app can't scan the domain or act on it.",
            if (endsOn != null) {
                "So the paid plan is set to end on ${day(endsOn)}, with the period already paid for. You won't be charged again."
            } else {
                "So the paid plan has ended. You won't be charged again."
            },
            if (endsOn != null) {
                "If this was a mistake, sign in and connect $domain again: $base. The plan can then be renewed under Settings, Manage subscription."
            } else {
                "If this was a mistake, sign in and connect $domain again: $base. A new plan can then be started with Upgrade, under Settings."
            },
            "You get this email because you connected $domain. Questions: $base/support",
        )
        val subject = if (endsOn != null) "Your WorkspaceRadar plan for $domain ends on ${day(endsOn)}"
        else "Your WorkspaceRadar plan for $domain has ended"
        return OutgoingEmail(
            to = to,
            subject = subject,
            text = paragraphs.joinToString("\n\n") + "\n",
            html = paragraphs.joinToString("") { "<p>${PublicPage.esc(it)}</p>" },
        )
    }

    private fun day(at: Instant) = DAY.format(at.atZone(ZoneOffset.UTC))

    companion object {
        /** How long Google must have refused the grant, at every check, before billing ends. */
        val GRACE: Duration = Duration.ofDays(7)

        /** Most of the domains Google answered for, and at least three: see [sweep]. */
        internal fun widespread(refused: Int, answered: Int) = refused >= 3 && refused * 2 > answered

        private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)
    }
}
