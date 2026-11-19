package com.licencereclaim.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

class BriefingEmailTest {
    private val links = BriefingEmail.Links(
        home = "https://app.test/", proposal = { "https://app.test/proposals/$it" },
        unsubscribe = "https://app.test/unsub/abc", settings = "https://app.test/settings",
    )

    private fun render(f: BriefingFacts, labels: Map<UUID, String> = emptyMap()) =
        BriefingEmail.render(f, BriefingTemplate.write(f), labels, links, "Radar", "admin@example.test")

    @Test
    fun `the subject says first look for a sample and weekly otherwise`() {
        val weekly = render(BriefingFixtures.priced())
        assertThat(weekly.subject).isEqualTo("Your weekly briefing for example.test: 916.90 EUR a month on 60 seats nobody has used in 90 days")
        assertThat(render(BriefingFixtures.priced().copy(sample = true)).subject).startsWith("A first look at example.test: ")
    }

    @Test
    fun `the first briefing after upgrade says why it came`() {
        val f = BriefingFixtures.priced()
        assertThat(render(f.copy(cameOnWithSubscription = true)).text)
            .contains("You're getting this because the weekly briefing came on with your subscription for example.test.")
        assertThat(render(f).text).contains("You're getting this because the weekly briefing is on for example.test.")
    }

    @Test
    fun `the email says which scan it comes from, right after the headline, outside the model's words`() {
        val f = BriefingFixtures.priced()
        val mail = render(f)
        val line = "From the scan of ${f.scanOn.format(com.licencereclaim.savings.SavingsLabels.longDate)}."
        assertThat(mail.text.lines().filter { it.isNotBlank() }.take(2)).containsExactly(BriefingTemplate.write(f).headline, line)
        assertThat(mail.html).contains("</h2><p>$line</p>")
    }

    @Test
    fun `a scan that could not judge every seat says so right under its date, in a clean email too`() {
        val f = BriefingFixtures.empty().copy(unknownSeats = 3)
        val mail = render(f)
        assertThat(mail.subject).isEqualTo("Your weekly briefing for example.test: I could not judge 3 seats on this scan")
        assertThat(mail.text.lines().filter { it.isNotBlank() }.take(3)).containsExactly(
            "I could not judge 3 seats on this scan", BriefingEmail.scanLine(f.scanOn), BriefingTemplate.coverageNote(f),
        )
        assertThat(mail.text).doesNotContain(BriefingTemplate.CLEAN_HEADLINE)
        assertThat(render(BriefingFixtures.priced()).text).doesNotContain("may change after")
    }

    @Test
    fun `the paused notice says how old the scan is and how to restart, with the usual footer`() {
        val mail = BriefingEmail.pausedNotice("example.test", java.time.LocalDate.of(2026, 10, 5), links, "Radar", "admin@example.test")
        assertThat(mail.subject).isEqualTo("Weekly rescans are paused for example.test")
        assertThat(mail.text).contains(
            "The latest scan of example.test is from 5 October 2026. Weekly rescans pause after 90 days without a visit to the app, " +
                "when they are switched off on the History page, or when Google stops accepting the connection. " +
                "Open the app to run a scan, and I'll pick the weekly briefing up from the next one.",
        ).contains("Stop these emails: https://app.test/unsub/abc").doesNotContain("--")
        assertThat(mail.headers["List-Unsubscribe"]).isEqualTo("<https://app.test/unsub/abc>")
    }

    @Test
    fun `the renewal notice says why it quotes no figure, an old scan or a fresh one with none`() {
        val renewal = java.time.LocalDate.of(2026, 12, 2)
        val today = java.time.LocalDate.of(2026, 11, 2)
        val scanOn = java.time.LocalDate.of(2026, 11, 1)
        val stale = BriefingEmail.renewalNotice("example.test", renewal, today, scanOn, links, "Radar", "admin@example.test", stale = true)
        assertThat(stale.text).contains("The latest scan of example.test is from 1 November 2026, too old to quote figures from, so this reminder has none. Open the app to run a scan.")
        val fresh = BriefingEmail.renewalNotice("example.test", renewal, today, scanOn, links, "Radar", "admin@example.test", stale = false)
        assertThat(fresh.text)
            .contains("The latest scan of example.test, from 1 November 2026, has no savings figure to quote, so this reminder has none. Open the app to run a scan.")
            .doesNotContain("too old")
        assertThat(fresh.subject).isEqualTo(stale.subject)
        assertThat(BriefingEmail.renewalNotice("example.test", renewal, today, null, links, "Radar", "admin@example.test", stale = false).text)
            .contains("The latest scan of example.test has no savings figure to quote, so this reminder has none.")
    }

