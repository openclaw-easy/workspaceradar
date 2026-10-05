package com.licencereclaim.api.dto

import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.pricing.PriceProvenance
import java.time.LocalDate
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/shared-mailboxes` (feature 16): active paid seats that look like a shared
 * role mailbox. A suggestion, never a verdict. `state` is PENDING until the scan finishes.
 * [monthlyValue] is null when nothing is priced -- never a fake zero.
 */
data class SharedMailboxesDto(
    val jobId: UUID,
    val state: String,
    val candidates: List<SharedMailboxDto>,
    val monthlyValue: MoneyDto?,
    val unpricedCount: Int,
    val byProvenance: Map<PriceProvenance, MoneyDto>,
    val realisation: BankedRealisation,
    val renewalDate: LocalDate?,
)

data class SharedMailboxDto(
    val seatId: UUID,
    val primaryEmail: String,
    val monthlyCost: MoneyDto?,
    val provenance: PriceProvenance,
)
