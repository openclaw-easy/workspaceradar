package com.licencereclaim.agent

import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class BriefingTemplateTest {
    private val renewal = LocalDate.of(2027, 3, 1)

    private fun cases() = listOf(
        "empty" to BriefingFixtures.empty(),
        "unpriced only" to BriefingFixtures.unpricedOnly(),
        "ignored" to BriefingFixtures.withIgnored(3),
        "all ignored" to BriefingFixtures.priced().copy(idleIgnored = 60),
        "changes only" to BriefingFixtures.changesOnly(),
        "watch only" to BriefingFixtures.watchOnly(),
        "propose only" to BriefingFixtures.proposeOnly(),
        "digit domain" to BriefingFixtures.domain("acme24.com"),
        "number-word domain" to BriefingFixtures.domain("ten.example"),
        "changes only, digit domain" to BriefingFixtures.changesOnly().copy(primaryDomain = "acme24.com"),
        "one day threshold" to BriefingFixtures.priced().copy(thresholdDays = 1),
        "unjudged seats only" to BriefingFixtures.empty().copy(unknownSeats = 3),
        "unjudged and incomplete, with everything" to BriefingFixtures.everything().copy(unknownSeats = 3, degradedSeats = 2),
        "some suspended" to BriefingFixtures.priced().copy(idleSuspended = 5),
        "all suspended" to BriefingFixtures.priced().copy(idleSuspended = 60),
        "renewal in one day" to BriefingFixtures.everything().copy(watch = BriefingFixtures.everything().watch.copy(daysToRenewal = 1)),
    ) + PlanType.entries.flatMap { plan ->
        listOf(
            "priced $plan with renewal" to BriefingFixtures.priced(plan, renewal),
            "priced $plan without renewal" to BriefingFixtures.priced(plan, null),
            "everything $plan with renewal" to BriefingFixtures.everything(plan, renewal),
            "everything $plan without renewal" to BriefingFixtures.everything(plan, null),
        )
    }

    @Test
    fun `the done lead says what was released, until when to undo, and what did not go through`() {
        val f = BriefingFixtures.priced(PlanType.FLEXIBLE).copy(done = BriefingDone(BriefingAmount(2, 2880, 0, false), 0, 1, LocalDate.of(2026, 11, 17), LocalDate.of(2026, 11, 2)))
        assertThat(BriefingTemplate.lead(BriefingPart.DONE, f)).isEqualTo(
            "Since 2 November, I released 2 licences you approved (28.80 EUR a month). You can undo each in the app until 17 November. " +
                "1 approved change did not go through; Activity says why.",
        )
    }

    private fun done(released: BriefingAmount, plan: PlanType = PlanType.FLEXIBLE) =
        BriefingFixtures.priced(plan).copy(done = BriefingDone(released, 0, 0, null, LocalDate.of(2026, 11, 2)))

    @Test
    fun `a done figure is stated only when every release is priced, otherwise the unpriced count is said`() {
        assertThat(BriefingTemplate.lead(BriefingPart.DONE, done(BriefingAmount(3, 2880, 1, false))))
            .isEqualTo("Since 2 November, I released 3 licences you approved; 1 of them we could not price.")
        assertThat(BriefingTemplate.lead(BriefingPart.DONE, done(BriefingAmount(3, 1440, 2, false))))
            .isEqualTo("Since 2 November, I released 3 licences you approved; 2 of them we could not price.")
        assertThat(BriefingTemplate.lead(BriefingPart.DONE, done(BriefingAmount(1, null, 1, false))))
            .isEqualTo("Since 2 November, I released 1 licence you approved; we could not price it.")
        assertThat(BriefingTemplate.lead(BriefingPart.DONE, done(BriefingAmount(2, null, 2, false))))
            .isEqualTo("Since 2 November, I released 2 licences you approved; we could not price them.")
    }

    @Test
    fun `a done figure carries the plan's qualifier, as the single lines do`() {
        assertThat(BriefingTemplate.lead(BriefingPart.DONE, done(BriefingAmount(2, 2880, 0, false))))
            .isEqualTo("Since 2 November, I released 2 licences you approved (28.80 EUR a month).")
        assertThat(BriefingTemplate.lead(BriefingPart.DONE, done(BriefingAmount(2, 2880, 0, false), PlanType.ANNUAL_COMMITMENT)))
            .isEqualTo("Since 2 November, I released 2 licences you approved (28.80 EUR a month, at renewal if you renew for fewer licences).")
        assertThat(BriefingTemplate.lead(BriefingPart.DONE, done(BriefingAmount(2, 2880, 0, false), PlanType.UNKNOWN)))
            .isEqualTo("Since 2 November, I released 2 licences you approved (28.80 EUR a month, if you're on the Flexible plan).")
    }

    @Test
    fun `a done figure states released add-ons apart from the plan's qualifier (ruling 197)`() {
        fun lead(plan: PlanType, released: BriefingAmount, addOns: BriefingAmount) = BriefingTemplate.lead(
            BriefingPart.DONE, BriefingFixtures.priced(plan).copy(done = BriefingDone(released, 0, 0, null, LocalDate.of(2026, 11, 2), releasedAddOns = addOns)),
        )
        assertThat(lead(PlanType.ANNUAL_COMMITMENT, BriefingAmount(3, 3880, 0, false), BriefingAmount(1, 1000, 0, false))).isEqualTo(
            "Since 2 November, I released 3 licences you approved (28.80 EUR a month, at renewal if you renew for fewer licences, " +
                "plus 10.00 EUR a month on an add-on, if it is billed flexibly).",
        )
        assertThat(lead(PlanType.FLEXIBLE, BriefingAmount(2, 2000, 0, false), BriefingAmount(2, 2000, 0, false)))
            .isEqualTo("Since 2 November, I released 2 licences you approved (20.00 EUR a month, if the add-ons are billed flexibly).")
        assertThat(lead(PlanType.ANNUAL_COMMITMENT, BriefingAmount(2, 2880, 0, false), BriefingAmount.NONE))
            .isEqualTo("Since 2 November, I released 2 licences you approved (28.80 EUR a month, at renewal if you renew for fewer licences).")
    }

    @Test
    fun `a briefing with only what Radar did is headed by it, not by nothing needing attention`() {
        val f = BriefingFixtures.empty().copy(done = BriefingDone(BriefingAmount(1, 1440, 0, false), 0, 0, null, LocalDate.of(2026, 11, 2)))
        assertThat(BriefingTemplate.write(f).headline).isEqualTo("What I did on example.test")
    }

    @Test
    fun `DONE is never a model part`() {
        assertThat(BriefingPart.DONE).isNotIn(BriefingTemplate.MODEL_PARTS)
    }

    @Test
    fun `the template's own words always pass the validator`() {
        for ((name, facts) in cases()) {
            assertThat(BriefingValidator.validate(facts, BriefingTemplate.write(facts.stable()))).describedAs(name).isNull()
        }
    }

    @Test
    fun `plurals read right for one day and ninety`() {
        val one = BriefingTemplate.write(BriefingFixtures.priced().copy(thresholdDays = 1))
        assertThat(one.headline).endsWith("nobody has used in 1 day")
        assertThat(one.leads.getValue(BriefingPart.NUMBER)).contains("no activity in 1 day.")
        val f = BriefingFixtures.everything()
        assertThat(BriefingTemplate.write(f.copy(watch = f.watch.copy(daysToRenewal = 1))).leads.getValue(BriefingPart.WATCH)).endsWith("Renewal in 1 day.")
        assertThat(BriefingTemplate.write(f.copy(watch = f.watch.copy(daysToRenewal = 90))).leads.getValue(BriefingPart.WATCH)).endsWith("Renewal in 90 days.")
    }

    @Test
    fun `when every idle seat is one the admin ignored the headline does not nag but the lead keeps the figure`() {
        val allIgnored = BriefingFixtures.priced().copy(idleIgnored = 60)
        assertThat(BriefingTemplate.write(allIgnored).headline).isEqualTo(BriefingTemplate.CLEAN_HEADLINE)
        assertThat(BriefingTemplate.write(allIgnored).leads.getValue(BriefingPart.NUMBER))
            .contains("916.90 EUR a month for 60 seats").contains("60 of them you've asked me to ignore")
        val withProposal = allIgnored.copy(proposals = listOf(BriefingFixtures.proposal()), openProposalCount = 1)
        assertThat(BriefingTemplate.write(withProposal).headline).isEqualTo("1 thing to decide")
        val withChanges = allIgnored.copy(changes = BriefingFixtures.everything().changes)
        assertThat(BriefingTemplate.write(withChanges).headline).isEqualTo("What changed on example.test")
        assertThat(BriefingTemplate.write(BriefingFixtures.withIgnored(3)).headline).startsWith("916.90 EUR a month")
    }

    @Test
    fun `a clean tenant gets the clean headline and no parts`() {
        val text = BriefingTemplate.write(BriefingFixtures.empty())
        assertThat(text.headline).isEqualTo(BriefingTemplate.CLEAN_HEADLINE)
        assertThat(text.leads).isEmpty()
    }

    @Test
    fun `the headline is the priced idle figure`() {
        assertThat(BriefingTemplate.write(BriefingFixtures.priced()).headline)
            .isEqualTo("916.90 EUR a month on 60 seats nobody has used in 90 days")
    }

    @Test
    fun `an unpriced tenant is told how many seats could not be priced`() {
        val lead = BriefingTemplate.write(BriefingFixtures.unpricedOnly()).leads.getValue(BriefingPart.NUMBER)
        assertThat(lead).contains("You're paying for 3 seats").contains("3 of them hold a licence we could not price.")
    }

    @Test
    fun `ignored seats are named in the number lead, singular and plural`() {
        fun lead(n: Int) = BriefingTemplate.write(BriefingFixtures.withIgnored(n)).leads.getValue(BriefingPart.NUMBER)
        assertThat(lead(3)).contains("with no activity in 90 days, 3 of them you've asked me to ignore.")
        assertThat(lead(1)).contains("1 of them you've asked me to ignore")
        assertThat(lead(0)).doesNotContain("ignore")
    }

    @Test
    fun `the annual and unknown qualifiers say a saving at renewal needs renewing for fewer licences`() {
        assertThat(BriefingTemplate.qualifier(BriefingFixtures.priced(PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1)))).isEqualTo(
            "On an annual plan the saving can apply only at renewal on 1 March 2027, if you renew for fewer licences; releasing earlier frees the seats for new hires.",
        )
        assertThat(BriefingTemplate.qualifier(BriefingFixtures.priced(PlanType.ANNUAL_COMMITMENT, null))).isEqualTo(
            "On an annual plan the saving can apply only at renewal, if you renew for fewer licences; releasing earlier frees the seats for new hires.",
        )
        assertThat(BriefingTemplate.qualifier(BriefingFixtures.priced(PlanType.UNKNOWN))).isEqualTo(
            "If you're on the Flexible plan the saving starts next cycle; on an annual plan, at renewal if you renew for fewer licences. Declare your plan in Settings to see which.",
        )
    }

    @Test
    fun `the annual qualifier gives the renewal date and promises nothing now`() {
        val q = BriefingTemplate.qualifier(BriefingFixtures.priced(PlanType.ANNUAL_COMMITMENT, renewal))
        assertThat(q).contains("1 March 2027")
        assertThat(com.licencereclaim.insight.TextChecks.promisesNow(q)).isFalse()
        assertThat(BriefingTemplate.qualifier(BriefingFixtures.priced(PlanType.ANNUAL_COMMITMENT, null))).doesNotContain(" on 1 ")
    }

    @Test
    fun `an unknown plan is told to declare it`() {
        assertThat(BriefingTemplate.qualifier(BriefingFixtures.priced(PlanType.UNKNOWN))).contains("Declare your plan in Settings")
    }

    @Test
    fun `no user-visible wording uses a double hyphen`() {
        for ((name, facts) in cases()) {
            val t = BriefingTemplate.write(facts)
            assertThat((listOf(t.headline) + t.leads.values).joinToString(" ")).describedAs(name).doesNotContain("--")
        }
    }

    @Test
    fun `the changes lead dates the comparison and the watch lead counts down`() {
        val t = BriefingTemplate.write(BriefingFixtures.everything())
        assertThat(t.leads.getValue(BriefingPart.CHANGES)).startsWith("Since the scan on 14 October 2026: 2 seats became inactive")
        assertThat(t.leads.getValue(BriefingPart.WATCH)).endsWith("Renewal in 40 days.")
        assertThat(t.leads.getValue(BriefingPart.PROPOSE)).isEqualTo("2 proposals are waiting for your decision. Nothing happens until you approve one in the app.")
    }

    @Test
    fun `the proposal count is every open proposal, and the lead says only the biggest are listed`() {
        val many = BriefingTemplate.write(BriefingFixtures.manyProposals(113))
        assertThat(many.headline).isEqualTo("113 things to decide")
        assertThat(many.leads.getValue(BriefingPart.PROPOSE))
            .isEqualTo("113 proposals are waiting for your decision; here are the 5 biggest. Nothing happens until you approve one in the app.")
        val exactlyFive = BriefingTemplate.write(BriefingFixtures.manyProposals(5))
        assertThat(exactlyFive.headline).isEqualTo("5 things to decide")
        assertThat(exactlyFive.leads.getValue(BriefingPart.PROPOSE)).isEqualTo("5 proposals are waiting for your decision. Nothing happens until you approve one in the app.")
        assertThat(BriefingTemplate.write(BriefingFixtures.proposeOnly().copy(openProposalCount = 2)).leads.getValue(BriefingPart.PROPOSE))
            .isEqualTo("2 proposals are waiting for your decision; here is the biggest. Nothing happens until you approve one in the app.")
        assertThat(BriefingTemplate.write(BriefingFixtures.proposeOnly()).leads.getValue(BriefingPart.PROPOSE))
            .isEqualTo("1 proposal is waiting for your decision. Nothing happens until you approve one in the app.")
    }

    @Test
    fun `complete keeps the model's words, adds the ignored note, and the PROPOSE lead is always the template's`() {
        val f = BriefingFixtures.everything().copy(idleIgnored = 3)
        val model = BriefingText("A headline", mapOf(BriefingPart.NUMBER to "Model number.", BriefingPart.CHANGES to "Model changes.", BriefingPart.PROPOSE to "99 proposals."))
        val t = BriefingTemplate.complete(f, model)
        assertThat(t.headline).isEqualTo("A headline")
        assertThat(t.leads.getValue(BriefingPart.NUMBER)).isEqualTo("Model number. You've asked me to ignore 3 of them.")
        assertThat(t.leads.getValue(BriefingPart.CHANGES)).isEqualTo("Model changes.")
        assertThat(t.leads.getValue(BriefingPart.PROPOSE)).isEqualTo(BriefingTemplate.lead(BriefingPart.PROPOSE, f)).startsWith("${f.proposals.size} ")
        assertThat(t.leads.getValue(BriefingPart.WATCH)).describedAs("missing from the model: the template's").isEqualTo(BriefingTemplate.lead(BriefingPart.WATCH, f))
        assertThat(t.leads.keys).isEqualTo(f.parts().toSet())
        assertThat(BriefingTemplate.complete(f.copy(idleIgnored = 0), model).leads.getValue(BriefingPart.NUMBER)).isEqualTo("Model number.")
    }

    @Test
    fun `a scan that could not judge every seat never says nothing needs your attention`() {
        val unjudged = BriefingFixtures.empty().copy(unknownSeats = 3)
        assertThat(BriefingTemplate.write(unjudged).headline).isEqualTo("I could not judge 3 seats on this scan")
        val incomplete = BriefingFixtures.empty().copy(degradedSeats = 1)
        assertThat(BriefingTemplate.write(incomplete).headline).isEqualTo("1 seat judged on incomplete evidence")
        // Every idle seat ignored, the other way to the clean headline.
        val quiet = BriefingFixtures.priced().copy(idleIgnored = 60, unknownSeats = 1)
        assertThat(BriefingTemplate.write(quiet).headline).isEqualTo("I could not judge 1 seat on this scan")
    }

    @Test
    fun `the coverage note counts both, in one fixed sentence`() {
        val tail = ", so what I say here may change after the next one."
        val empty = BriefingFixtures.empty()
        assertThat(BriefingTemplate.coverageNote(empty)).isNull()
        assertThat(BriefingTemplate.coverageNote(empty.copy(unknownSeats = 1))).isEqualTo("I could not judge 1 seat on this scan$tail")
        assertThat(BriefingTemplate.coverageNote(empty.copy(degradedSeats = 1))).isEqualTo("1 seat on this scan is judged on incomplete evidence$tail")
        assertThat(BriefingTemplate.coverageNote(empty.copy(degradedSeats = 4))).isEqualTo("4 seats on this scan are judged on incomplete evidence$tail")
        assertThat(BriefingTemplate.coverageNote(empty.copy(unknownSeats = 3, degradedSeats = 1)))
            .isEqualTo("I could not judge 3 seats on this scan and 1 more is judged on incomplete evidence$tail")
        assertThat(BriefingTemplate.coverageNote(empty.copy(unknownSeats = 3, degradedSeats = 2)))
            .isEqualTo("I could not judge 3 seats on this scan and 2 more are judged on incomplete evidence$tail")
    }

    @Test
    fun `suspended seats are worded apart, and no activity is not claimed of them`() {
        val some = BriefingTemplate.write(BriefingFixtures.priced().copy(idleSuspended = 5))
        assertThat(some.headline).isEqualTo("916.90 EUR a month on 60 seats: 55 unused in 90 days, 5 suspended")
        assertThat(some.leads.getValue(BriefingPart.NUMBER)).startsWith("You're paying 916.90 EUR a month for 60 seats: 55 with no activity in 90 days and 5 suspended.")
        val all = BriefingTemplate.write(BriefingFixtures.priced().copy(idleSuspended = 60))
        assertThat(all.headline).isEqualTo("916.90 EUR a month on 60 suspended seats").doesNotContain("nobody")
        assertThat(all.leads.getValue(BriefingPart.NUMBER)).startsWith("You're paying 916.90 EUR a month for 60 suspended seats.").doesNotContain("no activity")
        val oneUnpriced = BriefingTemplate.write(BriefingFixtures.unpricedOnly().copy(idle = BriefingAmount(1, null, 1, false), idleSuspended = 1, idleIgnored = 1))
        assertThat(oneUnpriced.leads.getValue(BriefingPart.NUMBER)).startsWith("You're paying for 1 suspended seat, 1 of them you've asked me to ignore.")
    }

    @Test
    fun `the countdown is code's, after the model's watch lead, so old words never give an old count`() {
        val f = BriefingFixtures.everything()
        val model = BriefingText("A headline", mapOf(BriefingPart.WATCH to "Model watch."))
        assertThat(BriefingTemplate.complete(f, model).leads.getValue(BriefingPart.WATCH)).isEqualTo("Model watch. Renewal in 40 days.")
        assertThat(BriefingTemplate.complete(f.copy(watch = f.watch.copy(daysToRenewal = null)), model).leads.getValue(BriefingPart.WATCH)).isEqualTo("Model watch.")
    }

    @Test
    fun `tomorrow's facts and a sample's are the same to the model`() {
        val today = BriefingFixtures.everything()
        val tomorrow = today.copy(watch = today.watch.copy(daysToRenewal = 39), sample = true)
        assertThat(tomorrow.stable()).isEqualTo(today.stable())
        assertThat(tomorrow.stable().hash()).isEqualTo(today.stable().hash())
    }

    @Test
    fun `a quiet week is one headline and no leads`() {
        val f = BriefingFixtures.priced().copy(quiet = true, quietSince = java.time.LocalDate.of(2026, 11, 2))
        val t = BriefingTemplate.write(f)
        assertThat(t.headline).isEqualTo("A quiet week on example.test")
        assertThat(t.leads).isEmpty()
    }

    @Test
    fun `a quiet week on a partial scan is still headed quiet, and the email keeps the coverage note`() {
        val f = BriefingFixtures.priced().copy(quiet = true, quietSince = java.time.LocalDate.of(2026, 11, 2), unknownSeats = 4)
        assertThat(BriefingTemplate.write(f).headline).isEqualTo("A quiet week on example.test")
        val links = BriefingEmail.Links("https://app.test/", { "https://app.test/p/$it" }, "https://app.test/u", "https://app.test/s")
        assertThat(BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), links, "Radar", "a@example.test").text)
            .contains("I could not judge 4 seats on this scan")
    }

    @Test
    fun `the changes part says a flip from the new measure in its own words`() {
        val f = BriefingFixtures.changesOnly().let { it.copy(changes = it.changes.copy(nowCountedActive = 2, returnedToActivity = 0)) }
        assertThat(BriefingTemplate.lead(BriefingPart.CHANGES, f)).contains("2 seats now counted as active: read mail in a mail app")
        val one = f.copy(changes = f.changes.copy(nowCountedActive = 1))
        assertThat(BriefingTemplate.lead(BriefingPart.CHANGES, one)).contains("1 seat now counted as active: reads mail in a mail app")
    }

    @Test
    fun `the never-used line says how many of those seats were never signed in to`() {
        val f = BriefingFixtures.watchOnly().let { it.copy(watch = it.watch.copy(neverUsedInGrace = 3, neverUsedNeverSignedIn = 2)) }
        assertThat(BriefingTemplate.lead(BriefingPart.WATCH, f)).contains("3 licences never used (2 seats were never signed in to)")
        val one = f.copy(watch = f.watch.copy(neverUsedNeverSignedIn = 1))
        assertThat(BriefingTemplate.lead(BriefingPart.WATCH, one)).contains("(1 seat was never signed in to)")
    }

    // ---- Scheduled actions spec §5.6: the SCHEDULED part, the template's only ----

    private val dec15 = LocalDate.of(2026, 12, 15)
    private fun row(sku: String? = "Business Standard", on: LocalDate = dec15, kind: ProposalKind = ProposalKind.RELEASE_LICENCE, held: Boolean = false) =
        BriefingScheduledRow(java.util.UUID.randomUUID(), sku, on, kind, held)
    private fun scheduled(s: BriefingScheduled, base: BriefingFacts = BriefingFixtures.priced(PlanType.FLEXIBLE)) = base.copy(scheduled = s)
    private val emailLinks = BriefingEmail.Links("https://app.test/home", { "https://app.test/p/$it" }, "https://app.test/u", "https://app.test/s")

    @Test
    fun `the scheduled lead says what comes up this week and what waits for the admin, in the spec's words`() {
        assertThat(BriefingTemplate.scheduledLead(BriefingScheduled(dueThisWeek = 2, firstDue = dec15)))
            .isEqualTo("Coming up: 2 releases scheduled this week, the first on Tuesday 15 December.")
        assertThat(BriefingTemplate.scheduledLead(BriefingScheduled(dueThisWeek = 1, firstDue = dec15)))
            .isEqualTo("Coming up: 1 release scheduled this week, on Tuesday 15 December.")
        assertThat(BriefingTemplate.scheduledLead(BriefingScheduled(missed = 1)))
            .isEqualTo("1 scheduled release is waiting for you: it could not run on its date.")
        assertThat(BriefingTemplate.scheduledLead(BriefingScheduled(planChanged = 2)))
            .isEqualTo("2 scheduled releases are waiting for you: your plan or renewal date changed, so their dates need confirming.")
        assertThat(BriefingTemplate.scheduledLead(BriefingScheduled(notPaid = 1)))
            .isEqualTo("1 scheduled release is waiting for you: your plan has ended, so it runs only if the plan is renewed in time.")
        assertThat(BriefingTemplate.scheduledLead(BriefingScheduled(dueThisWeek = 3, firstDue = dec15, missed = 2, notPaid = 1))).isEqualTo(
            "Coming up: 3 releases scheduled this week, the first on Tuesday 15 December. " +
                "2 scheduled releases are waiting for you: they could not run on their dates. " +
                "1 scheduled release is waiting for you: your plan has ended, so it runs only if the plan is renewed in time.",
        )
        assertThat(BriefingTemplate.scheduledLead(BriefingScheduled(dueThisWeek = 2, firstDue = dec15, allReleases = false)))
            .describedAs("a suspension among them").isEqualTo("Coming up: 2 changes scheduled this week, the first on Tuesday 15 December.")
    }

    @Test
    fun `the scheduled part sits between DONE and CHANGES, is never the model's, and a week with only it is not all clear`() {
        val s = BriefingScheduled(dueThisWeek = 1, firstDue = dec15, rows = listOf(row()))
        val f = scheduled(s, BriefingFixtures.everything(PlanType.FLEXIBLE, renewal).copy(done = BriefingDone(BriefingAmount(1, 1380, 0, false), 0, 0, null, LocalDate.of(2026, 11, 2))))
        val parts = f.parts()
        assertThat(parts.indexOf(BriefingPart.SCHEDULED)).isEqualTo(parts.indexOf(BriefingPart.DONE) + 1)
        assertThat(parts.indexOf(BriefingPart.CHANGES)).isEqualTo(parts.indexOf(BriefingPart.SCHEDULED) + 1)
        assertThat(BriefingTemplate.MODEL_PARTS).doesNotContain(BriefingPart.SCHEDULED)
        assertThat(f.stable().scheduled).isEqualTo(BriefingScheduled.NONE)
        assertThat(f.stable().parts()).doesNotContain(BriefingPart.SCHEDULED)
        // The model's words for another part never replace it.
        val model = BriefingText("Model headline", mapOf(BriefingPart.SCHEDULED to "model words", BriefingPart.NUMBER to "model number"))
        assertThat(BriefingTemplate.complete(f, model).leads[BriefingPart.SCHEDULED]).isEqualTo(BriefingTemplate.scheduledLead(s))

        val only = scheduled(BriefingScheduled(missed = 1), BriefingFixtures.empty())
        assertThat(only.parts()).containsExactly(BriefingPart.SCHEDULED)
        assertThat(BriefingTemplate.write(only).headline).isEqualTo("Scheduled releases on ${only.primaryDomain}").isNotEqualTo(BriefingTemplate.CLEAN_HEADLINE)
    }

    /**
     * Batch B review: the fixtures carry no schedule, so comparing a fixture with itself proved nothing. These literals are the
     * pre-scheduling template's words (its diff in this branch only adds lines), so a schedule-free briefing is pinned as it was.
     */
    @Test
    fun `every briefing without a schedule reads as it did before scheduling, pinned to its rendered words`() {
        for ((name, f) in cases()) {
            assertThat(f.scheduled).describedAs(name).isEqualTo(BriefingScheduled.NONE)
            assertThat(f.parts()).describedAs(name).doesNotContain(BriefingPart.SCHEDULED)
            val text = BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), emailLinks, "Radar", "a@example.test").text
            assertThat(text).describedAs(name).doesNotContain("Coming up").doesNotContain("waiting for you:").doesNotContain("(waiting for you)").doesNotContain("Scheduled releases")
        }
        val propose = BriefingFixtures.proposeOnly()
        assertThat(BriefingEmail.render(propose, BriefingTemplate.write(propose), emptyMap(), emailLinks, "Radar", "a@example.test").text).isEqualTo(
            """
            1 thing to decide

            From the scan of 21 October 2026.

            1 proposal is waiting for your decision. Nothing happens until you approve one in the app.

            1. Release a Business Standard licence on a seat with no activity for 94 days (13.80 EUR a month, at renewal if you renew for fewer licences)
              Review in the app: https://app.test/p/00000000-0000-0000-0000-000000000042

            Open the app: https://app.test/home

            — Radar

            You're getting this because the weekly briefing is on for example.test.
            I change nothing without your approval, and I log every change.
            Settings: https://app.test/s
            Stop these emails: https://app.test/u
            """.trimIndent() + "\n",
        )
        val everything = BriefingTemplate.write(BriefingFixtures.everything(PlanType.FLEXIBLE, renewal))
        assertThat(everything.headline).isEqualTo("916.90 EUR a month on 60 seats nobody has used in 90 days")
        assertThat(everything.leads).containsExactlyEntriesOf(
            linkedMapOf(
                BriefingPart.NUMBER to "You're paying 916.90 EUR a month for 60 seats with no activity in 90 days, 1 of them you've asked me to ignore. " +
                    "2 of them hold a licence we could not price. On the Flexible plan that saving starts the cycle after the licences are released.",
                BriefingPart.CHANGES to "Since the scan on 14 October 2026: 2 seats became inactive, 1 seat returned to activity, 1 licence released, 1 new user, " +
                    "1 user gone, 1 new admin role, 2 accounts started forwarding mail outside the domain.",
                BriefingPart.PROPOSE to "2 proposals are waiting for your decision. Nothing happens until you approve one in the app.",
                BriefingPart.WATCH to "Worth watching: 4 seats likely unused by renewal, 1 licence never used, 3 accounts without 2-step verification, " +
                    "2 admin roles. Renewal in 40 days.",
            ),
        )
    }

    @Test
    fun `with names on each row is named, five at most then how many more, and with names off only the counts`() {
        val rows = List(7) { row(on = dec15.plusDays(it.toLong())) }
        val s = BriefingScheduled(dueThisWeek = 7, firstDue = dec15, rows = rows)
        val f = scheduled(s, BriefingFixtures.empty())
        val labels = rows.mapIndexed { i, r -> r.id to "person$i@example.test" }.toMap()
        val named = BriefingEmail.render(f, BriefingTemplate.write(f), labels, emailLinks, "Radar", "a@example.test").text
        assertThat(named).contains("Coming up: 7 releases scheduled this week, the first on Tuesday 15 December.")
            .contains("person0@example.test: Business Standard on Tuesday 15 December")
            .contains("person4@example.test: Business Standard on Saturday 19 December")
            .doesNotContain("person5@example.test").contains("and 2 more")
        val unnamed = BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), emailLinks, "Radar", "a@example.test").text
        assertThat(unnamed).contains("Coming up: 7 releases scheduled this week").doesNotContain("@example.test:").doesNotContain("and 2 more")
        val noSku = scheduled(BriefingScheduled(missed = 1, rows = listOf(row(sku = null))), BriefingFixtures.empty())
        assertThat(BriefingEmail.render(noSku, BriefingTemplate.write(noSku), mapOf(noSku.scheduled.rows.single().id to "x@example.test"), emailLinks, "Radar", "a@example.test").text)
            .contains("x@example.test: a licence on Tuesday 15 December")
        assertThat(named.lines().filter { it.contains(": Business Standard on ") }).describedAs("never a figure in this part").hasSize(5).noneMatch { it.contains("EUR") }
    }

    @Test
    fun `a named suspension says suspension, not a licence, and a held row says it waits for the admin`() {
        val suspension = row(sku = null, kind = ProposalKind.SUSPEND_USER, on = dec15.plusDays(1))
        val missed = row(held = true)
        val due = row(on = dec15.plusDays(2))
        val s = BriefingScheduled(dueThisWeek = 2, firstDue = dec15.plusDays(1), missed = 1, allReleases = false, rows = listOf(missed, suspension, due))
        val f = scheduled(s, BriefingFixtures.empty())
        val labels = mapOf(missed.id to "m@example.test", suspension.id to "s@example.test", due.id to "d@example.test")
        val text = BriefingEmail.render(f, BriefingTemplate.write(f), labels, emailLinks, "Radar", "a@example.test").text
        assertThat(text).contains("m@example.test: Business Standard on Tuesday 15 December (waiting for you)")
            .contains("s@example.test: suspension on Wednesday 16 December")
            .contains("d@example.test: Business Standard on Thursday 17 December")
            .doesNotContain("s@example.test: a licence")
        assertThat(text.lines().filter { it.contains("(waiting for you)") }).describedAs("only the held row").hasSize(1)
    }
}
