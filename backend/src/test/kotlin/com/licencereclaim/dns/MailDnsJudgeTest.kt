package com.licencereclaim.dns

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Spec 2026-11-20 §3.2, table by table: every status, and an unknown answer never a gap. */
class MailDnsJudgeTest {
    private val domain = "x.test"
    private val nx = DnsAnswer.None("NXDOMAIN")
    private val servfail = DnsAnswer.Unknown("SERVFAIL")
    private fun records(vararg data: String) = DnsAnswer.Records("NOERROR", data.toList())

    /** Answers from [given]; anything else is NXDOMAIN. Records every name asked, in order. */
    private class Answers(private val given: Map<Pair<String, DnsType>, DnsAnswer>) : (String, DnsType) -> DnsAnswer {
        val asked = mutableListOf<Pair<String, DnsType>>()
        override fun invoke(name: String, type: DnsType): DnsAnswer = (given[name to type] ?: DnsAnswer.None("NXDOMAIN")).also { asked += name to type }
    }

    private val clean = mapOf(
        (domain to DnsType.MX) to records("1 smtp.google.com."),
        (domain to DnsType.TXT) to records("google-site-verification=abc", "v=spf1 include:_spf.google.com ~all"),
        ("_dmarc.$domain" to DnsType.TXT) to records("v=DMARC1; p=none; rua=mailto:dmarc@x.test"),
        ("google._domainkey.$domain" to DnsType.TXT) to records("v=DKIM1; k=rsa; p=MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA"),
    )

    private fun judge(overrides: Map<Pair<String, DnsType>, DnsAnswer>, d: String = domain) = MailDnsJudge.judge(d, Answers(clean + overrides))

    @Test
    fun `a Google set-up with DMARC monitoring is clean, every check known, and asked in order`() {
        val answers = Answers(clean)
        val r = MailDnsJudge.judge(domain, answers)

        assertThat(listOf(r.mx, r.spf, r.dmarc, r.dkim)).containsExactly(MxStatus.GOOGLE, SpfStatus.GOOGLE, DmarcStatus.MONITOR, DkimStatus.FOUND)
        assertThat(r.dmarcPolicy).isEqualTo("none")
        assertThat(r.dmarcFoundAt).isEqualTo(domain)
        assertThat(r.gaps).isEmpty()
        assertThat(r.allGapChecksKnown).isTrue()
        assertThat(answers.asked).containsExactly(
            domain to DnsType.MX, domain to DnsType.TXT, "_dmarc.$domain" to DnsType.TXT, "google._domainkey.$domain" to DnsType.TXT,
        )
        assertThat(r.details["mx"]).isEqualTo(listOf("smtp.google.com"))
        assertThat(r.details["spf"]).isEqualTo(listOf("v=spf1 include:_spf.google.com ~all"))
        assertThat(r.details.toString()).doesNotContain("MIIB")
    }

    @Test
    fun `MX statuses`() {
        fun mx(answer: DnsAnswer) = judge(mapOf((domain to DnsType.MX) to answer)).mx
        assertThat(mx(records("10 ASPMX.L.GOOGLE.COM."))).isEqualTo(MxStatus.GOOGLE)
        assertThat(mx(records("10 mx.filter.example.", "20 alt3.aspmx.l.google.com"))).isEqualTo(MxStatus.GOOGLE)
        assertThat(mx(records("5 aspmx4.googlemail.com."))).isEqualTo(MxStatus.GOOGLE)
        assertThat(mx(records("10 mx1.filter.example.", "20 mx2.filter.example."))).isEqualTo(MxStatus.OTHER)
        assertThat(mx(records("10 aspmx.l.google.com.evil.example."))).isEqualTo(MxStatus.OTHER)
        assertThat(mx(records("0 ."))).isEqualTo(MxStatus.NULL_MX)
        assertThat(mx(nx)).isEqualTo(MxStatus.NONE)
        assertThat(mx(DnsAnswer.None("NOERROR"))).isEqualTo(MxStatus.NONE)
        assertThat(mx(servfail)).isEqualTo(MxStatus.UNKNOWN)
        assertThat(judge(mapOf((domain to DnsType.MX) to nx)).gaps).containsExactly(MailDnsGap.MX_NONE)
        assertThat(judge(mapOf((domain to DnsType.MX) to records("0 ."))).gaps).isEmpty()
        val many = judge(mapOf((domain to DnsType.MX) to records(*(1..12).map { "$it mx$it.example." }.toTypedArray())))
        assertThat(many.details["mx"] as List<*>).hasSize(10)
    }

