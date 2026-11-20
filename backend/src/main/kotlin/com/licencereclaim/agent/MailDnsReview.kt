package com.licencereclaim.agent

import com.licencereclaim.dns.DmarcStatus
import com.licencereclaim.dns.MailDnsGap
import com.licencereclaim.dns.MxStatus
import com.licencereclaim.dns.SpfStatus
import com.licencereclaim.persistence.MailDnsRecord
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** What the scan the rules run for looked up of the mail DNS: [record] null, no look was recorded (nothing is known). */
data class MailDnsLook(val record: MailDnsRecord?)

/** The three records a [MailDnsGap] can be in; DKIM is never a gap (ruling 416). */
enum class MailDnsRecordKind(val label: String, val helpUrl: String) {
    MX("MX record", ProposalRules.HELP_MX),
    SPF("SPF record", ProposalRules.HELP_SPF),
    DMARC("DMARC record", ProposalRules.HELP_DMARC),
}

/**
 * Ruling 482: a `MAIL_DNS_GAP` finding and its review say only what the latest look saw. The finding keeps the gaps this look
 * found (`gaps`), the ones an earlier look found whose record this look could not answer (`gapsUnknown`), and the day each was
 * last seen (`gapsSeenOn`). The review is worded from those and this scan's look: a gap seen again is stated, a gap whose record
 * was answered without it is gone, and a gap whose record could not be looked up says so, with the day it was last seen.
 */
object MailDnsReview {
    const val GAPS = "gaps"
    const val GAPS_UNKNOWN = "gapsUnknown"
    const val GAPS_SEEN_ON = "gapsSeenOn"

    fun record(gap: MailDnsGap): MailDnsRecordKind = when (gap) {
        MailDnsGap.MX_NONE -> MailDnsRecordKind.MX
        MailDnsGap.SPF_NONE, MailDnsGap.SPF_MULTIPLE, MailDnsGap.SPF_PASS_ALL -> MailDnsRecordKind.SPF
        MailDnsGap.DMARC_NONE, MailDnsGap.DMARC_MULTIPLE, MailDnsGap.DMARC_INVALID -> MailDnsRecordKind.DMARC
    }

    /** Whether [r] answered [kind] definitely: a look that ran, with a status for it that is not unknown. */
    fun answered(kind: MailDnsRecordKind, r: MailDnsRecord?): Boolean {
        if (r == null || !r.fetched) return false
        return when (kind) {
            MailDnsRecordKind.MX -> r.mx != null && r.mx != MxStatus.UNKNOWN
            MailDnsRecordKind.SPF -> r.spf != null && r.spf != SpfStatus.UNKNOWN
            MailDnsRecordKind.DMARC -> r.dmarc != null && r.dmarc != DmarcStatus.UNKNOWN
        }
    }

    private fun gapsAt(f: Finding, key: String): List<MailDnsGap> =
        (f.details[key] as? List<*>).orEmpty().mapNotNull { g -> MailDnsGap.entries.firstOrNull { it.name == g } }

    /** Every gap [f] recorded, seen on its last look or carried from before it; a name this build does not know is dropped. */
    fun recorded(f: Finding): List<MailDnsGap> = (gapsAt(f, GAPS) + gapsAt(f, GAPS_UNKNOWN)).distinct().sortedBy { it.ordinal }

    /** The day [gap] was last seen; a finding from before `gapsSeenOn` was kept gives its last sighting, in [zone]. */
    fun seenOn(f: Finding, gap: MailDnsGap, zone: ZoneId = ZoneOffset.UTC): LocalDate =
        ((f.details[GAPS_SEEN_ON] as? Map<*, *>)?.get(gap.name) as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: f.lastSeenAt.atZone(zone).toLocalDate()

    /**
     * The review of [f] on the scan of [scanOn] that saw [look]: its words and Google's guide for its first gap, or null when
     * there is nothing true to say (no domain, no gap recorded, or every recorded gap fixed and every record answered). [look]
     * null (a context that has no look, never the scan hook's): the recorded gaps as the finding states them.
     */
    fun text(f: Finding, look: MailDnsLook?, scanOn: LocalDate): Pair<String, String>? {
        val domain = f.details["domain"] as? String ?: return null
        val recorded = recorded(f).takeIf { it.isNotEmpty() } ?: return null
        val spfCount = (f.details["spfCount"] as? Number)?.toInt()
        if (look == null) return ProposalText.mailDnsGap(domain, recorded, spfCount) to ProposalRules.helpUrl(recorded.first())
        val r = look.record
        val seen = r?.takeIf { it.fetched }?.let(FindingProducers::mailDnsGaps).orEmpty()
        val current = recorded.filter { answered(record(it), r) && it in seen }
        val unknown = recorded.filter { !answered(record(it), r) }
        if (current.isEmpty() && unknown.isEmpty()) {
            // Every gap named is gone, yet the finding is held open by a record this look could not answer (ruling 419).
            val unanswered = MailDnsRecordKind.entries.filter { !answered(it, r) }.takeIf { it.isNotEmpty() } ?: return null
            return ProposalText.mailDnsGapsNotFound(domain, unanswered.map { it.label }, scanOn) to unanswered.first().helpUrl
        }
        val sentences = (current + unknown).sortedBy { it.ordinal }.map { g ->
            if (g in current) ProposalText.mailDnsGapSentence(domain, g, spfCount) else ProposalText.mailDnsGapUnknown(domain, g, scanOn, seenOn(f, g))
        }
        return ProposalText.mailDnsClosing(sentences) to ProposalRules.helpUrl((current + unknown).minByOrNull { it.ordinal }!!)
    }
}
