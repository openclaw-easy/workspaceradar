package com.licencereclaim.auth

import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Create-or-find a tenant by Google customer id, then land the freshly granted refresh token.
 * [TenantRepository.create] itself is `on conflict ... do nothing`, and
 * [CredentialRepository.save] is itself an upsert on `tenant_id` -- so calling [provision]
 * twice for the same customer id, whether from the same admin re-consenting or a different
 * admin at the same organisation, converges on exactly one tenant row with the latest refresh
 * token, never a duplicate.
 *
 * **A replaced grant is revoked.** When a *different* admin connects the same customer, their
 * token replaces the previous admin's, which we then no longer hold. Left alone, that grant
 * would stay authorised at Google with nothing here able to revoke it -- and disconnect would
 * report `revokedAtGoogle` while having revoked only the newest one. It is revoked first, best
 * effort. The *same* admin re-consenting is not revoked: Google revokes per account and client,
 * so that would kill the new token too.
 *
 * **Change emails follow the connecting admin** (pre-launch audit 2026-10-02). When an admin
 * other than the stored `digest_recipient` connects, the digest is switched off rather than
 * left going to someone whose grant was just replaced -- who may have left the organisation.
 * The new admin switches it back on for themselves in Settings.
 *
 * A repeat consent can, in principle, come back with no refresh token (Google issuing one is
 * not contractually guaranteed even with `access_type=offline&prompt=consent`) -- when that
 * happens the previously stored token is left in place rather than being overwritten with
 * nothing.
 */
@Component
class TenantProvisioner(
    private val tenants: TenantRepository,
    private val credentials: CredentialRepository,
    private val oauth: GoogleOAuthService,
) {
    private val log = LoggerFactory.getLogger(TenantProvisioner::class.java)

    fun provision(token: TokenResponse): Tenant {
        val tenant = tenants.findByGoogleCustomerId(token.googleCustomerId)
            ?: tenants.create(token.googleCustomerId, token.primaryDomain)
        val refreshToken = token.refreshToken
        if (refreshToken != null) {
            val previousAdmin = credentials.adminEmail(tenant.id)
            if (previousAdmin != null && !previousAdmin.equals(token.adminEmail, ignoreCase = true)) {
                val previousToken = credentials.refreshToken(tenant.id)
                val revoked = previousToken != null && oauth.revokeToken(previousToken)
                log.info("tenant {}: grant replaced by another admin; previous grant revokedAtGoogle={}", tenant.id, revoked)
            }
            credentials.save(tenant.id, token.adminEmail, refreshToken, token.grantedScopes)
        }
        val recipient = tenant.digestRecipient
        if (recipient != null && !recipient.equals(token.adminEmail, ignoreCase = true)) {
            // Conditional on the recipient read above, so a concurrent opt-in is never undone.
            tenants.clearDigestIfRecipient(tenant.id, recipient)
            log.info("tenant {}: change emails switched off; another admin connected", tenant.id)
            return tenant.copy(digestRecipient = null, digestOptedInAt = null)
        }
        return tenant
    }
}
