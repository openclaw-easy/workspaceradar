package com.licencereclaim.agent

import com.licencereclaim.persistence.EditionScanRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.savings.BusinessEdition
import org.springframework.stereotype.Component
import java.util.Locale
import java.util.UUID

/** What one scan measured about the domain's pooled storage: what is used (null: unknown, never zero), and how many seats hold each licence. */
data class DomainStorage(val usedMb: Long?, val seatsBySku: Map<String, Int>)

/**
 * Pure. Would one release leave the domain's pooled storage tight? A release shrinks the pool on the
 * Business editions, and the approval would otherwise never look. The pool is worked out from the edition
 * ([BusinessEdition.poolMbPerUser]) and never read from Google's `total_quota_in_mb`, which Google
 * documents as negative for some customers.
 *
 * A warning, never a block, and a claim only when every fact is known: the domain holds exactly one licence
 * type and it is a Business edition (any other could add a pool we have no figure for), and the licence
 * being released is that edition (an add-on's release takes nothing from the pool).
 */
object StorageCheck {
    data class Tight(val usedGb: Long, val poolGb: Long)

    /** Tight when more than this share of what would be left is in use. Exactly this share is not tight. */
    private const val TIGHT_PERCENT = 90
    const val MB_PER_GB = 1024L

    fun afterRelease(storage: DomainStorage?, releasedSku: String): Tight? {
        val usedMb = storage?.usedMb?.takeIf { it >= 0 } ?: return null
        val (sku, seats) = storage.seatsBySku.filterValues { it > 0 }.entries.singleOrNull()?.toPair() ?: return null
        val edition = BusinessEdition.ofSku(sku) ?: return null
        if (releasedSku != sku) return null
        val poolMb = edition.poolMbPerUser * (seats - 1)
        if (usedMb * 100 <= poolMb * TIGHT_PERCENT) return null
        return Tight(roundedGb(usedMb), roundedGb(poolMb))
    }

    fun sentence(t: Tight): String =
        "Check storage first: the domain uses about ${grouped(t.usedGb)} GB, and without this licence the pool is about ${grouped(t.poolGb)} GB."

    private fun roundedGb(mb: Long) = (mb + MB_PER_GB / 2) / MB_PER_GB

    private fun grouped(n: Long) = String.format(Locale.UK, "%,d", n)

    /** [mb] to whole GB, half up and grouped, as the sentence above writes them. */
    fun wholeGb(mb: Long): String = grouped(roundedGb(mb))
}

/** Reads a scan's [DomainStorage] from what the scan stored: the edition stage's figure and the licences on its seats. */
@Component
class DomainStorageReader(
    private val editions: EditionScanRepository,
    private val results: ScanResultRepository,
    private val jobs: ScanJobRepository,
) {
    /** Null when the scan recorded no edition facts: it ran before the check existed, or the stage failed. */
    fun forScan(tenantId: UUID, jobId: UUID): DomainStorage? {
        val record = editions.find(tenantId, jobId) ?: return null
        return DomainStorage(record.usedMb.takeIf { record.storageFetched }, results.seatLicenceSkus(tenantId, jobId).values.flatten().groupingBy { it }.eachCount())
    }

    fun forLatestScan(tenantId: UUID): DomainStorage? = jobs.latestFinished(tenantId)?.let { forScan(tenantId, it.id) }
}
