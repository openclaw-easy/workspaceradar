package com.licencereclaim.dns

/** Spec 2026-11-20 §3.3: the definite failures (ruling 417), in the order the review states them. */
enum class MailDnsGap { MX_NONE, SPF_NONE, SPF_MULTIPLE, SPF_PASS_ALL, DMARC_NONE, DMARC_MULTIPLE, DMARC_INVALID }

/**
 * One look at the primary domain's mail DNS. [details]: what the screen and the review show (the SPF and DMARC records verbatim,
 * each cut to [MailDnsJudge.MAX_RECORD]; up to [MailDnsJudge.MAX_MX_HOSTS] MX hosts; the SPF record count); never a DKIM key.
 */
data class MailDnsResult(
    val mx: MxStatus,
    val spf: SpfStatus,
    val dmarc: DmarcStatus,
    val dmarcPolicy: String?,
    val dmarcFoundAt: String?,
    val dkim: DkimStatus,
    val details: Map<String, Any>,
    val gaps: List<MailDnsGap>,
)

/** Ruling 419: `MAIL_DNS_GAP` may resolve only on a scan whose MX, SPF and DMARC were all answered. */
val MailDnsResult.allGapChecksKnown: Boolean
    get() = mx != MxStatus.UNKNOWN && spf != SpfStatus.UNKNOWN && dmarc != DmarcStatus.UNKNOWN

/**
 * Spec 2026-11-20 §3.2, pure: the four checks from public DNS answers. [answers] is asked in a fixed order (MX, the domain's
 * TXT, the DMARC walk, DKIM) so a caller's time budget cuts the last ones first. Only [DnsAnswer.None] can make a status
 * "missing"; an [DnsAnswer.Unknown] answer is never a gap.
 */
object MailDnsJudge {
    const val MAX_RECORD = 512
    const val MAX_MX_HOSTS = 10
    const val DKIM_SELECTOR = "google"

    /** Google's MX hosts, current and legacy ("aspmx…"), compared without case or the trailing dot. */
    val GOOGLE_MX: Set<String> = setOf("smtp.google.com", "aspmx.l.google.com") +
        (1..4).map { "alt$it.aspmx.l.google.com" } + (2..5).map { "aspmx$it.googlemail.com" }

    private val SPF_START = Regex("^v=spf1(\\s|$)", RegexOption.IGNORE_CASE)
    private val DMARC_START = Regex("^v=DMARC1\\s*(;|$)", RegexOption.IGNORE_CASE)
    private val PASS_ALL = Regex("^\\+?all$", RegexOption.IGNORE_CASE)
    private val GOOGLE_SPF = Regex("^(\\+?include:_spf\\.google\\.com\\.?|redirect=_spf\\.google\\.com\\.?)$", RegexOption.IGNORE_CASE)

    fun judge(domain: String, answers: (String, DnsType) -> DnsAnswer): MailDnsResult {
        val details = linkedMapOf<String, Any>()
        val mx = mx(answers(domain, DnsType.MX), details)
        val spf = spf(answers(domain, DnsType.TXT), details)
        val dmarc = dmarc(domain, answers, details)
        val dkim = dkim(answers("$DKIM_SELECTOR._domainkey.$domain", DnsType.TXT))
        val gaps = listOfNotNull(
            MailDnsGap.MX_NONE.takeIf { mx == MxStatus.NONE },
            MailDnsGap.SPF_NONE.takeIf { spf == SpfStatus.NONE },
            MailDnsGap.SPF_MULTIPLE.takeIf { spf == SpfStatus.MULTIPLE },
            MailDnsGap.SPF_PASS_ALL.takeIf { spf == SpfStatus.PASS_ALL },
            MailDnsGap.DMARC_NONE.takeIf { dmarc.status == DmarcStatus.NONE },
            MailDnsGap.DMARC_MULTIPLE.takeIf { dmarc.status == DmarcStatus.MULTIPLE },
            MailDnsGap.DMARC_INVALID.takeIf { dmarc.status == DmarcStatus.INVALID },
        )
        return MailDnsResult(mx, spf, dmarc.status, dmarc.policy, dmarc.foundAt, dkim, details, gaps)
    }

    private fun cut(record: String) = if (record.length <= MAX_RECORD) record else record.take(MAX_RECORD)

    private fun host(data: String): String? = data.trim().split(Regex("\\s+")).takeIf { it.size == 2 }?.get(1)?.lowercase()

