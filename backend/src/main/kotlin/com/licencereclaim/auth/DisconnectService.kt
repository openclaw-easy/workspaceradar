package com.licencereclaim.auth

import com.licencereclaim.billing.DisconnectBilling
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Disconnects a domain: revokes our Google grant, then deletes everything we hold about it.
 *
 * **Why this exists.** Until 2026-09-24 nothing deleted a tenant's data except raw evidence
 * after 30 days (`docs/DATA-INVENTORY.md` §3): the roster, every user's email, their activity
 * record and the encrypted refresh token were kept indefinitely, with no way for the customer
 * to ask for them to go. A privacy policy cannot promise erasure that no code performs.
 *
 * **Order matters: revoke, then delete.** Revoking needs the refresh token, and deleting
 * destroys it -- so the other order would make revocation impossible and leave the app still
 * authorised in the customer's Admin console while we claimed to have disconnected.
 *
 * **A failed revoke does not stop the delete.** The customer asked for their data to be gone;
 * a Google outage is not a reason to keep it. The result says whether Google confirmed, so the
 * UI can tell the admin to remove the app from their Admin console themselves if it did not.
 *
 * **A paid plan ends with the period paid.** After the deletion, never before it, a live
 * subscription is set to end ([DisconnectBilling]); a Stripe failure is logged and retried by
 * `RetentionScheduler.cancelOrphanedSubscriptions`, never a reason to keep the data.
 *
 * **Rule 8 is untouched.** This deletes *our copy* of the customer's data. It makes no call to
 * Directory, Licensing or Reports and cannot change a user or a licence in their Workspace.
 */
@Service
class DisconnectService(
    private val oauth: GoogleOAuthService,
    private val tenants: TenantRepository,
    private val billing: DisconnectBilling = DisconnectBilling.NONE,
) {
    private val log = LoggerFactory.getLogger(DisconnectService::class.java)

    data class Result(val revokedAtGoogle: Boolean, val dataDeleted: Boolean)

    fun disconnect(tenantId: UUID): Result {
        val googleCustomerId = tenants.find(tenantId)?.googleCustomerId
        val revoked = oauth.revoke(tenantId)
        val deleted = tenants.delete(tenantId)
        log.info("disconnected tenant {}: revokedAtGoogle={} dataDeleted={}", tenantId, revoked, deleted)
        if (googleCustomerId != null) {
            try {
                billing.tenantDisconnected(googleCustomerId)
            } catch (e: Exception) {
                log.warn("could not end the subscription of disconnected tenant {}; the orphan sweep retries", tenantId, e)
            }
        }
        return Result(revokedAtGoogle = revoked, dataDeleted = deleted)
    }
}
