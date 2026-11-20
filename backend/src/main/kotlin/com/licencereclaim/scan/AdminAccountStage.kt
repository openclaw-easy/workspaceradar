package com.licencereclaim.scan

import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.HttpGoogleWorkspaceClient
import com.licencereclaim.google.RecoveryPresence
import com.licencereclaim.google.SignInMethods
import com.licencereclaim.persistence.AdminAccountFact
import com.licencereclaim.persistence.AdminAccountRepository
import com.licencereclaim.persistence.AdminAccountScanRecord
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Spec 2026-11-20 §1.1, §2.1: how the domain's admin accounts are protected. For each active admin (the Directory's flags), at
 * most [MAX_ADMINS_SIGN_IN], lowest seat id first: the second-step methods its sign-ins used in [SIGN_IN_WINDOW]. For each
 * active super admin, at most [MAX_SUPER_ADMINS_RECOVERY]: whether a recovery email and phone are set, presence only.
 *
 * Isolated in [ScanOrchestrator] like the other optional stages, after [AdminLogStage]: it never fails a scan, and writes no
 * verdict, figure or price. Nothing here is a use signal (Rule 2): a sign-in is read for the method it used, never for when.
 */
@Component
class AdminAccountStage(
    private val repo: AdminAccountRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, roster: Roster) {
        fun seat(u: GoogleUser): UUID = ReclamationCalculator.seatIdFor(tenant.id, u.id)
        val active = roster.users.filter { !it.suspended && !it.archived }.sortedBy(::seat)
        val admins = active.filter { it.isAdmin == true }
        val superAdmins = active.filter { it.isSuperAdmin == true }
        val signInAsked = admins.take(MAX_ADMINS_SIGN_IN)
        val recoveryAsked = superAdmins.take(MAX_SUPER_ADMINS_RECOVERY)

        val signIns = if (signInAsked.isEmpty()) null else client.getSignInMethods(signInAsked.map { it.primaryEmail }, clock.instant().minus(SIGN_IN_WINDOW))
        val recovery = if (recoveryAsked.isEmpty()) null else client.getRecoveryPresence(recoveryAsked.map { it.id })

        val signInIds = signInAsked.mapTo(HashSet()) { it.id }
        val recoveryIds = recoveryAsked.mapTo(HashSet()) { it.id }
        val facts = (signInAsked + recoveryAsked).distinctBy { it.id }.map { u ->
            val methods = if (u.id in signInIds) signIns?.byEmail?.get(u.primaryEmail.trim().lowercase()) ?: SignInMethods.UNREAD else null
            val presence = if (u.id in recoveryIds) recovery?.byUserId?.get(u.id) ?: RecoveryPresence.UNREAD else null
            AdminAccountFact(
                seatId = seat(u),
                signInState = methods?.state,
                signInMethods = methods?.methods?.sorted().orEmpty(),
                phoneCodeAt = methods?.phoneCodeAt,
                recoveryState = presence?.state,
                recoveryEmailSet = presence?.emailSet,
                recoveryPhoneSet = presence?.phoneSet,
            )
        }
        repo.save(
            tenant.id, job.id,
            // The first listing-wide reason (e.g. NOT_SUPPORTED), so a read that never ran says why; each fact is still UNREAD.
            AdminAccountScanRecord(true, signIns?.unavailableReason ?: recovery?.unavailableReason, admins.size - signInAsked.size, superAdmins.size - recoveryAsked.size),
            facts,
        )
    }

    /** The read could not run: every admin unknown on this scan, never "no passkey" or "no recovery". */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        repo.save(tenant.id, job.id, AdminAccountScanRecord(false, reason), emptyList())
    }

    companion object {
        const val MAX_ADMINS_SIGN_IN = 25
        const val MAX_SUPER_ADMINS_RECOVERY = 20
        val SIGN_IN_WINDOW: Duration = Duration.ofDays(30)
        const val MAX_SIGN_IN_PAGES = HttpGoogleWorkspaceClient.MAX_SIGN_IN_PAGES
    }
}
