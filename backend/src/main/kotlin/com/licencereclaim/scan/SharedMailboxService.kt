package com.licencereclaim.scan

import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.MailboxSeat
import com.licencereclaim.savings.SharedMailboxEngine
import com.licencereclaim.savings.SharedMailboxes
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Shared role mailboxes on paid seats (feature 16) for one scan, from what that scan already
 * stored -- verdicts, the three count signals, each seat's licences -- priced at read time, so a
 * price the admin declares later applies at once. No Google call of its own.
 */
@Service
class SharedMailboxService(
    private val results: ScanResultRepository,
    private val seats: SeatRepository,
    private val licences: DomainLicenceService,
    private val engine: SharedMailboxEngine,
) {

    fun find(tenant: Tenant, jobId: UUID): SharedMailboxes {
        val verdicts = results.verdicts(tenant.id, jobId)
        val emails = seats.emails(tenant.id)
        val signals = results.signalPresence(
            tenant.id, jobId,
            listOf(SharedMailboxEngine.RECEIVED, SharedMailboxEngine.DRIVE_CREATED, SharedMailboxEngine.CHAT_SENT),
        )
        val skus = results.seatLicenceSkus(tenant.id, jobId)
        val price = licences.skuPrices(tenant)
        // An account holding no licence costs nothing: there is nothing to save by turning it into
        // a Group, so it is no candidate -- the same as SavingsEngine, never "unpriced".
        val input = verdicts.filter { skus[it.seatId].orEmpty().isNotEmpty() }.map { v ->
            val held = skus.getValue(v.seatId).map(price)
            val priced = held.filter { it.first != null }
            val unpriced = priced.size < held.size
            MailboxSeat(
                seatId = v.seatId,
                primaryEmail = emails[v.seatId] ?: "",
                state = v.state,
                suspended = v.suspended,
                signalsFetched = signals[v.seatId]?.first.orEmpty(),
                signalsActive = signals[v.seatId]?.second.orEmpty(),
                // A seat counts as priced only when every licence on it is: never a partial sum shown as whole.
                monthlyMinor = if (unpriced) null else priced.sumOf { it.first!! },
                provenance = when {
                    unpriced -> PriceProvenance.UNPRICED
                    priced.all { it.second == PriceProvenance.ADMIN_DECLARED } -> PriceProvenance.ADMIN_DECLARED
                    else -> PriceProvenance.LIST_PRICE_ESTIMATE
                },
            )
        }
        return engine.find(input, tenant.planType)
    }
}
