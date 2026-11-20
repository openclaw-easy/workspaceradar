package e2e

import com.licencereclaim.dns.DnsAnswer
import com.licencereclaim.dns.DnsType
import com.licencereclaim.dns.MailDnsResolver
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Spec 2026-11-20 §3.1, §10: public DNS for the fixture domain, in place of `DnsJavaResolver`. dnsjava sends UDP straight to the
 * system resolver's address, which the JVM-wide [LocalhostOnlyResolverProvider] would never see, so the real resolver must not
 * run here at all: `E2eServer` refuses to start unless `MailDnsStage` holds this one.
 *
 * [fixture] is the stub's current DNS scenario, so `POST /__stub/scenario/dns-clean` and `dns-unknown` move it with the rest of
 * the fixture, and `reset` puts it back. A name outside the fixture is answered [DnsAnswer.Unknown] (never "missing") and
 * listed in [unrecognised], which `/__e2e/status` shows: it must stay empty, as the stub's own list.
 */
class FixtureDnsResolver(private val fixture: () -> DnsFixture) : MailDnsResolver {
    val queries = CopyOnWriteArrayList<String>()
    val unrecognised = CopyOnWriteArrayList<String>()

    override fun query(name: String, type: DnsType): DnsAnswer {
        val asked = "${type.name} ${name.trimEnd('.').lowercase()}"
        queries += asked
        val scenario = fixture()
        if (scenario == DnsFixture.UNKNOWN) return DnsAnswer.Unknown("SERVFAIL")
        return when (asked) {
            "MX ${StubDomain.DOMAIN}" -> DnsAnswer.Records("NOERROR", listOf("1 smtp.google.com."))
            // A verification record beside SPF, as most domains have: only the `v=spf1` one is SPF.
            "TXT ${StubDomain.DOMAIN}" -> DnsAnswer.Records("NOERROR", listOf("google-site-verification=e2e-fixture-token", SPF))
            "TXT _dmarc.${StubDomain.DOMAIN}" -> if (scenario == DnsFixture.CLEAN) DnsAnswer.Records("NOERROR", listOf(DMARC)) else DnsAnswer.None("NXDOMAIN")
            "TXT google._domainkey.${StubDomain.DOMAIN}" -> if (scenario == DnsFixture.CLEAN) DnsAnswer.Records("NOERROR", listOf(DKIM)) else DnsAnswer.None("NXDOMAIN")
            else -> {
                val line = "${Instant.now()} $asked"
                unrecognised += line
                System.err.println("[e2e-dns] UNRECOGNISED $line")
                DnsAnswer.Unknown("E2E_FIXTURE_UNRECOGNISED")
            }
        }
    }

    companion object {
        /** Google's own advice, verbatim ("Set up SPF"). */
        const val SPF = "v=spf1 include:_spf.google.com ~all"
        /** `p=none`, Google's own starting advice: MONITOR, shown and never a gap. */
        const val DMARC = "v=DMARC1; p=none; rua=mailto:dmarc-reports@e2e.example"
        /** A key under Google's default selector; the evidence keeps its length, never the key (ruling 420). */
        const val DKIM = "v=DKIM1; k=rsa; p=MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAe2eFixtureKeyNotARealOneAtAll0123456789"
    }
}

/**
 * The fixture domain's DNS, as the `dns-clean` and `dns-unknown` scenarios set it. [GAPS] (the start): Google MX, SPF `~all`, no DMARC, no DKIM under
 * `google`, so `MAIL_DNS_GAP` is found with one gap (DMARC). [CLEAN]: DMARC `p=none` and a DKIM key added, every check answered
 * with no gap, so the finding resolves. [UNKNOWN]: every query SERVFAIL, so nothing is claimed and an open finding stays.
 */
enum class DnsFixture { GAPS, CLEAN, UNKNOWN }
