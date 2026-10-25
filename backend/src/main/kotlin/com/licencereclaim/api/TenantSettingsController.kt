package com.licencereclaim.api

import com.licencereclaim.api.dto.CurrencyUpdateRequestDto
import com.licencereclaim.api.dto.DigestUpdateRequestDto
import com.licencereclaim.api.dto.MonitoringUpdateRequestDto
import com.licencereclaim.digest.DigestProperties
import com.licencereclaim.api.dto.PlanUpdateRequestDto
import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.PriceOverrideRequestDto
import com.licencereclaim.api.dto.TenantPricesDto
import com.licencereclaim.api.dto.TenantSkuPriceDto
import com.licencereclaim.api.dto.CommitmentRequestDto
import com.licencereclaim.api.dto.UnassignedLineDto
import com.licencereclaim.api.dto.UnassignedSeatsDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.scan.DomainLicenceService
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.PriceCurrencyMismatchException
import com.licencereclaim.scan.SavingsRecomputeService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

/**
 * `PUT /api/v1/tenant/plan`, `PUT /api/v1/tenant/currency` and `PUT /api/v1/tenant/prices/{skuId}` (Task 18), plus the
 * monitoring switch and, since audit B20, `DELETE /api/v1/tenant/prices/{skuId}`. Each writes a
 * fact the admin declared about themselves (their plan, a price they actually pay), never a
 * Google-side mutation (CLAUDE.md rule 8, "we read; we do not delete" -- `SettingsTest` pins the
 * exact PUT and DELETE mappings, so a new one is a deliberate edit).
 *
 * [updatePlan] and [updatePrice] both rebuild stored figures: [SavingsController] reads which
 * figures are realisable from `tenant.plan_type` on every request, but the amounts in
 * `savings_line` are frozen at scan time, and both the plan (Flexible or annual list price) and
 * a declared price change them -- see [SavingsRecomputeService]'s own KDoc. Without the rebuild,
 * `GET /api/v1/scans/{id}/savings` would keep serving the old figure until a rescan.
 */
