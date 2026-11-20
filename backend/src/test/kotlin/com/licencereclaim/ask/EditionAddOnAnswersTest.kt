package com.licencereclaim.ask

import com.licencereclaim.agent.AddOnWatchFacts
import com.licencereclaim.agent.AddOnWatchLine
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.ai.NotJudgedReason
import com.licencereclaim.ask.AskFixtures.JOB
import com.licencereclaim.ask.AskFixtures.finding
import com.licencereclaim.ask.AskFixtures.honest
import com.licencereclaim.ask.AskFixtures.proposal
import com.licencereclaim.ask.AskFixtures.scan
import com.licencereclaim.ask.AskFixtures.seat
import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.AddOnScanRecord
import com.licencereclaim.persistence.AiScanRecord
import com.licencereclaim.persistence.AiSeatRecord
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.BusinessEdition
import com.licencereclaim.savings.EditionCaveat
import com.licencereclaim.savings.EditionFit
import com.licencereclaim.savings.EditionFitState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class EditionAddOnAnswersTest {
    private val gb = 1024L

    private fun fit(
        state: EditionFitState, reason: String? = null, current: BusinessEdition? = BusinessEdition.STANDARD, target: BusinessEdition? = null,
        seats: Int = 13, kept: Int = seats, usedMb: Long? = 15_224_832, pool: Long? = null, vault: Boolean? = false, saving: Long? = null,
        provenance: PriceProvenance? = null, realisation: BankedRealisation = BankedRealisation.DEPENDS_ON_PLAN, caveats: List<EditionCaveat> = emptyList(),
    ) = EditionFit(state, reason, current, target, seats, usedMb, pool, vault, saving, provenance, realisation, caveats, kept)

    // ---- CHEAPER_EDITION ----

    @Test
    fun `a recommended edition says the saving, the card's facts, the timing and what to check`() {
        val f = fit(
            EditionFitState.RECOMMENDED, target = BusinessEdition.STARTER, seats = 40, kept = 34, usedMb = 160 * gb, pool = 40 * 30 * gb,
            saving = 23_120, provenance = PriceProvenance.ADMIN_DECLARED, realisation = BankedRealisation.AT_RENEWAL,
            caveats = listOf(EditionCaveat.NO_MEET_RECORDING, EditionCaveat.MEETINGS_OVER_100, EditionCaveat.NO_NOISE_CANCELLATION),
        )
        val a = EditionAddOnAnswers.cheaperEdition(scan(renewalDate = LocalDate.of(2027, 3, 31)), f)
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("Moving the whole domain from Business Standard to Business Starter would save about 231.20 EUR a month at your rates.")
        assertThat(a.notes).containsExactly(
            "Your domain uses 160 GB of storage; Business Starter includes 1.2 TB for 40 users.",
            "On your annual plan you can move to Business Starter at renewal on 31 March 2027, if you choose it when you renew.",
            "The saving counts the 34 seats left once the 6 already counted as idle or as shared mailboxes are removed.",
        )
        assertThat(a.itemsHeading).isEqualTo("Check before you switch:")
        assertThat(a.items.map { it.label }).containsExactly(
            "Nobody needs to record Meet calls (Starter can't).",
            "No meeting has more than 100 people (Starter's limit).",
            "You can do without Meet's noise cancellation.",
        )
        assertThat(a.next.single().href).isEqualTo("/home#edition-fit")
    }

    @Test
    fun `leaving Plus says nobody used Vault, and a missing price shows no saving`() {
        val plus = fit(EditionFitState.RECOMMENDED, current = BusinessEdition.PLUS, target = BusinessEdition.STANDARD, usedMb = 100 * gb, pool = 13 * 2 * gb * gb,
            saving = 1000, provenance = PriceProvenance.LIST_PRICE_ESTIMATE, realisation = BankedRealisation.NOW)
        val a = EditionAddOnAnswers.cheaperEdition(scan(), plus)
        assertThat(a.notes).contains("Nobody used Vault in the last six months.", "Moving the whole domain to Business Standard would save this from your next bill.")
        assertThat(a.figures.single().label).isEqualTo("list price")

        val unpriced = EditionAddOnAnswers.cheaperEdition(scan(), fit(EditionFitState.RECOMMENDED, target = BusinessEdition.STARTER))
        assertThat(unpriced.sentence).isEqualTo(
            "The whole domain would fit Business Starter's storage, but Radar cannot work out a saving from the prices it has for the two editions. Enter your rates for both in Settings to see one.",
        )
        assertThat(unpriced.figures).isEmpty()
    }

    @Test
    fun `an edition that stays, or that cannot be judged, says why in the engine's terms`() {
        fun say(f: EditionFit) = honest(EditionAddOnAnswers.cheaperEdition(scan(), f))
        assertThat(say(fit(EditionFitState.FITS_CURRENT, "STORAGE", kept = 7)).sentence)
            .isEqualTo("Your domain uses 14.5 TB of storage, more than a cheaper Business edition holds for 7 users with 20% to spare, so Business Standard stays.")
        assertThat(say(fit(EditionFitState.FITS_CURRENT, "VAULT_IN_USE", current = BusinessEdition.PLUS)).sentence)
            .isEqualTo("Someone used Vault in the last six months, and Vault needs Business Plus, so Plus stays.")
        assertThat(say(fit(EditionFitState.FITS_CURRENT, "NOT_CHEAPER")).sentence)
            .isEqualTo("A smaller edition would fit your storage, but it is not cheaper at the prices Radar has for your licences.")
        val storage = say(fit(EditionFitState.NOT_JUDGED, "STORAGE_UNKNOWN", usedMb = null))
        assertThat(storage.state).isEqualTo(AskState.UNKNOWN)
        assertThat(storage.sentence).isEqualTo("Radar could not read the domain's storage on this scan, so it cannot tell whether a smaller edition fits.")
        assertThat(say(fit(EditionFitState.NOT_JUDGED, "VAULT_UNKNOWN", current = BusinessEdition.PLUS)).sentence)
            .isEqualTo("Radar could not check Vault use on this scan, and leaving Plus depends on it.")
        assertThat(say(fit(EditionFitState.NOT_APPLICABLE, "NO_BUSINESS_EDITION", current = null)).sentence)
            .isEqualTo("Your domain is not on a Business edition, so Radar does not compare editions.")
        assertThat(say(fit(EditionFitState.NOT_APPLICABLE, "MIXED_EDITIONS", current = null)).sentence)
            .isEqualTo("Your accounts are on more than one edition, so the question is not about one edition for the whole domain.")
        assertThat(say(fit(EditionFitState.NOT_APPLICABLE, "CHEAPEST", current = BusinessEdition.STARTER)).sentence)
            .isEqualTo("Your domain is on Business Starter, the cheapest Business edition.")
        assertThat(say(fit(EditionFitState.NOT_APPLICABLE, "ALL_COUNTED")).sentence)
            .isEqualTo("Every seat is already counted as idle or as a shared mailbox, so no edition saving is left to count.")
        assertThat(say(fit(EditionFitState.FITS_CURRENT, "A_NEW_REASON")).state).isEqualTo(AskState.UNKNOWN)
        assertThat(say(fit(EditionFitState.FITS_CURRENT, "STORAGE")).next).describedAs("the card is on Home only when it recommends (ruling 279)").isEmpty()
        assertThat(EditionAddOnAnswers.cheaperEdition(scan(), null).state).describedAs("a scan before the check").isEqualTo(AskState.UNKNOWN)
    }

    @Test
    fun `storage is worded as the card words it, and the caveats are the card's own`() {
        assertThat(StorageText.format(500)).isEqualTo("500 MB")
        assertThat(StorageText.format(1536)).isEqualTo("1.5 GB")
        assertThat(StorageText.format(160 * gb)).isEqualTo("160 GB")
        assertThat(StorageText.format(2_621_440)).isEqualTo("2.5 TB")
        assertThat(StorageText.format(1_000 * gb + 512)).isEqualTo("1,000.5 GB")
        val card = File("../frontend/src/lib/edition.ts").readText()
        for (c in EditionCaveat.entries) assertThat(card).describedAs("$c").contains("\"${AskText.caveat(c)}\"")
    }

    // ---- GEMINI_NO_ACTIVITY ----

    private val window = Instant.parse("2026-10-20T00:00:00Z")
    private fun aiScan(assignments: Boolean = true, activity: Boolean? = true) = AiScanRecord(assignments, activity, null, window, Instant.parse("2026-11-19T00:00:00Z"), false, 0)
    private fun ai(n: Int, email: String, verdict: AiSeatVerdict, reason: NotJudgedReason? = null, minor: Long? = 2200, currency: Currency = Currency.EUR) =
        AiSeatRecord(seat(n), email, "101047", "1010470001", "Gemini Business", verdict, reason, 0, null, minor, currency,
            if (minor == null) PriceProvenance.UNPRICED else PriceProvenance.ADMIN_DECLARED)

    @Test
    fun `a free tenant is told the question is paid, and is shown nothing`() {
        val a = EditionAddOnAnswers.geminiLocked()
        assertThat(a.state).isEqualTo(AskState.LOCKED)
        assertThat(a.sentence).isEqualTo("Gemini licence use is part of the paid plan.")
        assertThat(a.figures).isEmpty()
        assertThat(a.items).isEmpty()
        assertThat(a.next.single().kind).isEqualTo(AskStepKind.UPGRADE)
        assertThat(a.next.single().label).isEqualTo("Upgrade")
    }

    @Test
    fun `an unread Gemini listing or log judges no one`() {
        assertThat(honest(EditionAddOnAnswers.gemini(scan(), GeminiInputs(null, emptyList()))).sentence)
            .isEqualTo("Radar could not read the Gemini licences on this scan.")
        val log = honest(EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(activity = false), listOf(ai(1, "bob@example.test", AiSeatVerdict.NOT_JUDGED, NotJudgedReason.ACTIVITY_UNAVAILABLE)))))
        assertThat(log.state).isEqualTo(AskState.UNKNOWN)
        assertThat(log.sentence).isEqualTo("Radar could not read Gemini activity on this scan, so it judges no one.")
        assertThat(EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(activity = false), emptyList())).sentence)
            .describedAs("no holder is a fact whatever the log").isEqualTo("Radar found no Gemini add-on licence on your accounts.")
    }

    @Test
    fun `people with no Gemini activity, what their licences cost, and who is not judged yet`() {
        val seats = listOf(
            ai(1, "bob@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS),
            ai(2, "alice@example.test", AiSeatVerdict.IN_USE),
            ai(3, "new@example.test", AiSeatVerdict.NOT_JUDGED, NotJudgedReason.FIRST_OBSERVATION),
        )
        val a = honest(EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), seats)))
        assertThat(a.state).isEqualTo(AskState.PARTIAL)
        assertThat(a.sentence).isEqualTo("1 of 3 people with a Gemini licence show no Gemini activity in Workspace apps since 20 October 2026.")
        assertThat(a.notes).containsExactly(
            "Their licence costs 22.00 EUR a month at your rates.",
            "NotebookLM and the Gemini app are not in this log.",
            "1 is not judged yet: Radar saw the licence for the first time on this scan.",
        )
        assertThat(a.items.single().detail).isEqualTo("Gemini Business · 22.00 EUR a month")
        assertThat(a.next.single().href).isEqualTo("/people/ai")
    }

    @Test
    fun `an unpriced Gemini licence is named, never summed, and all active is said only when all were judged`() {
        val unpriced = EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(ai(1, "bob@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS, minor = null))))
        assertThat(unpriced.notes.first()).isEqualTo("No price is set for Gemini Business; enter what you pay in Settings to see what they cost.")
        assertThat(unpriced.items.single().detail).isEqualTo("Gemini Business · no price set")

        val all = EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(ai(1, "a@example.test", AiSeatVerdict.IN_USE), ai(2, "b@example.test", AiSeatVerdict.IN_USE))))
        assertThat(all.state).isEqualTo(AskState.ANSWERED)
        assertThat(all.sentence).isEqualTo("All 2 people with a Gemini licence show Gemini activity in Workspace apps since 20 October 2026.")

        val some = honest(EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(ai(1, "a@example.test", AiSeatVerdict.IN_USE), ai(2, "b@example.test", AiSeatVerdict.NOT_JUDGED, NotJudgedReason.ASSIGNED_RECENTLY)))))
        assertThat(some.sentence).isEqualTo("Of the 1 person with a Gemini licence Radar could judge, all show Gemini activity in Workspace apps.")
        assertThat(some.notes).contains("1 is not judged yet: the licence was assigned recently.")

        val none = honest(EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(ai(1, "a@example.test", AiSeatVerdict.NOT_JUDGED, NotJudgedReason.ACCOUNT_TOO_NEW)))))
        assertThat(none.sentence).isEqualTo("Radar could not judge any of the 1 person with a Gemini licence yet.")
    }

    // ---- ADDONS_ON_IDLE ----

    private fun addOn(n: Int, sku: String, name: String, holder: String, minor: Long?, prov: PriceProvenance, days: Int? = null, lastScan: UUID = JOB) =
        AddOnWatchLine(
            finding(FindingKind.ADDON_ON_IDLE_SEAT, seat(n), sku = sku, details = mapOf("productId" to "x", "skuName" to name, "holder" to holder, "daysInactive" to days),
                lastScan = lastScan, lastSeen = Instant.parse("2026-11-12T09:00:00Z")),
            minor, prov,
        )

    private val emails = mapOf(seat(1) to "dormant1@example.test", seat(2) to "leaver@example.test", seat(3) to "small@example.test")
    private fun read(unread: Set<String> = emptySet(), notReadable: Set<String> = emptySet()) = AddOnScanRecord(true, unread, notReadable, 0, null)

    @Test
    fun `add-ons on idle accounts, priced only when every one is, and their releases and reviews`() {
        val lines = listOf(
            addOn(1, "1010380002", "AppSheet Enterprise Standard", "DORMANT", null, PriceProvenance.UNPRICED, days = 120),
            addOn(2, "1010330003", "Google Voice Starter", "SUSPENDED", null, PriceProvenance.UNPRICED),
            addOn(3, "Google-Vault", "Google Vault", "SUSPENDED", null, PriceProvenance.UNPRICED),
        )
        val review = proposal(ProposalKind.REVIEW, seat(3), listOf(lines[2].finding), sku = "Google-Vault", minor = null, about = FindingKind.ADDON_ON_IDLE_SEAT)
        val a = EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(notReadable = setOf("101005")), AddOnWatchFacts(lines), emails, OpenProposals(listOf(review), lines.map { it.finding })))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("3 add-on licences sit on suspended, archived or unused accounts.")
        assertThat(a.notes).containsExactly(
            "Set a price for each in Settings to see what they cost.",
            "Archived User and Vault Former Employee licences are meant for such accounts and are not counted.",
        )
        assertThat(a.items.map { it.label }).containsExactly("dormant1@example.test", "leaver@example.test", "small@example.test")
        assertThat(a.items[0].detail).isEqualTo("AppSheet Enterprise Standard · no activity for 120 days · no price set")
        assertThat(a.items[2].proposalLabel).isEqualTo("Review")
        assertThat(a.next.single { it.kind == AskStepKind.SETTINGS }.href).isEqualTo("/settings#licences")
    }

    @Test
    fun `priced add-ons are summed, and an add-on release is offered on its own`() {
        val lines = listOf(addOn(1, "1010380002", "AppSheet Enterprise Standard", "DORMANT", 900, PriceProvenance.ADMIN_DECLARED, days = 120))
        val release = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(lines[0].finding), sku = "1010380002", minor = 900)
        val a = EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(), AddOnWatchFacts(lines), emails, OpenProposals(listOf(release), lines.map { it.finding })))
        assertThat(a.notes.first()).isEqualTo("It costs 9.00 EUR a month at your rates.")
        assertThat(a.items.single().proposalLabel).isEqualTo("Review the release")
        assertThat(a.next.first().label).isEqualTo("Review the 1 add-on release")
        assertThat(a.next.first().proposalIds).containsExactly(release.id)
    }

    @Test
    fun `a refused product makes the answer partial and names it, and a finding not seen on the scan says when it was`() {
        val older = addOn(1, "1010380002", "AppSheet Enterprise Standard", "DORMANT", null, PriceProvenance.UNPRICED, days = 120, lastScan = UUID.randomUUID())
        val a = honest(EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(unread = setOf("101038")), AddOnWatchFacts(listOf(older)), emails, OpenProposals(emptyList(), emptyList()))))
        assertThat(a.state).isEqualTo(AskState.PARTIAL)
        assertThat(a.notes).contains("Could not read on this scan: AppSheet. Add-ons of those kinds may be missing here, or out of date.")
        assertThat(a.items.single().detail).endsWith(" · last seen on the scan of 12 November 2026")

        val none = honest(EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(unread = setOf("101038")), AddOnWatchFacts(emptyList()), emails, OpenProposals(emptyList(), emptyList()))))
        assertThat(none.sentence).isEqualTo("Radar found no add-on licence on a suspended, archived or unused account among the products it could read.")
    }

    @Test
    fun `no add-on on an idle account is a true none only with every product read`() {
        val all = EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(), AddOnWatchFacts(emptyList()), emails, OpenProposals(emptyList(), emptyList())))
        assertThat(all.sentence).isEqualTo("No add-on licence sits on a suspended, archived or unused account.")
        val notReadable = EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(notReadable = setOf("101005")), AddOnWatchFacts(emptyList()), emails, OpenProposals(emptyList(), emptyList())))
        assertThat(notReadable.sentence).startsWith("Radar found no add-on licence")
        assertThat(honest(EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(null, AddOnWatchFacts(emptyList()), emails, OpenProposals(emptyList(), emptyList())))).sentence)
            .isEqualTo("This scan did not read add-on licences.")
        assertThat(honest(EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(AddOnScanRecord(false, emptySet(), emptySet(), 0, "ADDON_STAGE_ERROR"), AddOnWatchFacts(emptyList()), emails, OpenProposals(emptyList(), emptyList())))).sentence)
            .isEqualTo("Radar could not read add-on licences on this scan.")
    }

    // ---- beyond the plan's cases (rulings 308, 315 to 317) ----

    @Test
    fun `an edition kept on storage says over how many seats it was judged (ruling 315)`() {
        val judged = EditionAddOnAnswers.cheaperEdition(scan(), fit(EditionFitState.FITS_CURRENT, "STORAGE", seats = 13, kept = 7))
        assertThat(judged.notes).containsExactly("It was judged over the 7 seats left once the 6 already counted as idle or as shared mailboxes are removed.")
        val one = EditionAddOnAnswers.cheaperEdition(scan(), fit(EditionFitState.FITS_CURRENT, "STORAGE", seats = 2, kept = 1))
        assertThat(one.sentence).contains("for 1 user with 20% to spare")
        assertThat(one.notes).containsExactly("It was judged over the 1 seat left once the 1 already counted as idle or as shared mailboxes are removed.")
        assertThat(EditionAddOnAnswers.cheaperEdition(scan(), fit(EditionFitState.FITS_CURRENT, "STORAGE")).notes).isEmpty()
    }

    @Test
    fun `a renewal date already passed is not named as the time to switch (ruling 316)`() {
        val f = fit(EditionFitState.RECOMMENDED, target = BusinessEdition.STARTER, saving = 1000, provenance = PriceProvenance.ADMIN_DECLARED,
            realisation = BankedRealisation.AT_RENEWAL)
        val a = EditionAddOnAnswers.cheaperEdition(scan(renewalDate = LocalDate.of(2026, 3, 31)), f)
        assertThat(a.notes).contains("On your annual plan you can move to Business Starter at renewal, if you choose it when you renew.")
        val today = EditionAddOnAnswers.cheaperEdition(scan(renewalDate = LocalDate.of(2026, 11, 20)), f)
        assertThat(today.notes).contains("On your annual plan you can move to Business Starter at renewal on 20 November 2026, if you choose it when you renew.")
    }

    @Test
    fun `a Gemini licence priced in another currency is worded in it and never summed (ruling 317)`() {
        val usd = EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(ai(1, "bob@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS, minor = 2400, currency = Currency.USD))))
        assertThat(usd.items.single().detail).isEqualTo("Gemini Business · 24.00 USD a month")
        assertThat(usd.figures.map { it.unit }).containsExactly(AskUnit.COUNT)
        assertThat(usd.notes).containsExactly("1 of them is priced in USD, not in EUR, so Radar leaves it out of any sum.", "NotebookLM and the Gemini app are not in this log.")

        val mixed = EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(
            ai(1, "a@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS), ai(2, "b@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS, minor = null),
        )))
        assertThat(mixed.sentence).isEqualTo("2 of 2 people with a Gemini licence show no Gemini activity in Workspace apps since 20 October 2026.")
    }

    @Test
    fun `only add-on releases in the tenant's currency go behind the approve step (ruling 308)`() {
        val lines = listOf(
            addOn(1, "1010380002", "AppSheet Enterprise Standard", "DORMANT", 900, PriceProvenance.ADMIN_DECLARED, days = 120),
            addOn(2, "1010380002", "AppSheet Enterprise Standard", "SUSPENDED", 900, PriceProvenance.ADMIN_DECLARED),
        )
        val eur = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(lines[0].finding), sku = "1010380002", minor = 900)
        val usd = proposal(ProposalKind.RELEASE_LICENCE, seat(2), listOf(lines[1].finding), sku = "1010380002", minor = 900, currency = Currency.USD)
        val a = EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(), AddOnWatchFacts(lines), emails, OpenProposals(listOf(eur, usd), lines.map { it.finding })))
        assertThat(a.next.first().kind).isEqualTo(AskStepKind.APPROVE_ALL)
        assertThat(a.next.first().proposalIds).containsExactly(eur.id)
        assertThat(a.next.first().label).isEqualTo("Review the 1 add-on release")
        assertThat(a.notes.first()).isEqualTo("They cost 18.00 EUR a month at your rates.")
        assertThat(a.figures.map { it.value }).containsExactly(2L, 1800L)
    }

    @Test
    fun `the add-on figure is the watch line's own, and an estimate when any price is a list price`() {
        val lines = listOf(
            addOn(1, "1010380002", "AppSheet Enterprise Standard", "DORMANT", 900, PriceProvenance.ADMIN_DECLARED, days = 120),
            addOn(2, "1010380002", "AppSheet Enterprise Standard", "SUSPENDED", 1100, PriceProvenance.LIST_PRICE_ESTIMATE),
        )
        val facts = AddOnWatchFacts(lines)
        assertThat(facts.monthlyMinor).isEqualTo(2000L)
        assertThat(facts.estimated).isTrue()
        val a = EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(), facts, emails, OpenProposals(emptyList(), lines.map { it.finding })))
        assertThat(a.notes.first()).isEqualTo("They cost 20.00 EUR a month at your rates and Google's list prices.")
        assertThat(a.figures.last().provenance).isEqualTo(AskProvenance.LIST_PRICE_ESTIMATE)
        assertThat(a.items.map { it.label }).describedAs("highest figure first").containsExactly("leaver@example.test", "dormant1@example.test")
        assertThat(AddOnWatchFacts(emptyList()).monthlyMinor).describedAs("never a zero").isNull()
    }

    // ---- review fixes (rulings 318 to 321) ----

    @Test
    fun `the Gemini window is named in UTC days, as the AI seats screen shows it (ruling 318)`() {
        val ny = scan().copy(zone = java.time.ZoneId.of("America/New_York"))
        val a = EditionAddOnAnswers.gemini(ny, GeminiInputs(aiScan(), listOf(ai(1, "bob@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS))))
        assertThat(a.sentence).isEqualTo("1 of 1 person with a Gemini licence shows no Gemini activity in Workspace apps since 20 October 2026.")
    }

    @Test
    fun `a not-judged licence with no recorded reason ends the sentence at yet (ruling 319)`() {
        val a = honest(EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(
            ai(1, "a@example.test", AiSeatVerdict.IN_USE), ai(2, "b@example.test", AiSeatVerdict.NOT_JUDGED, reason = null),
        ))))
        assertThat(a.notes).contains("1 is not judged yet.")
        assertThat(a.notes.joinToString(" ")).doesNotContain("yet: .")
    }

    @Test
    fun `priced and unpriced idle Gemini licences give the priced sum, named as such, as the screen does (ruling 320)`() {
        val a = EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(
            ai(1, "a@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS),
            ai(2, "b@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS),
            ai(3, "c@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS, minor = null),
        )))
        assertThat(a.notes).containsExactly(
            "The 2 with a price cost 44.00 EUR a month at your rates.",
            "1 has no price set; enter what you pay for Gemini Business in Settings to see what it costs.",
            "NotebookLM and the Gemini app are not in this log.",
        )
        assertThat(a.figures.map { it.value }).containsExactly(3L, 4400L)

        val foreign = EditionAddOnAnswers.gemini(scan(), GeminiInputs(aiScan(), listOf(
            ai(1, "a@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS),
            ai(2, "b@example.test", AiSeatVerdict.NO_ACTIVITY_IN_APPS, minor = 2400, currency = Currency.USD),
        )))
        assertThat(foreign.notes).describedAs("never summed across currencies (ruling 317)").containsExactly(
            "The 1 with a price costs 22.00 EUR a month at your rates.",
            "1 of them is priced in USD, not in EUR, so Radar leaves it out of any sum.",
            "NotebookLM and the Gemini app are not in this log.",
        )
        assertThat(foreign.figures.last().value).isEqualTo(2200L)
    }

    // ---- final review ----

    @Test
    fun `the add-on list links the screen Home's add-on line opens, so its more has somewhere to go (final review 5)`() {
        val lines = (1..7).map { addOn(it, "1010380002", "AppSheet Enterprise Standard", "DORMANT", null, PriceProvenance.UNPRICED, days = 120) }
        val all = (1..7).associate { seat(it) to "p$it@example.test" }
        val a = EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(), AddOnWatchFacts(lines), all, OpenProposals(emptyList(), emptyList())))
        assertThat(a.moreCount).isEqualTo(2)
        assertThat(a.listHref).isEqualTo("/people")
        assertThat(a.listLabel).isEqualTo("See People")
        val none = EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(), AddOnWatchFacts(emptyList()), all, OpenProposals(emptyList(), emptyList())))
        assertThat(none.listHref).isNull()
    }

    @Test
    fun `no add-on on an idle account is said only once the agent has reconciled the scan (final review 3)`() {
        val a = honest(EditionAddOnAnswers.addOnsOnIdle(scan(), AddOnInputs(read(), AddOnWatchFacts(emptyList()), emails, OpenProposals(emptyList(), emptyList()), reconciled = false)))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.sentence).isEqualTo("Radar has not finished its checks on this scan yet; ask again in a minute.")
        assertThat(a.figures).isEmpty()
    }

    @Test
    fun `the edition card is linked only when Home renders it, on a recommendation (final review 10)`() {
        val recommended = EditionAddOnAnswers.cheaperEdition(
            scan(), fit(EditionFitState.RECOMMENDED, current = BusinessEdition.STANDARD, target = BusinessEdition.STARTER, saving = 1200, provenance = PriceProvenance.ADMIN_DECLARED),
        )
        assertThat(recommended.next.map { it.href }).containsExactly("/home#edition-fit")
        for (f in listOf(
            fit(EditionFitState.FITS_CURRENT, "STORAGE"), fit(EditionFitState.FITS_CURRENT, "VAULT_IN_USE"), fit(EditionFitState.FITS_CURRENT, "NOT_CHEAPER"),
            fit(EditionFitState.NOT_JUDGED, "STORAGE_UNKNOWN"), fit(EditionFitState.NOT_APPLICABLE, "CHEAPEST"), fit(EditionFitState.NOT_APPLICABLE, "ALL_COUNTED"),
        )) {
            assertThat(EditionAddOnAnswers.cheaperEdition(scan(), f).next.map { it.href }).describedAs("${f.state} ${f.reason}").doesNotContain("/home#edition-fit")
        }
    }
}
