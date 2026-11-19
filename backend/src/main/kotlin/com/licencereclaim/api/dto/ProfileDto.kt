package com.licencereclaim.api.dto

import com.licencereclaim.savings.PlanType
import java.time.LocalDate
import java.util.UUID

/** "Your domain as I see it" (agent step 3a, spec §3): what the scan read, for the admin to confirm or correct. */
data class ProfileDto(
    val answered: Boolean,
    val skus: List<ProfileSkuDto>,
    /** Every seat the scan saw, judged or not. */
    val seats: Int,
    /** Of [seats], those it could not judge for want of usage data. */
    val notJudged: Int,
    val adminRoles: Int,
    val soleSuperAdmin: Boolean,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val idleSeats: List<ProfileSeatDto>,
    /** Spec 2026-11-19 §3: archived accounts by their Archived User SKU ("3 archived accounts on Business Standard – Archived User"). */
    val archived: List<ProfileSkuDto> = emptyList(),
    /** Seats on Vault Former Employee. Inventory, no finding. */
    val vaultFormerEmployees: Int = 0,
)

data class ProfileSkuDto(val skuId: String, val name: String, val count: Int)

data class ProfileSeatDto(val seatId: UUID, val email: String, val skuName: String?, val monthlyMinor: Long?, val currency: String?)
