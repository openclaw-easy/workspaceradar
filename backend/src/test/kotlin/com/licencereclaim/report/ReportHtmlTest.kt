package com.licencereclaim.report

import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.history.BankedSavings
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsLabels
import com.licencereclaim.savings.SavingsSummary
import com.licencereclaim.savings.UnassignedLine
import com.licencereclaim.savings.UnassignedRealisation
import com.licencereclaim.savings.UnassignedSeats
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

class ReportHtmlTest {

    private fun eur(minor: Long) = Money(minor, Currency.EUR)

    private fun seat(
        email: String,
        cost: Long?,
        provenance: PriceProvenance? = cost?.let { PriceProvenance.LIST_PRICE_ESTIMATE },
        suspended: Boolean = false,
        daysInactive: Int? = 120,
        neverUsed: Boolean = false,
        unpriced: Int = 0,
        orgUnit: String = "/Sales",
    ) = ReportSeat(
        primaryEmail = email, orgUnitPath = orgUnit, suspended = suspended, daysInactive = daysInactive,
        neverUsed = neverUsed, licenceNames = listOf("Business Standard"), monthlyCost = cost?.let(::eur),
        provenance = provenance, unpricedSkuCount = unpriced,
    )

    private fun summary(
        planType: PlanType = PlanType.FLEXIBLE,
        renewalDate: LocalDate? = null,
        byProvenance: Map<PriceProvenance, Money> = mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to eur(418_000)),
        suspended: Int = 0,
        unknown: Int = 0,
        unpriced: Int = 0,
    ) = SavingsSummary(
        currency = Currency.EUR,
        realisableNow = if (planType == PlanType.ANNUAL_COMMITMENT) null else eur(418_000),
        realisableAtRenewal = if (planType == PlanType.FLEXIBLE) null else eur(418_000),
        renewalDate = renewalDate,
        planType = planType,
        dormantSeatCount = 3,
        unpricedDormantSeatCount = unpriced,
        suspendedDormantSeatCount = suspended,
        unknownSeatCount = unknown,
        activeSeatCount = 9,
        byProvenance = byProvenance,
    )

    private fun facts(
        summary: SavingsSummary = summary(),
        seats: List<ReportSeat> = listOf(seat("a@example.test", 1360)),
        status: ScanStatus = ScanStatus.COMPLETE,
        degraded: Int = 0,
        lastLoginMisleading: Int = 0,
        domain: String = "example.test",
        committed: Money? = eur(1_632_000),
        unpricedSeats: Int = 0,
        banked: BankedSavings? = null,
        unassigned: UnassignedSeats? = null,
        editionFit: com.licencereclaim.savings.EditionFit? = null,
        sharedMailboxes: com.licencereclaim.savings.SharedMailboxes? = null,
    ) = ReportFacts(
        primaryDomain = domain,
        generatedOn = LocalDate.of(2026, 9, 28),
        jobId = UUID.fromString("00000000-0000-0000-0000-000000000042"),
        status = status,
        snapshotDate = LocalDate.of(2026, 9, 25),
        pricedAt = Instant.parse("2026-09-26T08:00:00Z"),
        thresholdDays = 60,
        committedMonthly = committed,
        unpricedSeatCount = unpricedSeats,
        summary = summary,
        degradedVerdictCount = degraded,
        lastLoginMisleadingCount = lastLoginMisleading,
        seats = seats,
        banked = banked,
        bankedSince = LocalDate.of(2026, 8, 1),
        unassigned = unassigned,
        editionFit = editionFit,
        sharedMailboxes = sharedMailboxes,
    )

    private fun banked(
        realisation: BankedRealisation = BankedRealisation.NOW,
        count: Int = 2,
        unpriced: Int = 0,
        monthly: Long? = 2_720,
        accrued: Long? = 5_440,
        from: LocalDate? = LocalDate.of(2026, 8, 1),
        next: LocalDate? = null,
    ) = BankedSavings(
        realisation = realisation, count = count, unpricedCount = unpriced, monthlyMinor = monthly,
        monthlyByProvenance = emptyMap(), accruedMinor = accrued, countingFrom = from, nextEffectiveOn = next,
    )

    @Test
    fun `the report carries the WorkspaceRadar mark, inlined so the PDF needs no outside file`() {
        val html = render(facts())
        assertThat(html).contains("<img src=\"data:image/png;base64,")
        assertThat(text(html)).contains("WorkspaceRadar Licence savings report")
    }

    @Test
    fun `no released licence means no saved-so-far line`() {
        assertThat(text(render(facts()))).doesNotContain("Saved since")
        assertThat(text(render(facts(banked = banked(count = 0, monthly = null, accrued = null, from = null)))))
            .doesNotContain("Saved since")
    }

    @Test
    fun `a flexible plan's releases read as saved, with the estimate so far`() {
        val t = text(render(facts(banked = banked())))
        assertThat(t).contains("Saved since 1 August 2026: 2 licences released, worth 27.20 EUR a month; about 54.40 EUR so far (estimated by day).")
    }

    @Test
    fun `an annual plan's releases wait for the renewal`() {
        val t = text(render(facts(banked = banked(BankedRealisation.AT_RENEWAL, accrued = 0, from = null, next = LocalDate.of(2027, 3, 1)))))
        assertThat(t).contains("worth 27.20 EUR a month from your renewal on 1 March 2027, if you renew for fewer licences")
        assertThat(t).doesNotContain("so far")
    }

    @Test
    fun `an undeclared plan claims nothing saved yet`() {
        val t = text(render(facts(banked = banked(BankedRealisation.DEPENDS_ON_PLAN, accrued = null, from = null))))
        assertThat(t).contains("worth 27.20 EUR a month once your plan lets the seats go")
        assertThat(t).doesNotContain("so far")
    }

    @Test
    fun `releases that could not be priced are named, not valued`() {
        val t = text(render(facts(banked = banked(count = 1, unpriced = 1, monthly = null, accrued = null, from = null))))
        assertThat(t).contains("Saved since 1 August 2026: 1 licence released; we could not price it.")
    }

    private fun unassigned(
        realisation: UnassignedRealisation = UnassignedRealisation.AT_RENEWAL,
        seats: Int = 4,
        monthly: Long? = 5_440,
    ) = UnassignedSeats(
        realisation = realisation,
        lines = listOf(UnassignedLine("std", "Google Workspace Business Standard", 30, 30 - seats, seats, monthly, PriceProvenance.LIST_PRICE_ESTIMATE, false)),
        unassignedSeats = seats, monthlyMinor = monthly, unpricedSkuCount = 0,
        byProvenance = monthly?.let { mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to it) } ?: emptyMap(),
    )

    @Test
    fun `paid but unassigned seats on an annual plan read as money to drop at renewal`() {
        val t = text(render(facts(summary(PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2027, 3, 31)), unassigned = unassigned())))
        assertThat(t).contains("Paid but unassigned: 4 seats you pay for are assigned to no one, worth 54.40 EUR a month if you drop them at your renewal on 31 March 2027.")
    }

    @Test
    fun `one unassigned seat at renewal is it, not them`() {
        val t = text(render(facts(summary(PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2027, 3, 31)), unassigned = unassigned(seats = 1, monthly = 1360))))
        assertThat(t).contains("if you drop it at your renewal on 31 March 2027.")
    }

    /** Both feature lines print the renewal date; a date already passed is called out, as the savings row does. */
    @Test
    fun `the edition and unassigned lines call out a renewal date that has passed`() {
        val passed = summary(PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2026, 1, 31))
        val t = text(render(facts(passed, unassigned = unassigned(), editionFit = editionFit())))
        assertThat(t).doesNotContain("at your renewal on 31 January 2026")
        assertThat(t).contains("if you drop them at your renewal (the date you gave, 31 January 2026, has passed")
        assertThat(t).contains("a month at your renewal (the date you gave, 31 January 2026, has passed")
    }

    @Test
    fun `on a flexible plan unassigned seats are said to cost nothing`() {
        val t = text(render(facts(unassigned = unassigned(UnassignedRealisation.NOT_BILLED, monthly = null))))
        assertThat(t).contains("Paid but unassigned: 4 seats are assigned to no one. On the Flexible plan Google bills per user, so they cost nothing.")
    }

    private fun editionFit(state: com.licencereclaim.savings.EditionFitState = com.licencereclaim.savings.EditionFitState.RECOMMENDED) =
        com.licencereclaim.savings.EditionFit(
            state = state, reason = null, current = com.licencereclaim.savings.BusinessEdition.STANDARD,
            target = com.licencereclaim.savings.BusinessEdition.STARTER, seats = 40, usedMb = 163_840, targetPoolMb = 1_228_800,
            vaultUsed = false, monthlySavingMinor = 27_200, provenance = PriceProvenance.LIST_PRICE_ESTIMATE,
            realisation = com.licencereclaim.history.BankedRealisation.AT_RENEWAL,
            caveats = listOf(com.licencereclaim.savings.EditionCaveat.NO_MEET_RECORDING, com.licencereclaim.savings.EditionCaveat.MEETINGS_OVER_100),
        )

    @Test
    fun `a recommended edition change is one sentence with its saving, renewal and what to check`() {
        val t = text(render(facts(summary(PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2027, 3, 31)), editionFit = editionFit())))
        assertThat(t).contains(
            "Edition: all 40 seats are on Business Standard, and the domain's storage fits Business Starter. " +
                "Moving the whole domain would save 272.00 EUR a month at your renewal on 31 March 2027, if you choose that edition when you renew. " +
                "Check first that nobody records Meet calls or runs meetings of more than 100 people.",
        )
    }

    @Test
    fun `an edition saving over fewer seats than the domain holds says it leaves out the seats counted above`() {
        val f = editionFit().copy(keptSeats = 34, monthlySavingMinor = 23_120, realisation = com.licencereclaim.history.BankedRealisation.NOW)
        val t = text(render(facts(summary(PlanType.FLEXIBLE), editionFit = f)))
        assertThat(t).contains(
            "Edition: all 40 seats are on Business Standard, and the domain's storage fits Business Starter. " +
                "Moving the whole domain would save 231.20 EUR a month. " +
                "That is over the 34 seats left once the 6 counted above are released, so it adds to those figures without counting a seat twice. " +
                "Check first",
        )
    }

    @Test
    fun `a shared inbox's saving at renewal carries the condition, on a declared annual plan and on no declared plan`() {
        val seat = com.licencereclaim.savings.MailboxSeat(
            UUID.randomUUID(), "info@example.test", com.licencereclaim.dormancy.DormancyState.ACTIVE, false,
            emptySet(), emptySet(), 1360, PriceProvenance.LIST_PRICE_ESTIMATE,
        )
        fun line(r: com.licencereclaim.history.BankedRealisation) = text(render(facts(
            sharedMailboxes = com.licencereclaim.savings.SharedMailboxes(listOf(seat), 1360, 0, mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to 1360L), r),
        )))
        assertThat(line(com.licencereclaim.history.BankedRealisation.AT_RENEWAL)).contains("would save 13.60 EUR a month from your renewal, if you renew for fewer licences. Check who reads it first.")
        assertThat(line(com.licencereclaim.history.BankedRealisation.DEPENDS_ON_PLAN)).contains("would save 13.60 EUR a month (on an annual plan, from renewal, if you renew for fewer licences). Check who reads it first.")
    }

    @Test
    fun `a shared role inbox is named with its saving and what to check`() {
        val seat = com.licencereclaim.savings.MailboxSeat(
            UUID.randomUUID(), "info@example.test", com.licencereclaim.dormancy.DormancyState.ACTIVE, false,
            emptySet(), emptySet(), 1360, PriceProvenance.LIST_PRICE_ESTIMATE,
        )
        val m = com.licencereclaim.savings.SharedMailboxes(listOf(seat), 1360, 0, mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to 1360L), com.licencereclaim.history.BankedRealisation.NOW)
        val t = text(render(facts(sharedMailboxes = m)))
        assertThat(t).contains(
            "Shared mailboxes: 1 active seat looks like a shared role inbox (info@example.test): it receives mail but nobody creates files or chats from it. " +
                "Turning it into a free Google Group with a Collaborative Inbox, or an alias on someone's account, would save 13.60 EUR a month. Check who reads it first.",
        )
        assertThat(text(render(facts(sharedMailboxes = m.copy(candidates = emptyList(), monthlyMinor = null))))).doesNotContain("Shared mailboxes")
    }

    @Test
    fun `an edition that fits is not mentioned`() {
        assertThat(text(render(facts(editionFit = editionFit(com.licencereclaim.savings.EditionFitState.FITS_CURRENT))))).doesNotContain("Edition:")
    }

    @Test
    fun `no unassigned seats means no line`() {
        assertThat(text(render(facts(unassigned = unassigned(seats = 0, monthly = null))))).doesNotContain("Paid but unassigned")
        assertThat(text(render(facts()))).doesNotContain("Paid but unassigned")
    }

    /** The report must be well-formed XHTML: openhtmltopdf refuses anything else. */
    private fun render(facts: ReportFacts): String {
        val html = ReportHtml.render(facts)
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(html.byteInputStream())
        return html
    }

    /** Text without the stylesheet, tags or entities, whitespace collapsed -- what a reader sees, near enough. */
    private fun text(html: String) = html
        .replace(Regex("<style>.*?</style>", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .replace(Regex("\\s+"), " ")

    @Test
    fun `a flexible plan shows only the this-month figure`() {
        val t = text(render(facts(summary(PlanType.FLEXIBLE))))
        assertThat(t).contains("Releasable this month").doesNotContain("Releasable at renewal")
        assertThat(t).doesNotContain("if you're on the Flexible plan")
    }

    @Test
    fun `an annual plan shows only the at-renewal figure, with its date`() {
        val t = text(render(facts(summary(PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2027, 3, 31)))))
        assertThat(t).contains("Releasable at renewal (31 March 2027), if you renew for fewer licences").doesNotContain("Releasable this month")
    }

    @Test
    fun `an unknown plan shows both figures, the this-month one qualified`() {
        val t = text(render(facts(summary(PlanType.UNKNOWN))))
        assertThat(t).contains("Releasable this month, if you're on the Flexible plan")
        assertThat(t).contains("Releasable at renewal (renewal date unknown), if you renew for fewer licences")
    }

    @Test
    fun `a renewal date in the past is called out rather than shown as upcoming`() {
        val t = text(render(facts(summary(PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2026, 1, 31)))))
        assertThat(t).contains("the date you gave, 31 January 2026, has passed")
    }

    @Test
    fun `money is grouped with two decimals and the currency is stated`() {
        val t = text(render(facts()))
        assertThat(t).contains("4,180.00").contains("16,320.00").contains("EUR")
    }

    @Test
    fun `list-price figures are marked and the mark is explained`() {
        val t = text(render(facts()))
        assertThat(t).contains("4,180.00*")
        assertThat(t).contains("* Estimated, in whole or in part, from Google's published list price")
        // The fixture is FLEXIBLE: priced at, and told it is priced at, the Flexible list price.
        assertThat(t).contains(SavingsLabels.listPriceNote(PlanType.FLEXIBLE))
    }

    @Test
    fun `the list-price note follows the declared plan`() {
        val annual = text(render(facts(summary(PlanType.ANNUAL_COMMITMENT))))
        assertThat(annual).contains(SavingsLabels.listPriceNote(PlanType.ANNUAL_COMMITMENT)).doesNotContain("overstate")
        val unknown = text(render(facts(summary(PlanType.UNKNOWN))))
        assertThat(unknown).contains(SavingsLabels.listPriceNote(PlanType.UNKNOWN))
    }

    @Test
    fun `declared-only figures carry no estimate mark and no footnote`() {
        val declared = summary(byProvenance = mapOf(PriceProvenance.ADMIN_DECLARED to eur(418_000)))
        val t = text(render(facts(declared, seats = listOf(seat("a@example.test", 1360, PriceProvenance.ADMIN_DECLARED)))))
        assertThat(t).doesNotContain("*").contains("from rates you declared")
    }

    /** An all-Enterprise domain: no figure, never a 0.00; and a partial total says what it leaves out. */
    @Test
    fun `monthly spend is a dash when nothing could be priced, and names the seats it leaves out`() {
        val none = text(render(facts(committed = null, unpricedSeats = 12)))
        assertThat(none).contains("Monthly licence spend —").doesNotContain("Monthly licence spend 0.00")
        assertThat(none).contains("not including 12 seats with a licence we could not price")

        assertThat(text(render(facts(unpricedSeats = 1)))).contains("not including 1 seat with a licence we could not price")
        assertThat(text(render(facts()))).doesNotContain("with a licence we could not price")
    }

    @Test
    fun `the qualifying notes appear only when their counts are non-zero`() {
        val quiet = text(render(facts()))
        assertThat(quiet).doesNotContain("suspended seat").doesNotContain("could not judge")
            .doesNotContain("could not fully price").doesNotContain("signed in recently")
            .doesNotContain("incomplete evidence")

        val loud = text(
            render(
                facts(
                    summary(suspended = 1, unknown = 2, unpriced = 3),
                    status = ScanStatus.PARTIAL, degraded = 4, lastLoginMisleading = 5,
                ),
            ),
        )
        assertThat(loud).contains("1 of these is a suspended seat, which can still hold a licence")
        assertThat(loud).contains("2 seats we could not judge, counted as neither dormant nor active")
        assertThat(loud).contains("3 seats we could not fully price")
        assertThat(loud).contains("5 seats are in use but have not signed in recently")
        assertThat(loud).contains("4 seats are judged on incomplete evidence")
    }

    /** Live scan, 2026-10-13: partial reports, but the domain's one seat was seen active anyway. */
    @Test
    fun `a partial scan whose verdicts all stood says so, rather than counting 0 seats`() {
        val t = text(render(facts(status = ScanStatus.PARTIAL, degraded = 0)))
        assertThat(t).contains("Some usage reports were missing or incomplete, but no seat's verdict depended on them.")
        assertThat(t).doesNotContain("0 seats are judged")
    }

    @Test
    fun `the method and the no-changes statement are always stated`() {
        val t = text(render(facts()))
        assertThat(t).contains("no activity for 60 days")
        assertThat(t).contains("Google's usage report has no Calendar or Meet activity")
        assertThat(t).contains("This report changed nothing")
    }

    @Test
    fun `seats are listed in the order given, with never-used, suspended and partial pricing spelled out`() {
        val seats = listOf(
            seat("big@example.test", 2110),
            seat("never@example.test", 1360, neverUsed = true, daysInactive = null),
            seat("susp@example.test", 680, suspended = true, unpriced = 1),
            seat("none@example.test", null, provenance = PriceProvenance.UNPRICED, unpriced = 1),
            seat("quiet@example.test", null, provenance = PriceProvenance.UNPRICED, daysInactive = null),
        )
        val t = text(render(facts(seats = seats)))
        assertThat(t.indexOf("big@example.test")).isLessThan(t.indexOf("never@example.test"))
        assertThat(t.indexOf("never@example.test")).isLessThan(t.indexOf("susp@example.test"))
        assertThat(t).contains("never used").contains("none recorded")
        assertThat(t).contains("susp@example.test (suspended)")
        assertThat(t).contains("list price*, 1 licence not priced")
        assertThat(t).contains("not priced")
    }

    @Test
    fun `tenant-supplied text is escaped, so the document stays well-formed`() {
        val html = render(facts(seats = listOf(seat("o'brien@example.test", 680, orgUnit = "/R&D <lab>")), domain = "a&b.test"))
        assertThat(html).contains("/R&amp;D &lt;lab&gt;").contains("a&amp;b.test")
    }

    @Test
    fun `with no dormant seats the table is replaced by a sentence`() {
        val t = text(render(facts(seats = emptyList())))
        assertThat(t).contains("No seat was dormant in this scan.")
    }

    @Test
    fun `the footer identifies the scan on every page`() {
        val html = render(facts(status = ScanStatus.PARTIAL))
        assertThat(html).contains("00000000-0000-0000-0000-000000000042").contains("PARTIAL").contains("25 September 2026")
        assertThat(html).contains("counter(page)").contains("counter(pages)")
    }
}
