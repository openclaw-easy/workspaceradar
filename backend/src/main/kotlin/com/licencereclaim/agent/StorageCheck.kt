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
 * Pure. Would the releases proposed leave the domain's pooled storage tight? A release shrinks the pool on the
 * Business editions, and the approval would otherwise never look. The pool is worked out from the edition
 * ([BusinessEdition.poolMbPerUser]) and never read from Google's `total_quota_in_mb`, which Google
 * documents as negative for some customers. Releases that each look fine can together overrun it, so they are judged
 * together: every open and candidate release of that licence on the scan, this one among them.
 *
 * A warning, never a block, and a claim only when every fact is known: the domain holds exactly one licence
 * type and it is a Business edition (any other could add a pool we have no figure for), and the licence
 * being released is that edition (an add-on's release takes nothing from the pool).
 */
object StorageCheck {
    /** [releases] is how many were judged together: more than one makes it their combined effect. */
    data class Tight(val usedGb: Long, val poolGb: Long, val releases: Int = 1)

    /** Tight when more than this share of what would be left is in use. Exactly this share is not tight. */
    private const val TIGHT_PERCENT = 90
    const val MB_PER_GB = 1024L

    fun afterRelease(storage: DomainStorage?, releasedSku: String, releases: Int = 1): Tight? {
        val usedMb = storage?.usedMb?.takeIf { it >= 0 } ?: return null
        val (sku, seats) = storage.seatsBySku.filterValues { it > 0 }.entries.singleOrNull()?.toPair() ?: return null
        val edition = BusinessEdition.ofSku(sku) ?: return null
        if (releasedSku != sku) return null
        val leaving = releases.coerceAtLeast(1)
        val poolMb = edition.poolMbPerUser * (seats - leaving).coerceAtLeast(0)
        if (usedMb * 100 <= poolMb * TIGHT_PERCENT) return null
        return Tight(roundedGb(usedMb), roundedGb(poolMb), leaving)
    }

    /** What the domain uses and its whole pool now, in MB. */
    data class Pool(val usedMb: Long, val poolMb: Long)

    /**
     * Spec 2026-11-20 §6, Home's storage line: the domain's pool today, on the same terms as [afterRelease] (one licence type
     * held, a Business edition, a used figure that is not Google's negative oddity); null when any is unknown, never a guess.
     */
    fun pool(storage: DomainStorage?): Pool? {
        val usedMb = storage?.usedMb?.takeIf { it >= 0 } ?: return null
        val (sku, seats) = storage.seatsBySku.filterValues { it > 0 }.entries.singleOrNull()?.toPair() ?: return null
        val edition = BusinessEdition.ofSku(sku) ?: return null
        return Pool(usedMb, edition.poolMbPerUser * seats)
    }

    fun sentence(t: Tight): String {
        val after = if (t.releases > 1) "if every proposed licence is released" else "without this licence"
        return "Check storage first: the domain uses about ${grouped(t.usedGb)} GB, and $after the pool is about ${grouped(t.poolGb)} GB."
    }

    /** How many distinct releases of each licence these proposal keys name. */
    fun releasesBySku(keys: Collection<String>): Map<String, Int> =
        keys.toSet().mapNotNull(ProposalKey::releasedSku).groupingBy { it }.eachCount()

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
