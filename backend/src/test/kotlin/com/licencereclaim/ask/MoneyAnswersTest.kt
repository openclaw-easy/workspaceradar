package com.licencereclaim.ask

import com.licencereclaim.agent.AdminState
import com.licencereclaim.agent.BriefingAmount
import com.licencereclaim.agent.BriefingFactsBuilder
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.ask.AskFixtures.STARTED
import com.licencereclaim.ask.AskFixtures.finding
import com.licencereclaim.ask.AskFixtures.honest
import com.licencereclaim.ask.AskFixtures.proposal
import com.licencereclaim.ask.AskFixtures.row
import com.licencereclaim.ask.AskFixtures.scan
import com.licencereclaim.ask.AskFixtures.seat
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsSummary
import com.licencereclaim.savings.UnassignedLine
import com.licencereclaim.savings.UnassignedRealisation
import com.licencereclaim.savings.UnassignedSeats
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.LocalDate

class MoneyAnswersTest {
    private fun eur(minor: Long) = Money(minor, Currency.EUR)

    private fun summary(
        count: Int = 5, now: Long? = null, atRenewal: Long? = 7200, unpriced: Int = 0, unknown: Int = 0,
        byProvenance: Map<PriceProvenance, Money> = mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to eur(7200)), plan: PlanType = PlanType.UNKNOWN,
    ) = SavingsSummary(
        currency = Currency.EUR, realisableNow = now?.let(::eur), realisableAtRenewal = atRenewal?.let(::eur), renewalDate = null, planType = plan,
        dormantSeatCount = count, unpricedDormantSeatCount = unpriced, suspendedDormantSeatCount = 2, unknownSeatCount = unknown,
        activeSeatCount = 8, byProvenance = byProvenance, licensedDormantSeatCount = count, licensedSuspendedSeatCount = 2,
    )

    private val noProposals = OpenProposals(emptyList(), emptyList())

    // ---- the shared idle rules ----

    @Test
    fun `the idle amount is Home's, counted over licensed dormant seats`() {
        assertThat(BriefingFactsBuilder.idleAmount(summary(count = 4, unpriced = 1))).isEqualTo(BriefingAmount(4, 7200, 1, true))
        assertThat(BriefingFactsBuilder.idleAmount(summary(count = 0)).monthlyMinor).describedAs("no idle seat, no figure").isNull()
        val declared = summary(byProvenance = mapOf(PriceProvenance.ADMIN_DECLARED to eur(7200)))
        assertThat(BriefingFactsBuilder.idleAmount(declared).estimated).isFalse()
    }

    @Test
    fun `the ignored count is Home's - snoozed, ignored, or on a seat left alone, holding a licence`() {
        val snoozed = finding(FindingKind.DORMANT_SEAT, seat(1), state = AdminState.SNOOZED)
        val leftAlone = finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(2))
        val noLicence = finding(FindingKind.DORMANT_SEAT, seat(3), state = AdminState.IGNORED, details = mapOf("skuIds" to emptyList<String>()))
        val open = finding(FindingKind.DORMANT_SEAT, seat(4))
        assertThat(BriefingFactsBuilder.idleIgnored(listOf(snoozed, leftAlone, noLicence, open), setOf(seat(2)), emptySet())).isEqualTo(2)
        assertThat(BriefingFactsBuilder.idleIgnored(listOf(open), emptySet(), setOf(FindingKind.DORMANT_SEAT))).isEqualTo(1)
    }

    // ---- SAVINGS_WHEN ----

    @Test
    fun `idle seats with a figure say what they cost at whose prices, and the plan's timing`() {
        val rows = listOf(
            row(1, "small@example.test", suspended = true, minor = 1440),
            row(2, "dormant1@example.test", days = 120, minor = 1440),
            row(3, "ghost@example.test", days = 900, minor = 1440),
            row(4, "leaver@example.test", suspended = true, minor = 1440),
            row(5, "dormant2@example.test", days = 150, minor = 1440),
            row(6, "nopriced@example.test", minor = null, provenance = null, unpriced = 1),
        )
        val a = honest(MoneyAnswers.savingsWhen(scan(), SavingsInputs(summary(count = 6, unpriced = 1), 0, rows, noProposals)))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("6 idle seats cost 72.00 EUR a month at Google's list prices.")
        assertThat(a.notes).containsExactly(
            "When you save it depends on your plan: from the next billing cycle on Flexible, at renewal on an annual plan. Tell Radar your plan in Settings.",
            "1 of them holds a licence with no known price, so the figure leaves it out.",
        )
        assertThat(a.items.map { it.label }).describedAs("by figure, then address; the unpriced last")
            .containsExactly("dormant1@example.test", "dormant2@example.test", "ghost@example.test", "leaver@example.test", "small@example.test")
        assertThat(a.moreCount).isEqualTo(1)
        assertThat(a.items[0].detail).isEqualTo("14.40 EUR a month · no activity for 120 days")
        assertThat(a.items[3].detail).isEqualTo("14.40 EUR a month · suspended")
        assertThat(a.figures.map { it.line }).containsExactly(
            "6 seats · counted · People, Idle, scan of 19 November 2026",
            "72.00 EUR a month · list price · the idle figure, scan of 19 November 2026",
        )
        assertThat(a.listHref).isEqualTo("/people?filter=IDLE")
        assertThat(a.next.map { it.label }).containsExactly("See the idle seats", "Set your plan")
    }

    @Test
    fun `each plan words when the saving comes`() {
        fun notes(plan: PlanType, renewal: LocalDate?) =
            MoneyAnswers.savingsWhen(scan(planType = plan, renewalDate = renewal), SavingsInputs(summary(plan = plan), 0, emptyList(), noProposals)).notes.first()
        assertThat(notes(PlanType.FLEXIBLE, null)).isEqualTo("On the Flexible plan, releasing them saves that from the next billing cycle.")
        assertThat(notes(PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 31)))
            .isEqualTo("On your annual plan the bill drops only at renewal on 31 March 2027, if you renew for fewer licences.")
        assertThat(notes(PlanType.ANNUAL_COMMITMENT, null))
            .isEqualTo("On your annual plan the bill drops only at renewal, if you renew for fewer licences. Enter your renewal date in Settings to see when.")
        assertThat(notes(PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 1, 31))).describedAs("a renewal date passed is no date").endsWith("to see when.")
        val withDate = MoneyAnswers.savingsWhen(
            scan(planType = PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2027, 3, 31)),
            SavingsInputs(summary(), 0, emptyList(), noProposals),
        )
        assertThat(withDate.next.single { it.label == "See the renewal plan" }.href).isEqualTo("/home#renewal-plan")
        // Ruling 307: a passed renewal date shows no renewal plan (it is READY only with a date to come), so the step is the plan's setting.
        val passed = MoneyAnswers.savingsWhen(
            scan(planType = PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2026, 1, 31)),
            SavingsInputs(summary(), 0, emptyList(), noProposals),
        )
        assertThat(passed.next.map { it.label }).doesNotContain("See the renewal plan")
        assertThat(passed.next.single { it.label == "Set your plan" }.href).isEqualTo("/settings#plan")
        val today = MoneyAnswers.savingsWhen(
            scan(planType = PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2026, 11, 20)),
            SavingsInputs(summary(), 0, emptyList(), noProposals),
        )
        assertThat(today.next.map { it.label }).describedAs("a renewal today is still to come").contains("See the renewal plan")
        assertThat(today.notes.first()).contains("on 20 November 2026")
    }

    @Test
    fun `the idle figure is worded in the summary's own currency`() {
        val usd = summary().copy(currency = Currency.USD, realisableAtRenewal = Money(7200, Currency.USD),
            byProvenance = mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to Money(7200, Currency.USD)))
        val a = MoneyAnswers.savingsWhen(scan(), SavingsInputs(usd, 0, emptyList(), noProposals))
        assertThat(a.sentence).isEqualTo("5 idle seats cost 72.00 USD a month at Google's list prices.")
        assertThat(a.figures.last().currency).isEqualTo(Currency.USD)
    }

    @Test
    fun `declared rates read as yours, and an ignored seat is still in the figure`() {
        val a = MoneyAnswers.savingsWhen(
            scan(), SavingsInputs(summary(count = 1, byProvenance = mapOf(PriceProvenance.ADMIN_DECLARED to eur(7200))), 1, emptyList(), noProposals),
        )
        assertThat(a.sentence).isEqualTo("1 idle seat costs 72.00 EUR a month at your rates.")
        assertThat(a.notes).contains("You asked Radar to leave 1 of them alone; they are still in the figure.")
        assertThat(a.figures.last().label).isEqualTo("your rate")
    }

    @Test
    fun `every idle seat unpriced shows no figure and no plan sentence`() {
        val a = MoneyAnswers.savingsWhen(scan(), SavingsInputs(summary(count = 2, atRenewal = null, unpriced = 2, byProvenance = emptyMap()), 0, emptyList(), noProposals))
        assertThat(a.sentence).isEqualTo("2 idle seats hold licences with no known price, so Radar shows no figure.")
        assertThat(a.notes).isEmpty()
        assertThat(a.figures.map { it.unit }).containsExactly(AskUnit.COUNT)
    }

    @Test
    fun `no idle seat is a true none only when every seat was judged`() {
        val clear = honest(MoneyAnswers.savingsWhen(scan(), SavingsInputs(summary(count = 0, atRenewal = 0, byProvenance = emptyMap()), 0, emptyList(), noProposals)))
        assertThat(clear.state).isEqualTo(AskState.ANSWERED)
        assertThat(clear.sentence).describedAs("final review 1b: a new account is ACTIVE without use, so never \"every account was used\"")
            .isEqualTo("No seat holding a licence is idle on this scan.")

        val partial = honest(MoneyAnswers.savingsWhen(scan(), SavingsInputs(summary(count = 0, atRenewal = 0, unknown = 3, byProvenance = emptyMap()), 0, emptyList(), noProposals)))
        assertThat(partial.state).isEqualTo(AskState.PARTIAL)
        assertThat(partial.sentence).isEqualTo("Radar found no idle seat among the accounts it could judge.")
        assertThat(partial.notes).containsExactly("3 seats could not be judged on this scan and are not counted.")
    }

    @Test
    fun `the release button covers the Workspace releases in the tenant's currency, never an add-on's`() {
        val idle = finding(FindingKind.DORMANT_SEAT, seat(1))
        val addOn = finding(FindingKind.ADDON_ON_IDLE_SEAT, seat(1), sku = "1010380002")
        val release = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(idle), sku = "1010020028")
        val inUsd = proposal(ProposalKind.RELEASE_LICENCE, seat(2), listOf(idle), sku = "1010020028", currency = Currency.USD)
        val addOnRelease = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(addOn), sku = "1010380002")
        val open = OpenProposals(listOf(release, inUsd, addOnRelease), listOf(idle, addOn))
        val a = MoneyAnswers.savingsWhen(scan(), SavingsInputs(summary(count = 1), 0, listOf(row(1)), open))
        val step = a.next.first()
        assertThat(step.kind).isEqualTo(AskStepKind.APPROVE_ALL)
        assertThat(step.label).isEqualTo("Review the 1 release")
        assertThat(step.proposalIds).containsExactly(release.id)
        assertThat(a.items.single().proposalId).isEqualTo(release.id)
        assertThat(a.items.single().proposalLabel).isEqualTo("Review the release")
    }

    // ---- the honesty guard itself ----

    @Test
    fun `the honesty guard fails an unread answer that says none or every`() {
        for (state in listOf(AskState.UNKNOWN, AskState.PARTIAL, AskState.NOT_YET)) {
            for (sentence in listOf("No seat is idle.", "Every licence has been used.")) {
                val a = AskAnswers.answer(AskQuestion.SAVINGS_WHEN, state, sentence)
                assertThatThrownBy { honest(a) }.describedAs("$state \"$sentence\"").isInstanceOf(AssertionError::class.java)
            }
        }
        val answered = AskAnswers.answer(AskQuestion.SAVINGS_WHEN, AskState.ANSWERED, "No seat is idle.")
        assertThat(honest(answered)).describedAs("a complete read may say none").isSameAs(answered)
    }

    @Test
    fun `the honesty guard fails all, each or every said over zero, in any state`() {
        for (state in AskState.entries) {
            for (sentence in listOf(
                "Of the 0 admin accounts Google reported on, all use 2-step verification.",
                "Across all 0 active accounts, each uses 2-step verification.",
                "Every admin account uses 2-step verification: 0 of 0.",
            )) {
                val a = AskAnswers.answer(AskQuestion.ADMINS_NO_2SV, state, sentence)
                assertThatThrownBy { honest(a) }.describedAs("$state \"$sentence\"").isInstanceOf(AssertionError::class.java)
                val inNote = AskAnswers.answer(AskQuestion.ADMINS_NO_2SV, state, "Google's report shows 3 admin accounts.", notes = listOf(sentence))
                assertThatThrownBy { honest(inNote) }.describedAs("note, $state").isInstanceOf(AssertionError::class.java)
            }
        }
        val fine = AskAnswers.answer(AskQuestion.ADMINS_NO_2SV, AskState.PARTIAL, "Of the 1 admin account Google reported on, all use 2-step verification.",
            notes = listOf("Across all 3 active accounts, 0 have none. Google did not say for 1 of them."))
        assertThat(honest(fine)).isSameAs(fine)
        // Final review 11: a quantifier said of the zero group fails; one that only follows a preposition does not.
        for (sentence in listOf("0 admin accounts, all of them suspended.", "0 accounts each use 2-step verification.")) {
            assertThatThrownBy { honest(AskAnswers.answer(AskQuestion.ADMINS_NO_2SV, AskState.ANSWERED, sentence)) }.describedAs(sentence).isInstanceOf(AssertionError::class.java)
        }
        for (sentence in listOf("0 licences are priced for each month.", "0 seats in each organisational unit.", "Radar found 0 seats per each plan.")) {
            val ok = AskAnswers.answer(AskQuestion.ADMINS_NO_2SV, AskState.ANSWERED, sentence)
            assertThat(honest(ok)).describedAs(sentence).isSameAs(ok)
        }
    }

    // ---- SUSPENDED_LICENSED ----

    @Test
    fun `suspended accounts that still hold licences, with what they cost and which were used lately`() {
        val rows = listOf(
            row(1, "leaver@example.test", suspended = true, minor = 1440),
            row(2, "small@example.test", suspended = true, minor = 1440),
            row(3, "recent@example.test", state = DormancyState.ACTIVE, suspended = true, minor = null, provenance = null),
        )
        val lines = listOf(
            PricedLicence(seat(1), "1010020028", eur(1440), PriceProvenance.LIST_PRICE_ESTIMATE),
            PricedLicence(seat(2), "1010020028", eur(1440), PriceProvenance.ADMIN_DECLARED),
            PricedLicence(seat(9), "1010020028", eur(9999), PriceProvenance.ADMIN_DECLARED),
        )
        val idle = finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(2))
        val archive = proposal(ProposalKind.REVIEW, seat(2), listOf(idle), minor = null, about = FindingKind.SUSPENDED_STILL_LICENSED)
        val a = MoneyAnswers.suspendedLicensed(
            scan(), SuspendedInputs(rows, lines, mapOf("1010020028" to "Business Standard"), OpenProposals(listOf(archive), listOf(idle)), leaversShown = true),
        )
        assertThat(a.sentence).isEqualTo("3 suspended accounts still hold licences.")
        assertThat(a.notes).describedAs("ruling 309: the figure names the accounts it covers").containsExactly(
            "The 2 not used lately cost 28.80 EUR a month at your rates and Google's list prices.",
            "1 of them was used in the last 90 days, so Radar proposes no release for it yet, and its licences are not in the figure.",
        )
        assertThat(a.items.map { it.label }).containsExactly("leaver@example.test", "small@example.test", "recent@example.test")
        assertThat(a.items[0].detail).isEqualTo("Business Standard · 14.40 EUR a month")
        assertThat(a.items[2].detail).isEqualTo("Business Standard · used in the last 90 days")
        assertThat(a.items[1].proposalLabel).describedAs("no release open: the Archived User review").isEqualTo("Archived User instead")
        assertThat(a.listHref).isEqualTo("/people?filter=SUSPENDED_LICENSED")
        assertThat(a.next.map { it.href }).contains("/people#leavers", "/people?filter=SUSPENDED_LICENSED")
        assertThat(a.figures.last().source).describedAs("a screen that exists").isEqualTo("People, Suspended, still licensed, scan of 19 November 2026")
    }

    @Test
    fun `with no account used lately the figure is all of them, together`() {
        val rows = listOf(row(1, "a@example.test", suspended = true, minor = 1440), row(2, "b@example.test", suspended = true, minor = 1440))
        val lines = listOf(
            PricedLicence(seat(1), "1010020028", eur(1440), PriceProvenance.LIST_PRICE_ESTIMATE),
            PricedLicence(seat(2), "1010020028", eur(1440), PriceProvenance.LIST_PRICE_ESTIMATE),
        )
        val a = MoneyAnswers.suspendedLicensed(scan(), SuspendedInputs(rows, lines, emptyMap(), noProposals))
        assertThat(a.notes).containsExactly("Together they cost 28.80 EUR a month at Google's list prices.")
        val all = MoneyAnswers.suspendedLicensed(
            scan(), SuspendedInputs(listOf(row(3, state = DormancyState.ACTIVE, suspended = true, minor = null, provenance = null)), emptyList(), emptyMap(), noProposals),
        )
        assertThat(all.notes).describedAs("no figure, nothing left out of one")
            .containsExactly("1 of them was used in the last 90 days, so Radar proposes no release for it yet.")
    }

    @Test
    fun `a suspended seat with two Workspace releases counts both behind the button`() {
        val idle = finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(1))
        val first = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(idle), sku = "1010020028")
        val second = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(idle), sku = "1010020025")
        val elsewhere = proposal(ProposalKind.RELEASE_LICENCE, seat(7), listOf(idle), sku = "1010020028")
        val a = MoneyAnswers.suspendedLicensed(
            scan(), SuspendedInputs(listOf(row(1, suspended = true)), emptyList(), emptyMap(), OpenProposals(listOf(first, second, elsewhere), listOf(idle))),
        )
        val step = a.next.first()
        assertThat(step.label).isEqualTo("Review the 2 releases")
        assertThat(step.proposalIds).describedAs("only this answer's seats").containsExactlyInAnyOrder(first.id, second.id)
    }

    @Test
    fun `a seat priced only in part says so in its item`() {
        val part = row(1, "part@example.test", minor = 1440, unpriced = 1)
        val idle = MoneyAnswers.savingsWhen(scan(), SavingsInputs(summary(count = 1), 0, listOf(part), noProposals))
        assertThat(idle.items.single().detail).isEqualTo("14.40 EUR a month (part priced) · no activity for 120 days")
        val suspended = MoneyAnswers.suspendedLicensed(
            scan(), SuspendedInputs(listOf(row(1, "part@example.test", suspended = true, minor = 1440, unpriced = 1)), emptyList(), mapOf("1010020028" to "Business Standard"), noProposals),
        )
        assertThat(suspended.items.single().detail).isEqualTo("Business Standard · 14.40 EUR a month (part priced)")
        val whole = MoneyAnswers.savingsWhen(scan(), SavingsInputs(summary(count = 1), 0, listOf(row(2)), noProposals))
        assertThat(whole.items.single().detail).doesNotContain("part priced")
    }

    @Test
    fun `the suspended release button covers only releases in the tenant's currency`() {
        val idle1 = finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(1))
        val idle2 = finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(2))
        val inEur = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(idle1), sku = "1010020028")
        val inUsd = proposal(ProposalKind.RELEASE_LICENCE, seat(2), listOf(idle2), sku = "1010020028", currency = Currency.USD)
        val a = MoneyAnswers.suspendedLicensed(
            scan(),
            SuspendedInputs(
                listOf(row(1, "a@example.test", suspended = true), row(2, "b@example.test", suspended = true)), emptyList(), emptyMap(),
                OpenProposals(listOf(inEur, inUsd), listOf(idle1, idle2)),
            ),
        )
        val step = a.next.first()
        assertThat(step.kind).isEqualTo(AskStepKind.APPROVE_ALL)
        assertThat(step.label).isEqualTo("Review the 1 release")
        assertThat(step.proposalIds).containsExactly(inEur.id)
    }

    @Test
    fun `one suspended account reads in the singular, and none is a true none`() {
        val one = MoneyAnswers.suspendedLicensed(scan(), SuspendedInputs(listOf(row(1, suspended = true)), emptyList(), emptyMap(), noProposals))
        assertThat(one.sentence).isEqualTo("1 suspended account still holds a licence.")
        val none = MoneyAnswers.suspendedLicensed(scan(), SuspendedInputs(emptyList(), emptyList(), emptyMap(), noProposals))
        assertThat(none.state).isEqualTo(AskState.ANSWERED)
        assertThat(none.sentence).isEqualTo("No suspended account holds a licence.")
    }

    // ---- NEVER_USED ----

    private fun neverUsed(firstSeenHoursBefore: Long, complete: Boolean = true, rows: List<com.licencereclaim.persistence.SeatRow> = emptyList(), findings: List<com.licencereclaim.agent.Finding> = emptyList()) =
        MoneyAnswers.neverUsed(
            scan(),
            NeverUsedInputs(
                rows = rows,
                firstSeen = mapOf((seat(1) to "1010020028") to STARTED.minus(Duration.ofHours(firstSeenHoursBefore))),
                neverUsedSkus = rows.associate { it.seatId to setOf("1010020028") },
                evidenceComplete = complete,
                findings = findings,
                skuNames = mapOf("1010020028" to "Business Standard"),
            ),
        )

    @Test
    fun `never used is not yet before Radar has watched a licence for 720 hours`() {
        val a = honest(neverUsed(firstSeenHoursBefore = 719))
        assertThat(a.state).isEqualTo(AskState.NOT_YET)
        assertThat(a.sentence).isEqualTo(
            "Radar calls a licence never used only after it has watched it for 30 days. It first saw your licences on 20 October 2026, so it can answer from 19 November 2026.",
        )
        assertThat(neverUsed(firstSeenHoursBefore = 720).state).describedAs("exactly 720 hours qualifies, as the SQL's bound").isEqualTo(AskState.ANSWERED)
    }

    @Test
    fun `never used is unknown on incomplete usage evidence`() {
        val a = honest(neverUsed(firstSeenHoursBefore = 2000, complete = false))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.sentence).isEqualTo("Some of this scan's usage reports were incomplete, so Radar cannot tell which licences were never used. The next complete scan will.")
    }

    @Test
    fun `never used licences, with their price, who never signed in, and since when`() {
        val rows = listOf(row(1, "newbie@example.test", state = DormancyState.ACTIVE, neverUsed = true, neverSignedIn = true, minor = null))
        val f = finding(FindingKind.NEVER_USED_LICENCE, seat(1), sku = "1010020028", minor = 1440)
        val a = neverUsed(firstSeenHoursBefore = 2000, rows = rows, findings = listOf(f))
        assertThat(a.sentence).isEqualTo("1 account holds a licence that nobody has used in the 30 days or more since Radar first saw it.")
        assertThat(a.notes).containsExactly(
            "14.40 EUR a month at Google's list prices.",
            "Nobody has ever signed in to 1 of them.",
            "Accounts unused for more than 90 days are counted as idle instead.",
        )
        assertThat(a.items.single().detail).isEqualTo("Business Standard · licensed since 28 August 2026 · never signed in")
        assertThat(a.next.single().href).isEqualTo("/people?filter=NEVER_USED")
    }

    @Test
    fun `a never-used finding priced in another currency is left out of the sum, and the answer says so`() {
        val rows = listOf(row(1, neverUsed = true, state = DormancyState.ACTIVE))
        val f = finding(FindingKind.NEVER_USED_LICENCE, seat(1), sku = "1010020028", minor = 1440, currency = Currency.USD)
        val a = neverUsed(firstSeenHoursBefore = 2000, rows = rows, findings = listOf(f))
        assertThat(a.notes).noneMatch { it.contains("a month") }
        assertThat(a.notes).describedAs("final review 2, as ruling 317").contains("1 of them is priced in USD, not in EUR, so Radar leaves it out of any sum.")
        assertThat(a.figures.map { it.unit }).containsExactly(AskUnit.COUNT)
    }

    @Test
    fun `no never-used licence is said of the accounts in use only, and idle ones are named as counted elsewhere`() {
        val a = honest(neverUsed(firstSeenHoursBefore = 2000))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        // Final review 1a: People's never-used predicate covers ACTIVE unsuspended seats only, so never "every licence has been used".
        assertThat(a.sentence).isEqualTo("No account in use holds a licence that nobody has used in the 30 days or more since Radar first saw it.")
        assertThat(a.notes).containsExactly("Accounts unused for more than 90 days are counted as idle instead.")
    }

    // ---- final review ----

    private fun neverUsedMany(rows: List<com.licencereclaim.persistence.SeatRow>, findings: List<com.licencereclaim.agent.Finding>, count: Int = rows.size) =
        MoneyAnswers.neverUsed(
            scan(),
            NeverUsedInputs(
                rows = rows, firstSeen = rows.associate { (it.seatId to "1010020028") to STARTED.minus(Duration.ofHours(2000)) },
                neverUsedSkus = rows.associate { it.seatId to setOf("1010020028") }, evidenceComplete = true, findings = findings,
                skuNames = mapOf("1010020028" to "Business Standard"), count = count,
            ),
        )

    @Test
    fun `the never-used figure names the licences it covers, never a silent part sum (final review 2)`() {
        val rows = (1..3).map { row(it, neverUsed = true, state = DormancyState.ACTIVE) }
        val priced = finding(FindingKind.NEVER_USED_LICENCE, seat(1), sku = "1010020028", minor = 1440)
        val unpriced = finding(FindingKind.NEVER_USED_LICENCE, seat(2), sku = "1010020028", provenance = PriceProvenance.UNPRICED)
        val usd = finding(FindingKind.NEVER_USED_LICENCE, seat(3), sku = "1010020028", minor = 1440, currency = Currency.USD)
        // A finding on a seat outside the list is not in the figure: the sum covers the listed licences only.
        val elsewhere = finding(FindingKind.NEVER_USED_LICENCE, seat(9), sku = "1010020028", minor = 99_900)
        val a = honest(neverUsedMany(rows, listOf(priced, unpriced, usd, elsewhere)))
        assertThat(a.notes).containsExactly(
            "The 1 licence with a price costs 14.40 EUR a month at Google's list prices.",
            "1 licence has no known price and is not in the figure.",
            "1 of them is priced in USD, not in EUR, so Radar leaves it out of any sum.",
            "Accounts unused for more than 90 days are counted as idle instead.",
        )
        assertThat(a.figures.single { it.unit == AskUnit.MONEY_MONTHLY }.value).isEqualTo(1440)

        val none = honest(neverUsedMany(rows.take(1), listOf(unpriced.copy(subjectId = seat(1)))))
        assertThat(none.notes.first()).isEqualTo("1 licence has no known price, so Radar shows no figure.")
        assertThat(none.figures.map { it.unit }).containsExactly(AskUnit.COUNT)

        val all = neverUsedMany(rows.take(1), listOf(priced))
        assertThat(all.notes.first()).describedAs("every listed licence priced: the plain sum").isEqualTo("14.40 EUR a month at Google's list prices.")
    }

    @Test
    fun `the counts are the list's own seatRowCount, and a list cut short states no part sum (final review 7)`() {
        val suspended = MoneyAnswers.suspendedLicensed(
            scan(),
            SuspendedInputs(
                listOf(row(1, suspended = true, minor = 1440)), listOf(PricedLicence(seat(1), "1010020028", eur(1440), PriceProvenance.LIST_PRICE_ESTIMATE)),
                emptyMap(), noProposals, count = 7,
            ),
        )
        assertThat(suspended.sentence).isEqualTo("7 suspended accounts still hold licences.")
        assertThat(suspended.figures.map { it.value }).containsExactly(7L)
        assertThat(suspended.notes).noneMatch { it.contains("a month") }

        val never = neverUsedMany(listOf(row(1, neverUsed = true, state = DormancyState.ACTIVE)), listOf(finding(FindingKind.NEVER_USED_LICENCE, seat(1), sku = "1010020028", minor = 1440)), count = 7)
        assertThat(never.sentence).startsWith("7 accounts hold licences")
        assertThat(never.figures.map { it.value }).containsExactly(7L)
        assertThat(never.notes).noneMatch { it.contains("a month") }
    }

    @Test
    fun `the leaver checklist is offered only where People shows it (final review 4)`() {
        val inputs = SuspendedInputs(listOf(row(1, suspended = true)), emptyList(), emptyMap(), noProposals)
        val hidden = MoneyAnswers.suspendedLicensed(scan(), inputs)
        assertThat(hidden.next.map { it.href }).doesNotContain("/people#leavers").contains("/people?filter=SUSPENDED_LICENSED")
        val shown = MoneyAnswers.suspendedLicensed(scan(), inputs.copy(leaversShown = true))
        assertThat(shown.next.map { it.href }).contains("/people#leavers")
    }

    @Test
    fun `the renewal plan is linked only where Home renders it, else the plan's setting (final review 10)`() {
        for ((plan, renewal) in listOf(PlanType.FLEXIBLE to null, PlanType.UNKNOWN to null, PlanType.ANNUAL_COMMITMENT to null, PlanType.FLEXIBLE to LocalDate.of(2027, 3, 31))) {
            val a = MoneyAnswers.savingsWhen(scan(planType = plan, renewalDate = renewal), SavingsInputs(summary(plan = plan), 0, emptyList(), noProposals))
            assertThat(a.next.map { it.href }).describedAs("$plan $renewal").doesNotContain("/home#renewal-plan").contains("/settings#plan")
        }
    }

    // ---- PAID_UNASSIGNED ----

    private fun line(name: String, committed: Int, assigned: Int, minor: Long?, prov: PriceProvenance) =
        UnassignedLine("sku-$name", name, committed, assigned, (committed - assigned).coerceAtLeast(0), minor, prov, assigned > committed)

    @Test
    fun `no declared seat count is not yet`() {
        val a = honest(MoneyAnswers.paidUnassigned(scan(), UnassignedSeats(UnassignedRealisation.DEPENDS_ON_PLAN, emptyList(), 0, null, 0, emptyMap())))
        assertThat(a.state).isEqualTo(AskState.NOT_YET)
        assertThat(a.sentence).isEqualTo("Google tells Radar who holds a licence, not how many you pay for. Enter the seats on your invoice in Settings and Radar will compare.")
        assertThat(a.next.single().label).isEqualTo("Enter your seats")
    }

    @Test
    fun `paid unassigned licences on an annual plan can be dropped at renewal`() {
        val u = UnassignedSeats(
            UnassignedRealisation.AT_RENEWAL, listOf(line("Business Standard", 10, 8, 2880, PriceProvenance.LIST_PRICE_ESTIMATE)),
            2, 2880, 0, mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to 2880L),
        )
        val a = MoneyAnswers.paidUnassigned(scan(planType = PlanType.ANNUAL_COMMITMENT, renewalDate = LocalDate.of(2027, 3, 31)), u)
        assertThat(a.sentence).isEqualTo(
            "2 paid licences are assigned to no one: 28.80 EUR a month at Google's list prices that you can drop at renewal on 31 March 2027, if you renew for fewer licences.",
        )
        assertThat(a.notes).containsExactly("Add-on licences are not compared.")
        assertThat(a.items.single().label).isEqualTo("Business Standard: you pay for 10, 8 assigned")
        assertThat(a.figures.first().label).isEqualTo("you entered")
    }

    @Test
    fun `on Flexible an unassigned licence costs nothing, and with no plan it depends`() {
        val lines = listOf(line("Business Standard", 10, 9, null, PriceProvenance.LIST_PRICE_ESTIMATE))
        val flexible = MoneyAnswers.paidUnassigned(scan(planType = PlanType.FLEXIBLE), UnassignedSeats(UnassignedRealisation.NOT_BILLED, lines, 1, null, 0, emptyMap()))
        assertThat(flexible.sentence).isEqualTo("1 licence is assigned to no one.")
        assertThat(flexible.notes.first()).isEqualTo("On the Flexible plan Google bills per user, so a licence assigned to no one costs nothing.")

        val priced = listOf(line("Business Standard", 10, 9, 1440, PriceProvenance.ADMIN_DECLARED))
        val depends = MoneyAnswers.paidUnassigned(scan(), UnassignedSeats(UnassignedRealisation.DEPENDS_ON_PLAN, priced, 1, 1440, 0, mapOf(PriceProvenance.ADMIN_DECLARED to 1440L)))
        assertThat(depends.sentence).isEqualTo(
            "1 paid licence is assigned to no one. Whether it costs you anything depends on your plan: nothing on Flexible, 14.40 EUR a month at your rates on an annual plan until renewal.",
        )
    }

    @Test
    fun `every declared licence assigned says the two counts, and an unpriced licence is named`() {
        val all = MoneyAnswers.paidUnassigned(scan(), UnassignedSeats(UnassignedRealisation.AT_RENEWAL, listOf(line("Business Standard", 10, 10, null, PriceProvenance.LIST_PRICE_ESTIMATE)), 0, null, 0, emptyMap()))
        assertThat(all.sentence).isEqualTo("Every licence you declared is assigned: 10 paid, 10 held.")

        val unpriced = MoneyAnswers.paidUnassigned(
            scan(planType = PlanType.ANNUAL_COMMITMENT),
            UnassignedSeats(UnassignedRealisation.AT_RENEWAL, listOf(line("Odd licence", 5, 3, null, PriceProvenance.UNPRICED)), 2, null, 1, emptyMap()),
        )
        assertThat(unpriced.sentence).isEqualTo("2 paid licences are assigned to no one.")
        assertThat(unpriced.notes).containsExactly("1 licence has no known price and is not in the figure.", "Add-on licences are not compared.")
    }
}
