package com.licencereclaim.api

import com.licencereclaim.auth.DisconnectService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.RestController

/** Response body for `DELETE /api/v1/tenant`. */
data class DisconnectResultDto(
    /** False when Google did not confirm the revocation. The UI must then tell the admin to
     *  remove the app in their Admin console themselves -- see [DisconnectService]. */
    val revokedAtGoogle: Boolean,
    val dataDeleted: Boolean,
)

/**
 * `DELETE /api/v1/tenant` -- disconnect this domain and delete everything held about it.
 *
 * The only destructive endpoint in the application, and it destroys *our* data, never the
 * customer's Workspace (Rule 8 is about licences; see [DisconnectService]). Kept in its own
 * controller so it is not buried among the settings writes, and so a reader looking for "what
 * can delete data here" finds exactly one place.
 *
 * The session is invalidated afterwards: a session pointing at a tenant that no longer exists
 * would otherwise keep answering as that tenant until it expired. Protected against cross-site
 * requests the same way the settings writes are -- the session cookie is `SameSite=Lax`, so
 * no other site can make a browser send it on a DELETE.
 */
@RestController
class DisconnectController(private val disconnect: DisconnectService) {

    @DeleteMapping("/api/v1/tenant")
    fun disconnect(http: HttpServletRequest): ResponseEntity<DisconnectResultDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val result = disconnect.disconnect(tenantId)
        http.getSession(false)?.invalidate()
        return ResponseEntity.ok(DisconnectResultDto(result.revokedAtGoogle, result.dataDeleted))
    }
}
