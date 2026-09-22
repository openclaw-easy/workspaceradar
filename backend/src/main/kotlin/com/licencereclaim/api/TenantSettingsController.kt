package com.licencereclaim.api

import com.licencereclaim.api.dto.PlanUpdateRequestDto
import com.licencereclaim.api.dto.PriceOverrideRequestDto
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.SavingsRecomputeService
import jakarta.servlet.http.HttpSession
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * `PUT /api/v1/tenant/plan` and `PUT /api/v1/tenant/prices/{skuId}` (Task 18). Deliberately the
 * only two `@PutMapping`s in the application -- both write a fact the admin declared about
 * themselves (their plan, a price they actually pay), never a Google-side mutation and never a
 * delete (CLAUDE.md rule 8, "we read; we do not delete" -- see [ApiTest]'s
 * `no destructive endpoint exists anywhere in the application` for the mechanical guard).
 *
 * [updatePlan] needs no follow-up recompute: [SavingsController] reads `tenant.plan_type`
 * fresh on every request rather than from a value frozen into a persisted row, so the plan
 * change is visible immediately. [updatePrice] is the opposite case -- see
 * [SavingsRecomputeService]'s own KDoc for why declaring a price override must trigger a
 * `savings_line` rebuild for the tenant's latest job to actually change what
 * `GET /api/v1/scans/{id}/savings` serves, without a rescan.
 */
@RestController
class TenantSettingsController(
    private val tenants: TenantRepository,
    private val prices: SkuPriceRepository,
    private val credentials: CredentialRepository,
    private val recompute: SavingsRecomputeService,
) {

    @PutMapping("/api/v1/tenant/plan")
    fun updatePlan(@RequestBody body: PlanUpdateRequestDto, session: HttpSession): ResponseEntity<Void> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()

        tenants.updatePlan(tenantId, body.planType, body.renewalDate)
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/api/v1/tenant/prices/{skuId}")
    fun updatePrice(
        @PathVariable skuId: String,
        @RequestBody body: PriceOverrideRequestDto,
        session: HttpSession,
    ): ResponseEntity<Void> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()

        val declaredBy = credentials.adminEmail(tenantId) ?: "unknown"
        prices.upsertOverride(tenantId, skuId, Money(body.monthlyPriceMinor, body.currency), declaredBy)
        recompute.recomputeLatestJob(tenant)

        return ResponseEntity.noContent().build()
    }
}
