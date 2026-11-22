package com.licencereclaim.api

import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.api.dto.SessionDto
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** `GET /api/v1/session` -- the current admin, tenant and plan (spec section 10). 401 when the
 *  session carries no [com.licencereclaim.auth.OAuthController.TENANT_ATTRIBUTE] at all.
 *  `POST /api/v1/session/logout` ends the session and nothing else (audit B14). */
@RestController
@RequestMapping("/api/v1")
class SessionController(
    private val tenants: TenantRepository,
    private val credentials: CredentialRepository,
    private val agent: AgentProperties,
    private val gates: FeatureGates = FeatureGates(agent),
) {

    @GetMapping("/session")
    fun session(http: HttpServletRequest): ResponseEntity<SessionDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        tenants.markAdminSeen(tenant.id)
        val dto = SessionDto(
            tenantId = tenant.id,
            adminEmail = http.adminEmail() ?: credentials.adminEmail(tenant.id),
            primaryDomain = tenant.primaryDomain,
            currency = tenant.currency,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            agentEnabled = agent.enabled,
            suspensionsEnabled = gates.suspensions(tenant),
            securityReadsEnabled = gates.securityReads(tenant),
            driveSharingEnabled = gates.driveSharing(tenant),
            tokenLogEnabled = gates.tokenLog(tenant),
            alertCenterEnabled = gates.alertCenter(tenant).takeIf { it },
            mobileDevicesEnabled = gates.mobileDevices(tenant),
            groupsAuditEnabled = gates.groupsAudit(tenant),
            agentName = agent.agentName.takeIf { agent.enabled },
        )
        return ResponseEntity.ok(dto)
    }

    /**
     * Signs this browser out. The tenant, its grant and its scans stay: signing out used to
     * mean `DELETE /api/v1/tenant`, which deletes everything. Idempotent, so a second click or
     * an already-expired session is not an error.
     */
    @PostMapping("/session/logout")
    fun logout(request: HttpServletRequest): ResponseEntity<Void> {
        request.getSession(false)?.invalidate()
        return ResponseEntity.noContent().build()
    }
}
