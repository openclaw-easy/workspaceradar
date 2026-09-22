package com.licencereclaim.auth

import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.springframework.stereotype.Component

/**
 * Create-or-find a tenant by Google customer id, then land the freshly granted refresh token.
 * [TenantRepository.create] itself is `on conflict ... do nothing`, and
 * [CredentialRepository.save] is itself an upsert on `tenant_id` -- so calling [provision]
 * twice for the same customer id, whether from the same admin re-consenting or a different
 * admin at the same organisation, converges on exactly one tenant row with the latest refresh
 * token, never a duplicate.
 *
 * A repeat consent can, in principle, come back with no refresh token (Google issuing one is
 * not contractually guaranteed even with `access_type=offline&prompt=consent`) -- when that
 * happens the previously stored token is left in place rather than being overwritten with
 * nothing.
 */
@Component
class TenantProvisioner(private val tenants: TenantRepository, private val credentials: CredentialRepository) {

    fun provision(token: TokenResponse): Tenant {
        val tenant = tenants.findByGoogleCustomerId(token.googleCustomerId)
            ?: tenants.create(token.googleCustomerId, token.primaryDomain)
        val refreshToken = token.refreshToken
        if (refreshToken != null) {
            credentials.save(tenant.id, token.adminEmail, refreshToken, token.grantedScopes)
        }
        return tenant
    }
}
