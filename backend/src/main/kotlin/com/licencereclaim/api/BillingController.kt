package com.licencereclaim.api

import com.licencereclaim.api.dto.BillingDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.billing.BillingService
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** `/api/v1/billing` (spec §4.4). Tenant from the session, as everywhere in this package. */
@RestController
@RequestMapping("/api/v1/billing")
class BillingController(private val billing: BillingService, private val tenants: TenantRepository) {

    @GetMapping
    fun status(http: HttpServletRequest): ResponseEntity<BillingDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        return ResponseEntity.ok(billing.status(tenant).toDto())
    }
}
