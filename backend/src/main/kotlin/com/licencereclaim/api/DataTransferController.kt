package com.licencereclaim.api

import com.licencereclaim.agent.ApproveOutcome
import com.licencereclaim.agent.DataTransferRules
import com.licencereclaim.agent.DataTransferService
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.TransferView
import com.licencereclaim.api.dto.TransferApprovalDto
import com.licencereclaim.api.dto.TransferOptionsDto
import com.licencereclaim.api.dto.TransferRecipientDto
import com.licencereclaim.api.dto.TransferRequestDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.billing.BillingReasons
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Data transfer spec (2026-11-21) §3, §8: the transfer dialog's two calls. Both are 404 while the feature is off for the tenant
 * (`DATA_TRANSFER_ENABLED`, its preview list, or approvals off): nothing about transfers exists then. Nothing here calls Google.
 */
@RestController
@RequestMapping(DataTransferController.BASE)
class DataTransferController(
    private val tenants: TenantRepository,
    private val credentials: CredentialRepository,
    private val service: DataTransferService,
) {
    private val log = LoggerFactory.getLogger(DataTransferController::class.java)

    /**
     * Data transfer spec §7.2 (M-10): one leaver's transfer as the checklist shows it, so the page can follow a transfer it just
     * approved, or one it came back to from Google's permission screen, without reloading the whole People page.
     */
    @GetMapping
    fun leaver(@RequestParam seatId: UUID, http: HttpServletRequest): ResponseEntity<com.licencereclaim.api.dto.LeaverTransferDto> {
        val tenant = tenant(http) ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        // R-4: a seat that is not this tenant's is not found, as `options` says NOT_FOUND.
        if (!service.isSeat(tenant, seatId)) return ResponseEntity.notFound().build()
        val v = service.leaverTransfer(tenant, seatId) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(com.licencereclaim.api.dto.LeaverTransferDto(v.offer, v.latest?.toDto(withdrawable(v.latest))))
    }

    /** Whether a transfer can be approved for the leaver [seatId] now, and to whom (ruling 1052). */
    @GetMapping("/options")
    fun options(@RequestParam seatId: UUID, http: HttpServletRequest): ResponseEntity<TransferOptionsDto> {
        val tenant = tenant(http) ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (!service.enabled(tenant)) return ResponseEntity.notFound().build()
        val o = service.options(tenant, seatId)
        return ResponseEntity.ok(TransferOptionsDto(o.unavailable, o.recipients.map { TransferRecipientDto(it.seatId, it.email) }, o.needsGrant, o.paid))
    }

    /**
     * The approval (spec §3.2): the leaver, the recipient the admin chose, the calendar box, and the "cannot be undone" box
     * ([TransferRequestDto.confirmed], ruling 1060), without which nothing is stored. 200 with the transfer and, when the scope is
     * not yet held, the grant address that comes back to this leaver; 402 not paid; 404 no such leaver; 409 with a reason.
     */
    @PostMapping
    fun request(@RequestBody body: TransferRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (!service.enabled(tenant)) return ResponseEntity.notFound().build()
        val seatId = body.seatId ?: return badRequest("SEAT_REQUIRED")
        val recipientId = body.recipientSeatId ?: return badRequest("RECIPIENT_REQUIRED")
        if (!body.confirmed) return badRequest("CONFIRMATION_REQUIRED")
        return when (val r = service.request(tenant, seatId, recipientId, body.includeCalendar, who(http, tenant))) {
            is ApproveOutcome.Approved -> {
                log.info("tenant {}: transfer {} approved", tenant.id, r.proposalId)
                val view = service.views(tenant, listOf(r.proposalId))[r.proposalId] ?: return ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("reason" to "NOT_STORED"))
                val grant = if (r.needsGrant || view.proposal?.holdReason == HoldReason.SCOPE_REQUIRED) grantUrl(seatId) else null
                ResponseEntity.ok(TransferApprovalDto(view.toDto(withdrawable(view)), grant))
            }
            ApproveOutcome.PaidFeature -> ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(mapOf("reason" to BillingReasons.PAID_FEATURE))
            ApproveOutcome.NotFound -> ResponseEntity.notFound().build()
            is ApproveOutcome.Refused -> ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("reason" to r.reason))
        }
    }

    private fun tenant(http: HttpServletRequest): Tenant? = http.tenantId()?.let(tenants::find)

    private fun who(http: HttpServletRequest, tenant: Tenant): String? =
        (http.adminEmail() ?: credentials.adminEmail(tenant.id))?.trim()?.lowercase()

    private fun badRequest(error: String): ResponseEntity<Any> = ResponseEntity.badRequest().body(mapOf("error" to error))

    companion object {
        const val BASE = "/api/v1/agent/transfers"

        /** The Data Transfer grant, back to the leaver's checklist entry on People (spec §6). */
        fun grantUrl(seatId: UUID): String = "/oauth2/grant?feature=DATA_TRANSFER&return=" + URLEncoder.encode("/people?grant=DATA_TRANSFER#leaver-$seatId", StandardCharsets.UTF_8)

        /** Approved and only waiting (not yet claimed, nor waiting on an unknown outcome): Withdraw still applies. */
        fun withdrawable(v: TransferView): Boolean =
            v.proposal?.state == ProposalState.APPROVED && v.proposal.holdReason != HoldReason.UNKNOWN_OUTCOME && v.shown == DataTransferRules.TransferStatus.WAITING
    }
}
