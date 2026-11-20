package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.dns.DkimStatus
import com.licencereclaim.dns.DmarcStatus
import com.licencereclaim.dns.DnsAnswer
import com.licencereclaim.dns.DnsType
import com.licencereclaim.dns.MailDnsResolver
import com.licencereclaim.dns.MxStatus
import com.licencereclaim.dns.SpfStatus
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.MailDnsRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Spec 2026-11-20 §3.1, §3.3: the stage's budget, the domain it asks, and one evidence row per query asked. */
class MailDnsStageTest(
    @Autowired val repo: MailDnsRepository,
    @Autowired val evidence: EvidenceRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val jdbc: JdbcClient,
    @Autowired val mapper: ObjectMapper,
) : PostgresTestBase() {
    private val key = "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAsecret"

    /** A clock each query moves on by [step]: the budget is spent by the number of queries, not by real time. */
    private class SteppingClock(private var now: Instant, private val step: Duration) : Clock() {
        fun tick() { now = now.plus(step) }
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
    }

    private class Resolver(private val clock: SteppingClock?, private val answers: (String, DnsType) -> DnsAnswer) : MailDnsResolver {
        val asked = mutableListOf<String>()
        override fun query(name: String, type: DnsType): DnsAnswer = answers(name, type).also { asked += "${type.name} $name"; clock?.tick() }
    }

    private fun answers(domain: String): (String, DnsType) -> DnsAnswer = { name, type ->
        when (name to type) {
            domain to DnsType.MX -> DnsAnswer.Records("NOERROR", listOf("1 smtp.google.com."))
            domain to DnsType.TXT -> DnsAnswer.Records("NOERROR", listOf("v=spf1 include:_spf.google.com ~all"))
            "google._domainkey.$domain" to DnsType.TXT -> DnsAnswer.Records("NOERROR", listOf("v=DKIM1; k=rsa; p=$key"))
            else -> DnsAnswer.None("NXDOMAIN")
        }
    }

    private fun run(domain: String, resolver: Resolver, clock: Clock): Pair<java.util.UUID, java.util.UUID> {
        val t = tenants.create("C-dns-${domain.hashCode()}", domain)
        val job = jobs.create(t.id, 90)
        MailDnsStage(resolver, repo, evidence, clock).run(t, job)
        return t.id to job.id
    }

    @Test
    fun `each query leaves one evidence row, public DNS with no HTTP status, the DKIM key replaced by its length`() {
        val resolver = Resolver(null, answers("x.test"))
        val (t, j) = run("x.test", resolver, Clock.fixed(Instant.parse("2026-11-20T08:00:00Z"), ZoneOffset.UTC))

        val rows = evidence.all(t, j)
        assertThat(rows.map { it.endpoint }).containsExactly("MX x.test", "TXT x.test", "TXT _dmarc.x.test", "TXT google._domainkey.x.test")
        assertThat(rows).allSatisfy {
            assertThat(it.api).isEqualTo("dns")
            assertThat(it.httpStatus).isZero()
        }
        val mx = mapper.readTree(rows.first().responseBody)
        assertThat(mx["result"].asText()).isEqualTo("RECORDS")
        assertThat(mx["rcode"].asText()).isEqualTo("NOERROR")
        assertThat(mx["records"][0].asText()).isEqualTo("1 smtp.google.com.")
        assertThat(mapper.readTree(rows.first().requestParams).toString()).isEqualTo("""{"name":"x.test","type":"MX"}""")
        assertThat(mapper.readTree(rows[2].responseBody)["result"].asText()).isEqualTo("NONE")
        val dkim = rows.last().responseBody
        assertThat(dkim).doesNotContain(key).contains("p=[key, ${key.length} characters]")

        val stored = repo.find(t, j)!!
        assertThat(listOf(stored.mx, stored.spf, stored.dmarc, stored.dkim)).containsExactly(MxStatus.GOOGLE, SpfStatus.GOOGLE, DmarcStatus.NONE, DkimStatus.FOUND)
        assertThat(stored.fetched).isTrue()
        assertThat(stored.details["gaps"]).isEqualTo(listOf("DMARC_NONE"))
        assertThat(jdbc.sql("select details::text from mail_dns_scan where scan_job_id = ?").param(j).query(String::class.java).single()).doesNotContain(key)
    }

    @Test
    fun `once the budget is spent the remaining queries are unknown, never asked and never missing`() {
        val clock = SteppingClock(Instant.parse("2026-11-20T08:00:00Z"), Duration.ofSeconds(6))
        val resolver = Resolver(clock, answers("x.test"))
        val (t, j) = run("x.test", resolver, clock)

        // 0 s, 6 s and 12 s start; at 18 s the 15-second budget is gone.
        assertThat(resolver.asked).containsExactly("MX x.test", "TXT x.test", "TXT _dmarc.x.test")
        assertThat(evidence.all(t, j)).hasSize(3)
        val stored = repo.find(t, j)!!
        assertThat(stored.dmarc).isEqualTo(DmarcStatus.NONE)
        assertThat(stored.dkim).isEqualTo(DkimStatus.UNKNOWN)
    }

    @Test
    fun `a budget spent before DMARC is answered leaves DMARC unknown, no gap claimed from it`() {
        val clock = SteppingClock(Instant.parse("2026-11-20T08:00:00Z"), Duration.ofSeconds(8))
        val (t, j) = run("y.test", Resolver(clock, answers("y.test")), clock)
        val stored = repo.find(t, j)!!
        assertThat(stored.dmarc).isEqualTo(DmarcStatus.UNKNOWN)
        assertThat(stored.details["gaps"]).isEqualTo(emptyList<String>())
    }

    @Test
    fun `an internationalised domain is asked in its ASCII form, and one IDN refuses is not checked`() {
        val resolver = Resolver(null, answers("xn--bcher-kva.test"))
        val (t, j) = run("Bücher.test", resolver, Clock.systemUTC())
        assertThat(resolver.asked.first()).isEqualTo("MX xn--bcher-kva.test")
        assertThat(repo.find(t, j)!!.domain).isEqualTo("xn--bcher-kva.test")

        val nothing = Resolver(null) { _, _ -> error("must not be asked") }
        val (t2, j2) = run("bad_label.${"a".repeat(70)}.test", nothing, Clock.systemUTC())
        assertThat(nothing.asked).isEmpty()
        val stored = repo.find(t2, j2)!!
        assertThat(stored.fetched).isFalse()
        assertThat(stored.unavailableReason).isEqualTo("NOT_CHECKED")
        assertThat(stored.mx).isNull()
    }
}