    @Test
    fun `SPF statuses`() {
        fun spf(vararg txt: String) = judge(mapOf((domain to DnsType.TXT) to records(*txt))).let { it.spf to it.gaps }
        assertThat(spf("V=SPF1 include:_spf.google.com -all")).isEqualTo(SpfStatus.GOOGLE to emptyList<MailDnsGap>())
        assertThat(spf("v=spf1 redirect=_spf.google.com").first).isEqualTo(SpfStatus.GOOGLE)
        assertThat(spf("v=spf1 +include:_spf.google.com ~all").first).isEqualTo(SpfStatus.GOOGLE)
        assertThat(spf("v=spf1 include:spf.protection.outlook.com -all").first).isEqualTo(SpfStatus.NOT_DIRECT)
        assertThat(spf("v=spf1 ~all").first).isEqualTo(SpfStatus.NOT_DIRECT)
        assertThat(spf("v=spf1 ?all").first).isEqualTo(SpfStatus.NOT_DIRECT)
        assertThat(spf("v=spf1 include:_spf.google.com +all")).isEqualTo(SpfStatus.PASS_ALL to listOf(MailDnsGap.SPF_PASS_ALL))
        assertThat(spf("v=spf1 all").first).isEqualTo(SpfStatus.PASS_ALL)
        assertThat(spf("v=spf1 include:_spf.google.com ~all", "v=spf1 -all")).isEqualTo(SpfStatus.MULTIPLE to listOf(MailDnsGap.SPF_MULTIPLE))
        assertThat(judge(mapOf((domain to DnsType.TXT) to records("v=spf1 a", "v=spf1 mx"))).details["spfCount"]).isEqualTo(2)
        // Not SPF: "v=spf1" must end there or be followed by a space.
        assertThat(spf("v=spf10 include:_spf.google.com", "google-site-verification=x")).isEqualTo(SpfStatus.NONE to listOf(MailDnsGap.SPF_NONE))
        assertThat(judge(mapOf((domain to DnsType.TXT) to nx)).spf).isEqualTo(SpfStatus.NONE)
        assertThat(judge(mapOf((domain to DnsType.TXT) to servfail)).let { it.spf to it.gaps }).isEqualTo(SpfStatus.UNKNOWN to emptyList<MailDnsGap>())
    }

    @Test
    fun `DMARC walks up to the first record, stopping while two labels remain`() {
        val sub = "mail.x.test"
        val answers = Answers(mapOf(("_dmarc.x.test" to DnsType.TXT) to records("v=DMARC1; p=reject")))
        val r = MailDnsJudge.judge(sub, answers)
        assertThat(r.dmarc).isEqualTo(DmarcStatus.ENFORCED)
        assertThat(r.dmarcPolicy).isEqualTo("reject")
        assertThat(r.dmarcFoundAt).isEqualTo("x.test")
        assertThat(answers.asked.filter { it.first.startsWith("_dmarc.") }.map { it.first }).containsExactly("_dmarc.mail.x.test", "_dmarc.x.test")

        val none = Answers(emptyMap())
        assertThat(MailDnsJudge.judge("a.b.x.test", none).let { it.dmarc to it.gaps.contains(MailDnsGap.DMARC_NONE) }).isEqualTo(DmarcStatus.NONE to true)
        assertThat(none.asked.filter { it.first.startsWith("_dmarc.") }.map { it.first }).containsExactly("_dmarc.a.b.x.test", "_dmarc.b.x.test", "_dmarc.x.test")
    }

    @Test
    fun `a DMARC record found at a parent applies its subdomain policy, sp, and p only when sp is absent`() {
        fun atParent(txt: String) = MailDnsJudge.judge("mail.x.test", Answers(mapOf(("_dmarc.x.test" to DnsType.TXT) to records(txt))))
            .let { Triple(it.dmarc, it.dmarcPolicy, it.gaps.filter { g -> g.name.startsWith("DMARC") }) }
        assertThat(atParent("v=DMARC1; p=reject; sp=none")).isEqualTo(Triple(DmarcStatus.MONITOR, "none", emptyList<MailDnsGap>()))
        assertThat(atParent("v=DMARC1; p=none; sp=quarantine")).isEqualTo(Triple(DmarcStatus.ENFORCED, "quarantine", emptyList<MailDnsGap>()))
        assertThat(atParent("v=DMARC1; p=reject")).isEqualTo(Triple(DmarcStatus.ENFORCED, "reject", emptyList<MailDnsGap>()))
        assertThat(atParent("v=DMARC1; p=reject; sp=bogus").first).describedAs("an sp that is no policy").isEqualTo(DmarcStatus.INVALID)
        assertThat(atParent("v=DMARC1; sp=reject").first).describedAs("a record with no p is invalid wherever it is").isEqualTo(DmarcStatus.INVALID)
        // At the domain itself sp is not its policy.
        assertThat(judge(mapOf(("_dmarc.$domain" to DnsType.TXT) to records("v=DMARC1; p=reject; sp=none"))).let { it.dmarc to it.dmarcPolicy })
            .isEqualTo(DmarcStatus.ENFORCED to "reject")
    }

