package com.licencereclaim.persistence

import com.licencereclaim.auth.TokenCipher
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

/**
 * Refresh tokens never leave this class in plaintext except through [refreshToken], and are
 * never logged. The encrypted bytes are what the database holds.
 */
@Repository
class CredentialRepository(private val jdbc: JdbcClient, private val cipher: TokenCipher) {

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

    fun refreshToken(tenantId: UUID): String? =
        jdbc.sql("select refresh_token_encrypted from oauth_credential where tenant_id = ?")
            .param(tenantId)
            .query(ByteArray::class.java)
            .optional()
            .map { cipher.decrypt(it, tenantId) }
            .orElse(null)

    /** For `GET /api/v1/session` -- the admin identity, never the token. */
    fun adminEmail(tenantId: UUID): String? =
        jdbc.sql("select admin_email from oauth_credential where tenant_id = ?")
            .param(tenantId)
            .query(String::class.java)
            .optional()
            .orElse(null)
}
