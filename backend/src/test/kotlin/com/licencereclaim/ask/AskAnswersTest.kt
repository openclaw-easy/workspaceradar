package com.licencereclaim.ask

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalRules
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.ask.AskFixtures.finding
import com.licencereclaim.ask.AskFixtures.proposal
import com.licencereclaim.ask.AskFixtures.scan
import com.licencereclaim.ask.AskFixtures.seat
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AskAnswersTest {
    @Test
    fun `parts sum only the tenant's currency and name a mixed figure`() {
        val lines = listOf(
            AskAnswers.Priced(1000, Currency.EUR, PriceProvenance.ADMIN_DECLARED),
            AskAnswers.Priced(500, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE),
            AskAnswers.Priced(700, Currency.USD, PriceProvenance.ADMIN_DECLARED),
            AskAnswers.Priced(null, Currency.EUR, PriceProvenance.UNPRICED),
        )
        val parts = AskAnswers.parts(lines, Currency.EUR)
        assertThat(parts).isEqualTo(mapOf(AskProvenance.ADMIN_DECLARED to 1000L, AskProvenance.LIST_PRICE_ESTIMATE to 500L))
        val f = AskAnswers.money(parts, Currency.EUR, "the idle figure, scan of 19 November 2026")!!
        assertThat(f.value).isEqualTo(1500)
        assertThat(f.provenance).describedAs("any list part makes it an estimate").isEqualTo(AskProvenance.LIST_PRICE_ESTIMATE)
        assertThat(f.label).isEqualTo("your rates and list prices")
        assertThat(f.line).isEqualTo("15.00 EUR a month · your rates and list prices · the idle figure, scan of 19 November 2026")
        assertThat(AskAnswers.money(emptyMap(), Currency.EUR, "x")).describedAs("nothing priced is no figure, never zero").isNull()
    }

    @Test
    fun `a count figure is counted and says its noun`() {
        val f = AskAnswers.count(5, "seat", "seats", "People, Idle, scan of 19 November 2026")
        assertThat(f.unit).isEqualTo(AskUnit.COUNT)
        assertThat(f.provenance).isEqualTo(AskProvenance.MEASURED)
        assertThat(f.line).isEqualTo("5 seats · counted · People, Idle, scan of 19 November 2026")
        assertThat(AskAnswers.count(1, "seat", "seats", "s").line).startsWith("1 seat ·")
    }

    @Test
    fun `items are capped at five and the rest counted`() {
        val items = (1..8).map { AskItem("user$it@example.test") }
        val a = AskAnswers.answer(AskQuestion.SAVINGS_WHEN, AskState.ANSWERED, "s", items = items)
        assertThat(a.items.map { it.label }).containsExactly(
            "user1@example.test", "user2@example.test", "user3@example.test", "user4@example.test", "user5@example.test",
        )
        assertThat(a.moreCount).isEqualTo(3)
        assertThat(AskAnswers.answer(AskQuestion.SAVINGS_WHEN, AskState.ANSWERED, "s", items = items.take(5)).moreCount).isZero()
    }

    @Test
    fun `more than 200 releases offers the first 200, and only open releases are offered`() {
        val f = finding(FindingKind.DORMANT_SEAT, seat(1))
        val many = (1..201).map { proposal(ProposalKind.RELEASE_LICENCE, seat(it), listOf(f), sku = "1010020028") }
        val step = AskAnswers.approveStep(many, scan())!!
        assertThat(step.kind).isEqualTo(AskStepKind.APPROVE_ALL)
        assertThat(step.label).isEqualTo("Review the first 200 releases")
        assertThat(step.proposalIds).describedAs("one past the cap, so the client can tell more than 200").hasSize(201)
        assertThat(AskAnswers.approveStep(many.take(200), scan())!!.proposalIds).hasSize(200)
        assertThat(AskAnswers.approveStep(many.take(200), scan())!!.label).isEqualTo("Review the 200 releases")

        val review = proposal(ProposalKind.REVIEW, seat(1), listOf(f), about = FindingKind.DORMANT_SEAT)
        val approved = proposal(ProposalKind.RELEASE_LICENCE, seat(2), listOf(f), state = ProposalState.APPROVED)
        assertThat(AskAnswers.approveStep(listOf(review, approved), scan())).isNull()
    }

    @Test
    fun `with actions off the button scrolls to the proposals and approves nothing`() {
        val f = finding(FindingKind.DORMANT_SEAT, seat(1))
        val p = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(f), sku = "1010020028")
        val step = AskAnswers.approveStep(listOf(p), scan(actions = false))!!
        assertThat(step.kind).isEqualTo(AskStepKind.HOME)
        assertThat(step.label).isEqualTo("See the 1 release")
        assertThat(step.href).isEqualTo(AskAnswers.PROPOSALS_ANCHOR)
    }

    @Test
    fun `open proposals are told apart by the findings they rest on`() {
        val idle = finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(1))
        val addOn = finding(FindingKind.ADDON_ON_IDLE_SEAT, seat(1), sku = "1010380002")
        val gone = finding(FindingKind.USER_GONE, seat(2))
        val release = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(idle), sku = "1010020028")
        val addOnRelease = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(addOn), sku = "1010380002")
        val archive = proposal(ProposalKind.REVIEW, seat(1), listOf(idle), minor = null, about = FindingKind.SUSPENDED_STILL_LICENSED)
        val departed = proposal(ProposalKind.REVIEW, seat(2), listOf(gone), minor = null, about = FindingKind.USER_GONE)
        val open = OpenProposals(listOf(release, addOnRelease, archive, departed), listOf(idle, addOn, gone))
        assertThat(open.idleReleases()).containsExactly(release)
        assertThat(open.addOnReleases()).containsExactly(addOnRelease)
        assertThat(open.addOnRelease(seat(1), "1010380002")).isEqualTo(addOnRelease)
        assertThat(open.archivedUserReview(seat(1))).isEqualTo(archive)
        assertThat(archive.key).isEqualTo(ProposalRules.archiveReviewKey(seat(1)))
        assertThat(open.review(seat(2), FindingKind.USER_GONE)).isEqualTo(departed)
        assertThat(open.review(seat(1), FindingKind.USER_GONE)).isNull()
    }

    @Test
    fun `a release resting on an add-on finding is an add-on release only, as Home splits them`() {
        val idle = finding(FindingKind.DORMANT_SEAT, seat(1))
        val addOn = finding(FindingKind.ADDON_ON_IDLE_SEAT, seat(1), sku = "1010380002")
        val both = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(idle, addOn), sku = "1010380002")
        val done = proposal(ProposalKind.RELEASE_LICENCE, seat(2), listOf(idle), state = ProposalState.APPROVED)
        val open = OpenProposals(listOf(both, done), listOf(idle, addOn))
        assertThat(open.addOnReleases()).containsExactly(both)
        assertThat(open.idleReleases()).isEmpty()
        assertThat(open.idleRelease(seat(1))).isNull()
        assertThat(open.idleRelease(seat(2))).describedAs("only PROPOSED counts").isNull()
    }

    @Test
    fun `an answer it cannot judge is unknown and says so`() {
        val a = AskFixtures.honest(AskAnswers.unjudgeable(AskQuestion.CHEAPER_EDITION, scan()))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.sentence).isEqualTo("Radar cannot judge this on this scan.")
    }
}
