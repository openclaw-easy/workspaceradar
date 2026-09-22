package com.licencereclaim.api

import com.licencereclaim.api.dto.SessionDto
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpSession
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** `GET /api/v1/session` -- the current admin, tenant and plan (spec section 10). 401 when the
 *  session carries no [com.licencereclaim.auth.OAuthController.TENANT_ATTRIBUTE] at all. */
@RestController
@RequestMapping("/api/v1")
class SessionController(private val tenants: TenantRepository, private val credentials: CredentialRepository) {

    @GetMapping("/session")
    fun session(session: HttpSession): ResponseEntity<SessionDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val dto = SessionDto(
            tenantId = tenant.id,
            adminEmail = credentials.adminEmail(tenant.id),
            primaryDomain = tenant.primaryDomain,
            currency = tenant.currency,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
        )
        return ResponseEntity.ok(dto)
    }
}
