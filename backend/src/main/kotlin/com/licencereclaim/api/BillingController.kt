package com.licencereclaim.api

import com.licencereclaim.agent.WeeklyOnUpgrade
import com.licencereclaim.api.dto.BillingDto
import com.licencereclaim.api.dto.BillingReasonDto
import com.licencereclaim.api.dto.CheckoutRequestDto
import com.licencereclaim.api.dto.RedirectDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.billing.BillingReasons
import com.licencereclaim.billing.BillingService
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** `/api/v1/billing` (spec §4.4). Tenant from the session, as everywhere in this package. */
@RestController
@RequestMapping("/api/v1/billing")
class BillingController(
    private val billing: BillingService,
    private val tenants: TenantRepository,
    private val weeklyOnUpgrade: WeeklyOnUpgrade,
) {

    @GetMapping
    fun status(http: HttpServletRequest): ResponseEntity<BillingDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        return ResponseEntity.ok(billing.status(tenant).toDto())
    }

    @PostMapping("/checkout")
    fun checkout(@RequestBody request: CheckoutRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        return when (val outcome = billing.startCheckout(tenant, request.interval)) {
            is BillingService.CheckoutOutcome.Redirect -> ResponseEntity.ok(RedirectDto(outcome.url))
            BillingService.CheckoutOutcome.AlreadyPaid -> ResponseEntity.status(409).body(BillingReasonDto(BillingReasons.ALREADY_PAID))
            BillingService.CheckoutOutcome.NeedsAttention ->
                ResponseEntity.status(409).body(BillingReasonDto(BillingReasons.SUBSCRIPTION_NEEDS_ATTENTION))
            BillingService.CheckoutOutcome.NoScanYet -> ResponseEntity.status(409).body(BillingReasonDto(BillingReasons.NO_SCAN_YET))
            BillingService.CheckoutOutcome.Unavailable -> ResponseEntity.notFound().build()
        }
    }

    @PostMapping("/manage")
    fun manage(http: HttpServletRequest): ResponseEntity<RedirectDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val url = billing.manageUrl(tenant) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(RedirectDto(url))
    }

    /** The success page's sync (spec §4.5), so the plan shows as paid before the webhook lands. */
    @PostMapping("/checkout/{sessionId}/sync")
    fun syncCheckout(@PathVariable sessionId: String, http: HttpServletRequest): ResponseEntity<BillingDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        if (!billing.syncCheckout(tenant, sessionId)) return ResponseEntity.notFound().build()
        weeklyOnUpgrade.maybeEnable(tenant, http.adminEmail())
        return ResponseEntity.ok(billing.status(tenant).toDto())
    }
}