    @Test
    fun `each routine names itself in the subject and in why the email came`() {
        fun mail(f: BriefingFacts, r: RoutineKind) = BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), links, "Radar", "admin@example.test", r)
        val changes = mail(BriefingFixtures.priced(), RoutineKind.CHANGES)
        assertThat(changes.subject).isEqualTo("What changed on example.test: 916.90 EUR a month on 60 seats nobody has used in 90 days")
        assertThat(changes.text).contains("You're getting this because change emails are on for example.test.")
        // The changes-only headline is the prefix itself: said once.
        assertThat(mail(BriefingFixtures.changesOnly(), RoutineKind.CHANGES).subject).isEqualTo("What changed on example.test")
        assertThat(mail(BriefingFixtures.priced(), RoutineKind.MONTHLY_SAVINGS_STATEMENT).subject).startsWith("Your monthly savings statement for example.test: ")
        assertThat(mail(BriefingFixtures.priced(), RoutineKind.RENEWAL_COUNTDOWN).text).contains("because the renewal countdown is on for example.test.")
        assertThat(mail(BriefingFixtures.priced(), RoutineKind.WEEKLY_BRIEFING).text).contains("because the weekly briefing is on for example.test.")
    }

    @Test
    fun `with more open proposals than lines, the email says the full count and lists the biggest five`() {
        val mail = render(BriefingFixtures.manyProposals(113))
        assertThat(mail.subject).isEqualTo("Your weekly briefing for example.test: 113 things to decide")
        assertThat(mail.text).contains("113 proposals are waiting for your decision; here are the 5 biggest. Nothing happens until you approve one in the app.")
        assertThat(mail.text.lines().filter { it.matches(Regex("\\d+\\. .*")) }).hasSize(BriefingFactsBuilder.MAX_PROPOSALS)
    }

    @Test
    fun `each proposal line carries its link and the next step`() {
        val f = BriefingFixtures.everything()
        val mail = render(f)
        for ((i, p) in f.proposals.withIndex()) {
            assertThat(mail.text).contains("${i + 1}. ${p.description}").contains("Review in the app: https://app.test/proposals/${p.id}")
            assertThat(mail.html).contains("<a href=\"https://app.test/proposals/${p.id}\">Review in the app</a>")
        }
        assertThat(mail.text).contains("(13.80 EUR a month, at renewal if you renew for fewer licences)")
    }

    @Test
    fun `a label leads the line only when given`() {
        val f = BriefingFixtures.everything()
        val id = f.proposals.first().id
        assertThat(render(f, mapOf(id to "Seat 4")).text).contains("1. Seat 4: ${f.proposals.first().description}")
        assertThat(render(f).text).doesNotContain("Seat 4").doesNotContain("1.  ").doesNotContain(": Release")
    }

    @Test
    fun `without labels the body names nobody and holds no at sign`() {
        val mail = render(BriefingFixtures.everything())
        assertThat(mail.to).isEqualTo("admin@example.test")
        assertThat(mail.text).doesNotContain("@")
        assertThat(mail.html).doesNotContain("@")
    }

    @Test
    fun `unsubscribe headers, footer and no double hyphen`() {
        val mail = render(BriefingFixtures.everything())
        assertThat(mail.headers).containsEntry("List-Unsubscribe", "<https://app.test/unsub/abc>")
            .containsEntry("List-Unsubscribe-Post", "List-Unsubscribe=One-Click")
        assertThat(mail.text).contains("Stop these emails: https://app.test/unsub/abc").contains("I change nothing without your approval, and I log every change.").contains("\u2014 Radar")
        assertThat(mail.text).doesNotContain("--")
        assertThat(mail.html).doesNotContain("--")
    }

    @Test
    fun `the sample says why it came and how to get more`() {
        val mail = render(BriefingFixtures.priced().copy(sample = true))
        assertThat(mail.text).contains("This is the one sample briefing I send after a first scan of example.test. You can turn the weekly briefing on or off in Settings.").doesNotContain("switch it on")
    }

    @Test
    fun `the estimate note appears once, only when a list price fed a figure`() {
        val note = com.licencereclaim.savings.SavingsLabels.listPriceNote(com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT)
        assertThat(render(BriefingFixtures.priced()).text.split(note)).hasSize(2)
        assertThat(render(BriefingFixtures.priced()).text.lowercase().split("list price")).hasSize(2)
        assertThat(render(BriefingFixtures.empty()).text).doesNotContain("list price")
    }

    @Test
    fun `the figure says when it is realised`() {
        fun line(r: Realisable) = render(BriefingFixtures.priced().copy(proposals = listOf(BriefingFixtures.proposal(realisable = r)))).text
        assertThat(line(Realisable.NOW)).contains("(13.80 EUR a month)")
        assertThat(line(Realisable.AT_RENEWAL)).contains("(13.80 EUR a month, at renewal if you renew for fewer licences)")
        assertThat(line(Realisable.UNKNOWN_PLAN)).contains("(13.80 EUR a month, if you're on the Flexible plan)")
    }

    @Test
    fun `a figure carries its own currency, whatever the tenant's is now`() {
        val p = BriefingFixtures.proposal().copy(currency = com.licencereclaim.money.Currency.EUR)
        val usd = BriefingFixtures.priced(currency = com.licencereclaim.money.Currency.USD).copy(proposals = listOf(p), openProposalCount = 1)
        assertThat(render(usd).text).contains("(13.80 EUR a month, at renewal if you renew for fewer licences)").doesNotContain("13.80 USD")
    }

    @Test
    fun `a label is escaped in the html`() {
        val f = BriefingFixtures.proposeOnly()
        val mail = render(f, mapOf(f.proposals.first().id to "<b>Seat</b>"))
        assertThat(mail.html).contains("&lt;b&gt;Seat&lt;/b&gt;").doesNotContain("<b>Seat")
    }

    @Test
    fun `html is escaped`() {
        val mail = render(BriefingFixtures.priced().copy(primaryDomain = "a<b>.test"))
        assertThat(mail.html).contains("a&lt;b&gt;.test").doesNotContain("a<b>")
    }

    private val STEP = "choose \"Auto-renew my contract with fewer licenses\" under Billing and bring your user count down"

    private fun countdown(f: BriefingFacts) =
        BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), links, "Radar", "admin@example.test", RoutineKind.RENEWAL_COUNTDOWN)

    private fun in30Days(f: BriefingFacts = BriefingFixtures.priced()) = f.copy(watch = f.watch.copy(daysToRenewal = 30))

    @Test
    fun `the renewal countdown leads with the date, the figure and the step, above the usual briefing`() {
        val f = in30Days()
        val lead = "Your annual plan renews on 1 March 2027. Releasing what I found could save up to 916.90 EUR a month from that day (estimate). " +
            "To lower the bill, $STEP before it renews."
        val mail = countdown(f)
        assertThat(mail.text.lines().filter { it.isNotBlank() }.take(4))
            .containsExactly(BriefingTemplate.write(f).headline, BriefingEmail.scanLine(f.scanOn), lead, BriefingTemplate.lead(BriefingPart.NUMBER, f))
        assertThat(mail.html).contains(lead.replace("\"", "&quot;"))
        // The figure's tag is the briefing's own: the list-price note closes the email as it always does.
        assertThat(mail.text).contains(com.licencereclaim.savings.SavingsLabels.listPriceNote(f.planType))
    }

    @Test
    fun `a declared figure carries no estimate tag, and no figure is no claim`() {
        assertThat(countdown(in30Days().copy(figureEstimated = false)).text).contains("up to 916.90 EUR a month from that day.").doesNotContain("(estimate)")
        for (f in listOf(in30Days().copy(realisableAtRenewalMinor = null), in30Days().copy(realisableAtRenewalMinor = 0))) {
            assertThat(countdown(f).text).contains("renews on 1 March 2027. To lower the bill, $STEP before it renews.").doesNotContain("could save")
        }
    }

    @Test
    fun `the lead states the date alone, since a retry can send it days after it was queued`() {
        val leads = listOf(0L, 1L, 30L).map { n -> BriefingTemplate.renewalLead(BriefingFixtures.priced().let { it.copy(watch = it.watch.copy(daysToRenewal = n)) })!! }
        assertThat(leads.toSet()).describedAs("whatever the days left when it was queued").hasSize(1)
        assertThat(leads.first()).contains("renews on 1 March 2027.").contains("$STEP before it renews.")
            .doesNotContain("today").doesNotContain("tomorrow").doesNotContain(" in ").doesNotContain(" days").doesNotContain("before that day")
    }

    @Test
    fun `only the renewal countdown has the lead, and only where a renewal is known`() {
        val f = in30Days()
        assertThat(render(f).text).doesNotContain("Your annual plan renews")
        assertThat(BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), links, "Radar", "a@example.test", RoutineKind.CHANGES).text).doesNotContain("Your annual plan renews")
        assertThat(countdown(f.copy(sample = true)).text).doesNotContain("Your annual plan renews")
        // Frozen facts of a plan that is not annual, or with no date or no days: nothing is claimed about a renewal.
        assertThat(countdown(in30Days(BriefingFixtures.priced(com.licencereclaim.savings.PlanType.FLEXIBLE, null))).text).doesNotContain("Your annual plan renews")
        assertThat(countdown(in30Days(BriefingFixtures.priced(com.licencereclaim.savings.PlanType.UNKNOWN))).text).doesNotContain("Your annual plan renews")
        assertThat(countdown(in30Days(BriefingFixtures.priced(renewalDate = null))).text).doesNotContain("Your annual plan renews")
        assertThat(countdown(BriefingFixtures.priced()).text).describedAs("days left unknown").doesNotContain("Your annual plan renews")
    }

    @Test
    fun `a renewal is not filed under nothing needs your attention`() {
        val f = in30Days(BriefingFixtures.empty())
        val mail = countdown(f)
        assertThat(mail.subject).isEqualTo("Your renewal countdown for example.test")
        assertThat(mail.text.lines().first()).isEqualTo("Your renewal countdown for example.test")
        assertThat(mail.text).doesNotContain(BriefingTemplate.CLEAN_HEADLINE).contains("Your annual plan renews on 1 March 2027.")
        // The weekly email of the same facts still says it.
        assertThat(render(f).text).contains(BriefingTemplate.CLEAN_HEADLINE)
    }

    @Test
    fun `the lead is never the model's, whatever the model wrote`() {
        val f = in30Days()
        val model = BriefingText("Model headline", mapOf(BriefingPart.NUMBER to "Model lead."))
        val mail = BriefingEmail.render(f, model, emptyMap(), links, "Radar", "admin@example.test", RoutineKind.RENEWAL_COUNTDOWN)
        assertThat(mail.text).contains("Model lead.").contains("Your annual plan renews on 1 March 2027.")
    }

    private fun quiet(open: Int = 0, total: Long? = open * 1440L) = BriefingFixtures.priced().copy(
        quiet = true, quietSince = java.time.LocalDate.of(2026, 11, 2),
        proposals = List(minOf(open, BriefingFactsBuilder.MAX_PROPOSALS)) { BriefingFixtures.proposal(1440).copy(id = UUID.randomUUID()) },
        openProposalCount = open, openProposalsMonthlyMinor = total.takeIf { open > 0 },
    )

    @Test
    fun `a quiet briefing is short`() {
        val mail = render(quiet(3))
        assertThat(mail.text).contains("Nothing changed since 2 November.")
            .contains("3 proposals worth 43.20 EUR a month are still waiting in the app.")
            .doesNotContain("You're paying").doesNotContain("•")
        assertThat(mail.subject).isEqualTo("A quiet week on example.test")
        assertThat(render(quiet(0)).text).doesNotContain("still waiting")
    }

    @Test
    fun `a quiet briefing on a partial scan keeps the coverage note`() {
        assertThat(render(quiet().copy(unknownSeats = 4)).text).contains("I could not judge 4 seats on this scan")
    }

    @Test
    fun `the quiet waiting sentence states the figure over every open proposal, or none`() {
        assertThat(render(quiet(7, 7 * 1440L)).text).contains("7 proposals worth 100.80 EUR a month are still waiting in the app.")
        assertThat(render(quiet(2, null)).text).contains("2 proposals are still waiting in the app.").doesNotContain("worth")
        assertThat(render(quiet(1)).text).contains("1 proposal worth 14.40 EUR a month is still waiting in the app.")
        assertThat(render(quiet(1, null)).text).contains("1 proposal is still waiting in the app.")
    }

    @Test
    fun `a quiet briefing in html has the headline, the unchanged line and the waiting link`() {
        val html = render(quiet(3)).html
        assertThat(html).contains("<h2 style=\"font-size:18px\">A quiet week on example.test</h2>")
            .contains("<p>Nothing changed since 2 November.</p>")
            .contains("still waiting in the app. <a href=\"https://app.test/\">Review in the app</a></p>")
    }

    private fun withLinks(l: BriefingEmail.Links, f: BriefingFacts, labels: Map<UUID, String> = emptyMap()) =
        BriefingEmail.render(f, BriefingTemplate.write(f), labels, l, "Radar", "admin@example.test")

    private val confirmLinks = links.copy(confirm = { "https://app.test/agent/a?t=$it&x=1" })

    @Test
    fun `with confirm links each approvable line links to its confirm page`() {
        val review = BriefingFixtures.proposal().copy(id = UUID.randomUUID(), kind = ProposalKind.REVIEW)
        val f = BriefingFixtures.proposeOnly().copy(proposals = listOf(BriefingFixtures.proposal(), review), openProposalCount = 2)
        val mail = withLinks(confirmLinks, f)
        assertThat(mail.text).contains("Approve or decline: https://app.test/agent/a?t=${f.proposals[0].id}&x=1")
        assertThat(mail.text).contains("Review in the app: https://app.test/proposals/${review.id}")
        assertThat(mail.text).doesNotContain("agent/a?t=${review.id}")
    }

    @Test
    fun `lines are numbered`() {
        val f = BriefingFixtures.proposeOnly().copy(proposals = listOf(BriefingFixtures.proposal(), BriefingFixtures.proposal().copy(id = UUID.randomUUID())), openProposalCount = 2)
        val id = f.proposals[0].id
        val mail = render(f, mapOf(id to "alex@example.com"))
        assertThat(mail.text).contains("1. alex@example.com: Release a Business Standard licence")
        assertThat(mail.text).contains("\n2. Release a Business Standard licence")
    }

    @Test
    fun `the batch line states the count and the figure`() {
        val f = BriefingFixtures.proposeOnly().copy(planType = com.licencereclaim.savings.PlanType.FLEXIBLE)
        val batch = BriefingEmail.BatchLink("https://app.test/agent/a?t=B&y=2", 23, 33120, com.licencereclaim.money.Currency.EUR)
        val mail = withLinks(confirmLinks.copy(batch = batch), f)
        assertThat(mail.text).contains("Approve all 23 licence releases (331.20 EUR a month)\n  Open: https://app.test/agent/a?t=B&y=2")
        assertThat(mail.text.indexOf("Approve all")).isGreaterThan(mail.text.indexOf("1. "))
        assertThat(mail.html).contains("<a href=\"https://app.test/agent/a?t=B&amp;y=2\">Open</a>")
        val noFigure = withLinks(confirmLinks.copy(batch = batch.copy(monthlyMinor = null)), f)
        assertThat(noFigure.text).contains("Approve all 23 licence releases\n")
    }

    @Test
    fun `the batch figure carries the plan's qualifier on an annual or undeclared plan`() {
        val batch = BriefingEmail.BatchLink("https://app.test/agent/a?t=B", 2, 2880, com.licencereclaim.money.Currency.EUR)
        val annual = withLinks(confirmLinks.copy(batch = batch), BriefingFixtures.proposeOnly().copy(planType = com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT))
        assertThat(annual.text).contains("Approve all 2 licence releases (28.80 EUR a month, at renewal if you renew for fewer licences)\n")
        val unknown = withLinks(confirmLinks.copy(batch = batch), BriefingFixtures.proposeOnly().copy(planType = com.licencereclaim.savings.PlanType.UNKNOWN))
        assertThat(unknown.text).contains("Approve all 2 licence releases (28.80 EUR a month, if you're on the Flexible plan)\n")
    }

    // Ruling 197: an add-on's own plan is unknown; its line and its part of a sum never take the Workspace plan's words.
    @Test
    fun `an add-on release's figure states the add-on's own condition on every plan, a Workspace one beside it its plan's`() {
        val addOn = BriefingFixtures.proposal(monthlyMinor = 1000, realisable = Realisable.UNKNOWN_PLAN).copy(id = UUID.randomUUID(), skuName = "AppSheet Enterprise Standard", addOn = true)
        fun mail(plan: com.licencereclaim.savings.PlanType, ws: Realisable) =
            render(BriefingFixtures.priced(plan).copy(proposals = listOf(BriefingFixtures.proposal(realisable = ws), addOn), openProposalCount = 2)).text
        for ((plan, ws) in listOf(
            com.licencereclaim.savings.PlanType.FLEXIBLE to "(13.80 EUR a month)",
            com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT to "(13.80 EUR a month, at renewal if you renew for fewer licences)",
            com.licencereclaim.savings.PlanType.UNKNOWN to "(13.80 EUR a month, if you're on the Flexible plan)",
        )) {
            val text = mail(plan, ProposalRules.realisable(plan, 1380))
            assertThat(text).describedAs(plan.name).contains("(10.00 EUR a month, if the add-on is billed flexibly)").contains(ws)
            assertThat(text.lines().single { "10.00" in it }).describedAs(plan.name).doesNotContain("Flexible plan").doesNotContain("at renewal")
        }
    }

    @Test
    fun `the batch figure states add-on releases apart from the plan's qualifier`() {
        val mixed = BriefingEmail.BatchLink("https://app.test/agent/a?t=B", 3, 3880, com.licencereclaim.money.Currency.EUR, addOnMonthlyMinor = 1000, addOns = 1)
        fun line(plan: com.licencereclaim.savings.PlanType, b: BriefingEmail.BatchLink) =
            withLinks(confirmLinks.copy(batch = b), BriefingFixtures.proposeOnly().copy(planType = plan)).text.lines().single { it.startsWith("Approve all") }
        assertThat(line(com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT, mixed)).isEqualTo(
            "Approve all 3 licence releases (28.80 EUR a month, at renewal if you renew for fewer licences, plus 10.00 EUR a month on an add-on, if it is billed flexibly)",
        )
        assertThat(line(com.licencereclaim.savings.PlanType.FLEXIBLE, mixed))
            .isEqualTo("Approve all 3 licence releases (28.80 EUR a month, plus 10.00 EUR a month on an add-on, if it is billed flexibly)")
        val onlyAddOns = mixed.copy(count = 2, monthlyMinor = 2000, addOnMonthlyMinor = 2000, addOns = 2)
        assertThat(line(com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT, onlyAddOns))
            .isEqualTo("Approve all 2 licence releases (20.00 EUR a month, if the add-ons are billed flexibly)")
    }

    private fun doneOnly(estimated: Boolean, unpriced: Int = 0) = BriefingFixtures.empty().copy(
        done = BriefingDone(BriefingAmount(2, 2880, unpriced, estimated), 0, 0, null, java.time.LocalDate.of(2026, 11, 2)),
    )

    @Test
    fun `a list-price estimate in the done figure brings the list-price note`() {
        val note = com.licencereclaim.savings.SavingsLabels.listPriceNote(com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT)
        assertThat(doneOnly(estimated = true).figureEstimated).isFalse()
        assertThat(render(doneOnly(estimated = true)).text).contains("(28.80 EUR a month").contains(note)
        assertThat(render(doneOnly(estimated = false)).text).doesNotContain(note)
        // No figure is stated beside an unpriced release, so no note is owed for one.
        assertThat(render(doneOnly(estimated = true, unpriced = 1)).text).doesNotContain(note).doesNotContain("28.80")
    }

    @Test
    fun `with names off the hint is shown once, and no confirm link`() {
        val mail = withLinks(links.copy(namesHint = true), BriefingFixtures.proposeOnly())
        val hint = "To approve straight from this email, turn on names in email in Settings."
        assertThat(mail.text.windowed(hint.length).count { it == hint }).isEqualTo(1)
        assertThat(mail.text).contains("Settings: https://app.test/settings").doesNotContain("agent/a?t=")
        assertThat(render(BriefingFixtures.proposeOnly()).text).doesNotContain(hint)
    }

    @Test
    fun `the PROPOSE lead no longer says only in the app when links are present`() {
        val f = BriefingFixtures.proposeOnly()
        assertThat(BriefingTemplate.lead(BriefingPart.PROPOSE, f)).endsWith("Nothing happens until you approve one in the app.")
        assertThat(BriefingTemplate.lead(BriefingPart.PROPOSE, f.copy(approveFromEmail = true))).endsWith("Nothing happens until you approve one.")
        assertThat(f.copy(approveFromEmail = true).stable().approveFromEmail).isFalse()
    }

    @Test
    fun `HTML escapes the link labels and urls`() {
        val mail = withLinks(confirmLinks, BriefingFixtures.proposeOnly())
        assertThat(mail.html).contains("&amp;x=1\">Approve or decline</a>").doesNotContain("&x=1")
    }
}