    private fun mx(answer: DnsAnswer, details: MutableMap<String, Any>): MxStatus = when (answer) {
        is DnsAnswer.Unknown -> MxStatus.UNKNOWN
        is DnsAnswer.None -> MxStatus.NONE
        is DnsAnswer.Records -> {
            val pairs = answer.data.map { it.trim().split(Regex("\\s+")) }
            val hosts = answer.data.mapNotNull(::host)
            details["mx"] = hosts.map { it.trimEnd('.') }.filter { it.isNotEmpty() }.take(MAX_MX_HOSTS)
            when {
                hosts.isEmpty() -> MxStatus.UNKNOWN
                // RFC 7505: a single "0 ." says the domain takes no mail.
                pairs.size == 1 && pairs.single().getOrNull(0) == "0" && hosts.single() == "." -> MxStatus.NULL_MX
                hosts.any { it.trimEnd('.') in GOOGLE_MX } -> MxStatus.GOOGLE
                else -> MxStatus.OTHER
            }
        }
    }

    private fun spf(answer: DnsAnswer, details: MutableMap<String, Any>): SpfStatus = when (answer) {
        is DnsAnswer.Unknown -> SpfStatus.UNKNOWN
        is DnsAnswer.None -> SpfStatus.NONE
        is DnsAnswer.Records -> {
            val records = answer.data.map { it.trim() }.filter { SPF_START.containsMatchIn(it) }
            details["spfCount"] = records.size
            if (records.isNotEmpty()) details["spf"] = records.take(2).map(::cut)
            when {
                records.isEmpty() -> SpfStatus.NONE
                records.size > 1 -> SpfStatus.MULTIPLE
                else -> {
                    val terms = records.single().split(Regex("\\s+")).drop(1)
                    when {
                        terms.any { PASS_ALL.matches(it) } -> SpfStatus.PASS_ALL
                        terms.any { GOOGLE_SPF.matches(it) } -> SpfStatus.GOOGLE
                        else -> SpfStatus.NOT_DIRECT
                    }
                }
            }
        }
    }

    private data class Dmarc(val status: DmarcStatus, val policy: String?, val foundAt: String?)

    private val POLICIES = setOf("none", "quarantine", "reject")

    /**
     * Ruling 418: `_dmarc.{domain}`, then each parent while two labels remain, stopping at the first name with a DMARC record.
     * An unknown answer before any record makes the whole status unknown: the record may be at that very name.
     */
    private fun dmarc(domain: String, answers: (String, DnsType) -> DnsAnswer, details: MutableMap<String, Any>): Dmarc {
        val start = domain.trimEnd('.')
        var labels = start.split('.')
        while (labels.size >= 2) {
            val at = labels.joinToString(".")
            when (val answer = answers("_dmarc.$at", DnsType.TXT)) {
                is DnsAnswer.Unknown -> return Dmarc(DmarcStatus.UNKNOWN, null, null)
                is DnsAnswer.None -> Unit
                is DnsAnswer.Records -> {
                    val records = answer.data.map { it.trim() }.filter { DMARC_START.containsMatchIn(it) }
                    if (records.isNotEmpty()) {
                        details["dmarc"] = records.take(2).map(::cut)
                        if (records.size > 1) return Dmarc(DmarcStatus.MULTIPLE, null, at)
                        val tags = tags(records.single())
                        val p = tags["p"]?.lowercase()
                        // Ruling 485 (RFC 7489 §6.3): a record found at a parent governs the domain by its sp=, else by its p=; a record
                        // whose p= is no policy is invalid wherever it is found.
                        val applied = if (at != start && "sp" in tags) tags["sp"]?.lowercase() else p
                        return when {
                            p !in POLICIES -> Dmarc(DmarcStatus.INVALID, null, at)
                            applied == "none" -> Dmarc(DmarcStatus.MONITOR, applied, at)
                            applied == "quarantine" || applied == "reject" -> Dmarc(DmarcStatus.ENFORCED, applied, at)
                            else -> Dmarc(DmarcStatus.INVALID, null, at)
                        }
                    }
                }
            }
            labels = labels.drop(1)
        }
        return Dmarc(DmarcStatus.NONE, null, null)
    }

    /** Ruling 416: never a gap. A record with no `p=` tag is no key under the default selector. */
    private fun dkim(answer: DnsAnswer): DkimStatus = when (answer) {
        is DnsAnswer.Unknown -> DkimStatus.UNKNOWN
        is DnsAnswer.None -> DkimStatus.NOT_AT_DEFAULT
        is DnsAnswer.Records -> {
            val keys = answer.data.mapNotNull { tags(it)["p"] }
            when {
                keys.any { it.isNotEmpty() } -> DkimStatus.FOUND
                keys.isNotEmpty() -> DkimStatus.EMPTY_KEY
                else -> DkimStatus.NOT_AT_DEFAULT
            }
        }
    }

    /** `k=v; k=v` tags (DMARC, DKIM): keys lower-cased, values trimmed, whitespace inside a value removed (a DKIM key wraps). */
    fun tags(record: String): Map<String, String> =
        record.split(';').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i).trim().lowercase() to part.substring(i + 1).replace(Regex("\\s+"), "")
        }.toMap()
}
