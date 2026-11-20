package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.dns.DnsAnswer
import com.licencereclaim.dns.DnsType
import com.licencereclaim.dns.MailDnsJudge
import com.licencereclaim.dns.MailDnsResolver
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.MailDnsRecord
import com.licencereclaim.persistence.MailDnsRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.net.IDN
import java.time.Clock
import java.time.Duration

/**
 * Spec 2026-11-20 §3: the primary domain's public MX, SPF, DMARC and DKIM records, read through [MailDnsResolver] within
 * [BUDGET]: a query not started by then is unknown, never "missing". Every query asked leaves one `scan_evidence` row (`api =
 * 'dns'`, `http_status = 0`, ruling 420), a DKIM key replaced by its length. Isolated in [ScanOrchestrator] like the other
 * optional stages: it never fails a scan, and writes no verdict, figure or price.
 */
@Component
class MailDnsStage(
    private val resolver: MailDnsResolver,
    private val repo: MailDnsRepository,
    private val evidence: EvidenceRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val json = ObjectMapper()

    fun run(tenant: Tenant, job: ScanJob) {
        val started = clock.instant()
        // Ruling 413: the primary domain only, in its ASCII form; one IDN refuses is not checked at all.
        val domain = runCatching { IDN.toASCII(tenant.primaryDomain.trim().trimEnd('.'), IDN.USE_STD3_ASCII_RULES).lowercase() }.getOrNull()
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_DOMAIN }
        if (domain == null) {
            repo.save(tenant.id, job.id, MailDnsRecord(null, false, NOT_CHECKED, started, null, null, null, null, null, null))
            return
        }
        val deadline = started.plus(BUDGET)
        val result = MailDnsJudge.judge(domain) { name, type ->
            if (!clock.instant().isBefore(deadline)) DnsAnswer.Unknown(BUDGET_SPENT)
            else resolver.query(name, type).also { record(tenant, job, name, type, it) }
        }
        repo.save(
            tenant.id, job.id,
            MailDnsRecord(
                domain, true, null, started, result.mx, result.spf, result.dmarc, result.dmarcPolicy, result.dmarcFoundAt, result.dkim,
                fitted(result.details + ("gaps" to result.gaps.map { it.name })),
            ),
        )
    }

    /** The stage could not run: every status unknown on this scan, never a gap and never "fixed". */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        repo.save(tenant.id, job.id, MailDnsRecord(tenant.primaryDomain.take(MAX_DOMAIN), false, reason, clock.instant(), null, null, null, null, null, null))
    }

    private fun record(tenant: Tenant, job: ScanJob, name: String, type: DnsType, answer: DnsAnswer) {
        val dkim = name.startsWith("${MailDnsJudge.DKIM_SELECTOR}._domainkey.")
        val body = when (answer) {
            is DnsAnswer.Records -> mapOf("result" to "RECORDS", "rcode" to answer.rcode, "records" to answer.data.map { if (dkim) withoutKey(it) else it })
            is DnsAnswer.None -> mapOf("result" to "NONE", "rcode" to answer.rcode, "records" to emptyList<String>())
            is DnsAnswer.Unknown -> mapOf("result" to "UNKNOWN", "rcode" to answer.reason, "records" to emptyList<String>())
        }
        evidence.record(tenant.id, job.id, API, "${type.name} $name", json.writeValueAsString(mapOf("name" to name, "type" to type.name)), json.writeValueAsString(body), 0)
    }

    /** Ruling 420: the key says nothing the status does not, and is long: its length stands in for it. */
    private fun withoutKey(record: String): String =
        KEY.replace(record) { m -> "${m.groupValues[1]}[key, ${m.groupValues[2].replace(Regex("\\s+"), "").length} characters]" }

    /** `mail_dns_scan.details` holds at most 4 000 octets: fewer MX hosts first, then nothing but a note. */
    private fun fitted(details: Map<String, Any>): Map<String, Any> {
        fun size(d: Map<String, Any>) = json.writeValueAsString(d).toByteArray(Charsets.UTF_8).size
        if (size(details) <= MAX_DETAILS) return details
        val fewer = details + ("mx" to ((details["mx"] as? List<*>)?.take(3) ?: emptyList<Any>()))
        if (size(fewer) <= MAX_DETAILS) return fewer
        return mapOf("omitted" to true, "gaps" to (details["gaps"] ?: emptyList<Any>()), "spfCount" to (details["spfCount"] ?: 0))
    }

    companion object {
        /** Spec 2026-11-20 §3.1: the whole stage's time; per query the resolver's own timeout applies. */
        val BUDGET: Duration = Duration.ofSeconds(15)
        const val API = "dns"
        const val NOT_CHECKED = "NOT_CHECKED"
        const val BUDGET_SPENT = "BUDGET_SPENT"
        /** Under the column's 4 000 octets: jsonb's own text prints ": " and ", " and runs longer than Jackson's (ruling 241). */
        private const val MAX_DETAILS = 3_600
        private const val MAX_DOMAIN = 253
        private val KEY = Regex("""(\bp\s*=\s*)([^;]+)""")
    }
}