@RestController
class TenantSettingsController(
    private val tenants: TenantRepository,
    private val credentials: CredentialRepository,
    private val recompute: SavingsRecomputeService,
    private val prices: SkuPriceRepository,
    private val digest: DigestProperties,
    private val licences: DomainLicenceService,
    private val calendar: BusinessCalendar,
) {

    @PutMapping("/api/v1/tenant/plan")
    fun updatePlan(@RequestBody body: PlanUpdateRequestDto, http: HttpServletRequest): ResponseEntity<Void> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        // A date Postgres cannot store used to fail the insert as a 500. A past date is allowed:
        // the renewal plan tells the admin it has passed.
        body.renewalDate?.let { date ->
            val latest = calendar.today().plusYears(MAX_RENEWAL_YEARS_AHEAD)
            if (date.isBefore(EARLIEST_RENEWAL_DATE) || date.isAfter(latest)) {
                throw BadRequestException("renewalDate must be between $EARLIEST_RENEWAL_DATE and $latest, not $date")
            }
        }

        recompute.changePlan(tenantId, body.planType, body.renewalDate)
        return ResponseEntity.noContent().build()
    }

    /**
     * Declares the currency the tenant's Google invoice is in. Every tenant starts in EUR, the
     * only currency Google's list prices are seeded in; a US or UK admin sets theirs here, and
     * every kept figure is repriced in it ([SavingsRecomputeService.changeCurrency]). With no
     * list price in that currency, licences show as unpriced until the admin enters their rates.
     * 409 while a scan runs, like a second scan would be -- decided inside
     * [SavingsRecomputeService.changeCurrency], under the tenant lock a scan's creation takes,
     * so a scan starting at the same moment cannot slip between the check and the change.
     */
    @PutMapping("/api/v1/tenant/currency")
    fun updateCurrency(@RequestBody body: CurrencyUpdateRequestDto, http: HttpServletRequest): ResponseEntity<Void> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        recompute.changeCurrency(tenantId, body.currency)?.let { throw ScanInProgressException(it.id, it.status) }
        return ResponseEntity.noContent().build()
    }

    /** What Settings lists to price: the domain's SKUs with their list and declared prices. */
    @GetMapping("/api/v1/tenant/prices")
    fun listPrices(http: HttpServletRequest): ResponseEntity<TenantPricesDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        return ResponseEntity.ok(
            TenantPricesDto(
                currency = tenant.currency,
                skus = licences.licences(tenant).map { l ->
                    TenantSkuPriceDto(
                        skuId = l.skuId,
                        skuName = l.skuName,
                        seatCount = l.assigned,
                        listPrice = l.listPrice?.toDto(),
                        declaredPrice = l.declaredPrice?.toDto(),
                        committedSeats = l.committedSeats,
                    )
                },
            ),
        )
    }

    /** Licences paid for but assigned to no one (feature 13). */
    @GetMapping("/api/v1/tenant/unassigned-seats")
    fun unassignedSeats(http: HttpServletRequest): ResponseEntity<UnassignedSeatsDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val u = licences.unassigned(tenant)
        fun money(minor: Long?) = minor?.let { MoneyDto(it, tenant.currency) }
        return ResponseEntity.ok(
            UnassignedSeatsDto(
                realisation = u.realisation,
                renewalDate = tenant.renewalDate,
                unassignedSeats = u.unassignedSeats,
                monthlyValue = money(u.monthlyMinor),
                unpricedSkuCount = u.unpricedSkuCount,
                byProvenance = u.byProvenance.mapValues { MoneyDto(it.value, tenant.currency) },
                lines = u.lines.map {
                    UnassignedLineDto(
                        skuId = it.skuId, skuName = it.skuName, committed = it.committed, assigned = it.assigned,
                        unassigned = it.unassigned, monthlyValue = money(it.monthlyMinor), provenance = it.provenance,
                        moreAssignedThanDeclared = it.moreAssignedThanDeclared,
                    )
                },
            ),
        )
    }

    /**
     * Declares how many seats of a SKU the admin pays for, from their invoice (feature 13). Only
     * this app's own setting: nothing in the Workspace changes. Same SKU rule as a price override.
     */
    @PutMapping("/api/v1/tenant/commitments/{skuId}")
    fun updateCommitment(
        @PathVariable skuId: String,
        @RequestBody body: CommitmentRequestDto,
        http: HttpServletRequest,
    ): ResponseEntity<Void> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        if (!prices.isKnownSku(tenantId, skuId)) {
            throw BadRequestException("SKU $skuId is not on the price list and no seat in this domain holds it")
        }
        if (body.seats < 0 || body.seats > MAX_COMMITTED_SEATS) {
            throw BadRequestException("seats must be between 0 and $MAX_COMMITTED_SEATS, not ${body.seats}")
        }
        prices.upsertCommitment(tenantId, skuId, body.seats)
        return ResponseEntity.noContent().build()
    }

    /** Withdraws a declared seat count. Idempotent; our own setting only. */
    @DeleteMapping("/api/v1/tenant/commitments/{skuId}")
    fun clearCommitment(@PathVariable skuId: String, http: HttpServletRequest): ResponseEntity<Void> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        prices.deleteCommitment(tenantId, skuId)
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/api/v1/tenant/prices/{skuId}")
    fun updatePrice(
        @PathVariable skuId: String,
        @RequestBody body: PriceOverrideRequestDto,
        http: HttpServletRequest,
    ): ResponseEntity<Void> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()

        // Item 2 of the batch-2 fix wave: without this check, a currency mismatch reached
        // Money(...) successfully (Money has no currency-identity invariant of its own), was
        // persisted, then silently dropped by PricingEngine's own currency guard -- the line
        // fell back to LIST_PRICE_ESTIMATE and the admin got a 204 "success" for a price that
        // never took effect, still labelled "estimate". Rejected here, at the one place that
        // actually knows the tenant's currency, before the write ever happens.
        if (!prices.isKnownSku(tenantId, skuId)) {
            throw BadRequestException("SKU $skuId is not on the price list and no seat in this domain holds it")
        }
        if (body.currency != tenant.currency) {
            throw BadRequestException(
                "price override currency ${body.currency} does not match tenant currency ${tenant.currency}",
            )
        }
        // Money.init already rejects a negative amount, but as an internal invariant it would
        // surface through ApiExceptionHandler's default (uncaught IllegalArgumentException) as
        // a bare 500 -- see that handler's own KDoc for why it deliberately does not echo an
        // IllegalArgumentException's message as 400. A negative monthlyPriceMinor is client
        // input, caught here, before it ever reaches Money.
        if (body.monthlyPriceMinor < 0) {
            throw BadRequestException("monthlyPriceMinor cannot be negative: ${body.monthlyPriceMinor}")
        }
        // An upper bound for the same reason: an unbounded value overflowed the savings sum on
        // the next read, failing every savings request and every later scan until changed.
        if (body.monthlyPriceMinor > MAX_MONTHLY_PRICE_MINOR) {
            throw BadRequestException(
                "monthlyPriceMinor ${body.monthlyPriceMinor} is above the $MAX_MONTHLY_PRICE_MINOR maximum per seat per month",
            )
        }

        val declaredBy = http.adminEmail() ?: credentials.adminEmail(tenantId) ?: "unknown"
        try {
            recompute.applyPriceOverride(tenantId, skuId, Money(body.monthlyPriceMinor, body.currency), declaredBy)
        } catch (e: PriceCurrencyMismatchException) {
            // The check above, repeated under the tenant lock: the currency changed in between.
            throw BadRequestException(e.message!!)
        }

        return ResponseEntity.noContent().build()
    }

    /**
     * Withdraws a declared price (audit B20): the SKU goes back to its list price, or to
     * unpriced, and every figure is recomputed as for [updatePrice]. Deletes only this app's
     * setting, never anything in the Workspace -- see `SettingsTest`'s destructive-endpoint guard.
     * Idempotent: clearing a price that was never declared is a 204.
     */
    @DeleteMapping("/api/v1/tenant/prices/{skuId}")
    fun clearPrice(@PathVariable skuId: String, http: HttpServletRequest): ResponseEntity<Void> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        recompute.clearPriceOverride(tenantId, skuId)
        return ResponseEntity.noContent().build()
    }

    /** Turns the weekly monitoring rescan on or off (docs/FEATURES.md, Batch 4 feature 2). Off
     *  means no scan runs unless the admin starts one. */
    @PutMapping("/api/v1/tenant/monitoring")
    fun updateMonitoring(@RequestBody body: MonitoringUpdateRequestDto, http: HttpServletRequest): ResponseEntity<Void> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        tenants.setMonitoring(tenantId, body.enabled)
        return ResponseEntity.noContent().build()
    }

    /**
     * Switches change emails on or off (docs/superpowers/specs/2026-09-28-change-digest-email-design.md).
     * On sends them to the admin signed in to *this* session, never to whoever installed the app:
     * only the person who asked may receive them. A session that does not know its admin (one
     * from before the callback recorded it) must sign in again rather than guess. 409 when the
     * server cannot send email at all, so the switch never shows "on" for something that won't.
     */
    @PutMapping("/api/v1/tenant/digest")
    fun updateDigest(@RequestBody body: DigestUpdateRequestDto, http: HttpServletRequest): ResponseEntity<Map<String, String>> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        if (!body.enabled) {
            tenants.setDigestRecipient(tenantId, null)
            return ResponseEntity.noContent().build()
        }
        if (!digest.enabled) return ResponseEntity.status(409).body(mapOf("error" to "DIGEST_UNAVAILABLE"))
        val recipient = http.adminEmail() ?: return ResponseEntity.status(409).body(mapOf("error" to "SIGN_IN_AGAIN"))
        tenants.setDigestRecipient(tenantId, recipient)
        return ResponseEntity.noContent().build()
    }

    companion object {
        /** 10,000.00 a seat a month: far above any Workspace SKU, far below any overflow. */
        const val MAX_MONTHLY_PRICE_MINOR = 1_000_000L

        /** Matches the column's check constraint (V15). */
        const val MAX_COMMITTED_SEATS = 100_000

        /** A renewal date outside these is a typo, not a Workspace contract. */
        val EARLIEST_RENEWAL_DATE: LocalDate = LocalDate.of(2000, 1, 1)
        const val MAX_RENEWAL_YEARS_AHEAD = 10L
    }
}
