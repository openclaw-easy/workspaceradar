package com.licencereclaim.persistence

import com.licencereclaim.auth.TokenCipher
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * Refresh tokens never leave this class in plaintext except through [refreshToken], and are
 * never logged. The encrypted bytes are what the database holds.
 */
@Repository
class CredentialRepository(private val jdbc: JdbcClient, private val cipher: TokenCipher) {
    private val log = LoggerFactory.getLogger(CredentialRepository::class.java)

    fun save(tenantId: UUID, adminEmail: String, refreshToken: String, scopes: List<String>) {
        jdbc.sql(
            """insert into oauth_credential
               (tenant_id, admin_email, refresh_token_encrypted, granted_scopes)
               values (?, ?, ?, ?)
               on conflict (tenant_id) do update set
                 admin_email = excluded.admin_email,
                 refresh_token_encrypted = excluded.refresh_token_encrypted,
                 granted_scopes = excluded.granted_scopes,
                 updated_at = now()""",
        ).params(tenantId, adminEmail, cipher.encrypt(refreshToken, tenantId), scopes.toTypedArray()).update()
    }

    /** The grant [replace] displaced: who held it, and its refresh token (to revoke at Google). */
    data class DisplacedGrant(val adminEmail: String, val refreshToken: String) {
        override fun toString(): String = "DisplacedGrant(adminEmail=$adminEmail, refreshToken=<redacted>)"
    }

    /**
     * [save], returning the grant it replaced -- read and written under a lock on the tenant row,
     * in one transaction (2026-10-10 audit). Two admins of one domain connecting at once used to
     * both read the same previous grant, both revoke it, and the first one saved was overwritten
     * without ever being revoked: an orphaned grant, still authorised at Google. Serialised here,
     * each caller displaces exactly the grant that was current when it wrote. The caller revokes
     * it AFTER this returns -- never a Google call while the lock is held.
     */
    @Transactional
    fun replace(tenantId: UUID, adminEmail: String, refreshToken: String, scopes: List<String>): DisplacedGrant? {
        jdbc.sql("select id from tenant where id = ? for update").param(tenantId).query { _, _ -> Unit }.list()
        val previousAdmin = adminEmail(tenantId)
        // A previous grant that no longer decrypts (a retired key dropped from the configuration)
        // is displaced without being revocable: the reconnect must still succeed, since it is the
        // only path that re-encrypts the row (2026-10-25 audit).
        val previousToken = previousAdmin?.let {
            try {
                refreshToken(tenantId)
            } catch (e: Exception) {
                log.warn("previous grant of tenant {} cannot be read ({}); replaced without revocation", tenantId, e.javaClass.simpleName)
                null
            }
        }
        save(tenantId, adminEmail, refreshToken, scopes)
        return if (previousAdmin != null && previousToken != null) DisplacedGrant(previousAdmin, previousToken) else null
    }

    /**
     * An incremental grant lands on the credential [adminEmail] already holds: the check and the write under the same row
     * lock as [replace], so another admin's connect cannot slip between them. Checked outside it, the old admin's grant could
     * overwrite the new admin's, with the new one never revoked and still authorised at Google; or the write scope could be
     * recorded on a credential that never got it. False, and nothing stored, when the credential is no longer theirs.
     * [refreshToken] null: a repeat consent came back without one, so the scopes are added to the stored token, which Google
     * has widened. The token it displaces is the same account's and is not revoked: Google revokes per account and client,
     * so that would kill the new one too.
     */
    @Transactional
    fun extendIfHeldBy(tenantId: UUID, adminEmail: String, refreshToken: String?, scopes: List<String>): Boolean {
        jdbc.sql("select id from tenant where id = ? for update").param(tenantId).query { _, _ -> Unit }.list()
        val current = adminEmail(tenantId) ?: return false
        if (!current.equals(adminEmail, ignoreCase = true)) return false
        if (refreshToken != null) save(tenantId, adminEmail, refreshToken, scopes) else addScopes(tenantId, scopes)
        return true
    }

    /** The scopes Google granted this tenant's credential, as stored at connect or by an incremental grant. */
    /** When the credential (its scopes or token) was last stored; null without one. */
    fun updatedAt(tenantId: UUID): java.time.Instant? =
        jdbc.sql("select updated_at from oauth_credential where tenant_id = ?").param(tenantId)
            .query { rs, _ -> rs.getTimestamp("updated_at").toInstant() }.optional().orElse(null)

    fun grantedScopes(tenantId: UUID): List<String> =
        jdbc.sql("select granted_scopes from oauth_credential where tenant_id = ?").param(tenantId)
            .query { rs, _ -> (rs.getArray("granted_scopes").array as Array<*>).map { it as String } }.optional().orElse(emptyList())

    /** An incremental grant that came back without a refresh token (a repeat consent): the scopes are still recorded. */
    fun addScopes(tenantId: UUID, scopes: Collection<String>) {
        jdbc.sql(
            """update oauth_credential set granted_scopes = (select array(select distinct unnest(granted_scopes || ?::text[]))), updated_at = now()
               where tenant_id = ?""",
        ).params(scopes.toTypedArray(), tenantId).update()
    }

    fun refreshToken(tenantId: UUID): String? =
        jdbc.sql("select refresh_token_encrypted from oauth_credential where tenant_id = ?")
            .param(tenantId)
            .query(ByteArray::class.java)
            .optional()
            .map { cipher.decrypt(it, tenantId) }
            .orElse(null)

    /**
     * True when [adminEmail] is the account whose grant some tenant's scans run on. Google
     * revokes per account and client, so revoking that account's token would cut that tenant
     * off too. Case-insensitive, as Google treats email addresses.
     */
    fun holdsGrantFor(adminEmail: String): Boolean =
        jdbc.sql("select exists (select 1 from oauth_credential where lower(admin_email) = lower(?))")
            .param(adminEmail)
            .query(Boolean::class.java)
            .single()

    /** For `GET /api/v1/session` -- the admin identity, never the token. */
    fun adminEmail(tenantId: UUID): String? =
        jdbc.sql("select admin_email from oauth_credential where tenant_id = ?")
            .param(tenantId)
            .query(String::class.java)
            .optional()
            .orElse(null)
}