    @Test
    fun `a SERVFAIL before any DMARC record is unknown, never none, and the parent is not taken for it`() {
        val answers = Answers(mapOf(
            ("_dmarc.mail.x.test" to DnsType.TXT) to servfail,
            ("_dmarc.x.test" to DnsType.TXT) to records("v=DMARC1; p=reject"),
        ))
        val r = MailDnsJudge.judge("mail.x.test", answers)
        assertThat(r.dmarc).isEqualTo(DmarcStatus.UNKNOWN)
        assertThat(r.gaps).doesNotContain(MailDnsGap.DMARC_NONE, MailDnsGap.DMARC_MULTIPLE, MailDnsGap.DMARC_INVALID)
        assertThat(r.allGapChecksKnown).isFalse()
        assertThat(answers.asked.map { it.first }).doesNotContain("_dmarc.x.test")
    }

    @Test
    fun `DMARC statuses`() {
        fun dmarc(vararg txt: String) = judge(mapOf(("_dmarc.$domain" to DnsType.TXT) to records(*txt))).let { Triple(it.dmarc, it.dmarcPolicy, it.gaps) }
        assertThat(dmarc("v=DMARC1; p=quarantine; pct=100")).isEqualTo(Triple(DmarcStatus.ENFORCED, "quarantine", emptyList<MailDnsGap>()))
        assertThat(dmarc("V=DMARC1;P=None").first).isEqualTo(DmarcStatus.MONITOR)
        assertThat(dmarc("v=DMARC1; rua=mailto:x@x.test")).isEqualTo(Triple(DmarcStatus.INVALID, null, listOf(MailDnsGap.DMARC_INVALID)))
        assertThat(dmarc("v=DMARC1; p=bogus").first).isEqualTo(DmarcStatus.INVALID)
        assertThat(dmarc("v=DMARC1; p=none", "v=DMARC1; p=reject")).isEqualTo(Triple(DmarcStatus.MULTIPLE, null, listOf(MailDnsGap.DMARC_MULTIPLE)))
        // A TXT record that is not DMARC at _dmarc is no record: the walk goes on (here to nothing).
        assertThat(dmarc("some-verification=1").first).isEqualTo(DmarcStatus.NONE)
    }

    @Test
    fun `DKIM statuses, none of them a gap`() {
        fun dkim(answer: DnsAnswer) = judge(mapOf(("google._domainkey.$domain" to DnsType.TXT) to answer)).let { it.dkim to it.gaps }
        assertThat(dkim(records("v=DKIM1; k=rsa; p="))).isEqualTo(DkimStatus.EMPTY_KEY to emptyList<MailDnsGap>())
        assertThat(dkim(records("v=DKIM1; k=rsa; p=MIIB AAAA"))).isEqualTo(DkimStatus.FOUND to emptyList<MailDnsGap>())
        assertThat(dkim(records("v=DKIM1; k=rsa"))).isEqualTo(DkimStatus.NOT_AT_DEFAULT to emptyList<MailDnsGap>())
        assertThat(dkim(nx)).isEqualTo(DkimStatus.NOT_AT_DEFAULT to emptyList<MailDnsGap>())
        assertThat(dkim(servfail)).isEqualTo(DkimStatus.UNKNOWN to emptyList<MailDnsGap>())
        assertThat(judge(mapOf(("google._domainkey.$domain" to DnsType.TXT) to servfail)).allGapChecksKnown).isTrue()
    }

    @Test
    fun `the gaps come in the review's order, and unknown answers make none`() {
        val r = MailDnsJudge.judge(domain, Answers(mapOf((domain to DnsType.TXT) to records("v=spf1 +all"))))
        assertThat(r.gaps).containsExactly(MailDnsGap.MX_NONE, MailDnsGap.SPF_PASS_ALL, MailDnsGap.DMARC_NONE)

        val unknown = MailDnsJudge.judge(domain) { _, _ -> DnsAnswer.Unknown("TIMEOUT") }
        assertThat(listOf(unknown.mx, unknown.spf, unknown.dmarc, unknown.dkim)).containsExactly(MxStatus.UNKNOWN, SpfStatus.UNKNOWN, DmarcStatus.UNKNOWN, DkimStatus.UNKNOWN)
        assertThat(unknown.gaps).isEmpty()
        assertThat(unknown.allGapChecksKnown).isFalse()
    }
}
