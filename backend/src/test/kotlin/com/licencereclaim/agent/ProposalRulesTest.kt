package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class ProposalRulesTest {
    private val tenant = UUID.randomUUID()
    private val seat = UUID.randomUUID()
    private val t0 = Instant.parse("2026-10-01T00:00:00Z")
    /** The scan the rules run for in [ctx]. */
    private val thisScan = UUID.randomUUID()

    private fun line(sku: String, minor: Long?, provenance: String?) = mapOf("skuId" to sku, "monthlyMinor" to minor, "provenance" to provenance)

    private fun finding(kind: FindingKind, seatId: UUID? = seat, minor: Long? = 1380, confidence: Confidence = Confidence.HIGH, state: AdminState = AdminState.OPEN, details: Map<String, Any?> = mapOf("daysInactive" to 120, "skuIds" to listOf("1010020027"), "lines" to listOf(line("1010020027", 1380, "LIST_PRICE_ESTIMATE")))) =
        Finding(UUID.randomUUID(), tenant, kind, if (seatId == null) SubjectType.DOMAIN else SubjectType.SEAT, seatId, null, FindingKey.of(kind, seatId, null),
            minor, minor?.let { Currency.EUR }, minor?.let { PriceProvenance.LIST_PRICE_ESTIMATE }, confidence, details, t0, t0, UUID.randomUUID(), UUID.randomUUID(), null, null, state, null, null)

    private fun ctx(findings: List<Finding>, plan: PlanType = PlanType.FLEXIBLE, renewal: LocalDate? = null, adminSeats: Set<UUID> = emptySet(), ignoredSeats: Set<UUID> = emptySet(), openKeys: Set<String> = emptySet(), declined: Set<String> = emptySet(), suspendedSeats: Set<UUID> = emptySet(), skuNames: Map<String, String> = mapOf("1010020027" to "Business Standard"), activeSeats: Set<UUID> = emptySet(), degradedSeats: Set<UUID> = emptySet(), connectedAdminSeat: UUID? = null, suspensionsEnabled: Boolean = true, addOnRead: Set<String>? = AddOnProducts.IDS.toSet()) =
        ProposalContext(findings, plan, renewal, adminSeats, connectedAdminSeat, ignoredSeats, setOf(), openKeys, declined, suspendedSeats, activeSeats, degradedSeats, skuNames, thisScan, LocalDate.of(2026, 10, 28), suspensionsEnabled, addOnProductsRead = addOnRead)

    @Test
    fun `a high-confidence priced dormant seat gets a release and a suspend proposal`() {
        val out = ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT))))
        assertThat(out.map { it.kind }).containsExactlyInAnyOrder(ProposalKind.RELEASE_LICENCE, ProposalKind.SUSPEND_USER)
        val release = out.single { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(release.skuId).isEqualTo("1010020027")
        assertThat(release.monthlyMinor).isEqualTo(1380L)
        assertThat(release.realisable).isEqualTo(Realisable.NOW)
        assertThat(release.explanation).contains("120 days").contains("Business Standard").contains("13.80 EUR")
    }

    @Test
    fun `with suspensions off a dormant seat gets a release and no suspension`() {
        val c = ctx(listOf(finding(FindingKind.DORMANT_SEAT)), suspensionsEnabled = false)
        assertThat(ProposalRules.propose(c).map { it.kind }).containsExactly(ProposalKind.RELEASE_LICENCE)
        assertThat(ProposalRules.seatBlocker(seat, ProposalKind.SUSPEND_USER, c, adminCreated = true)).isEqualTo(ProposalRules.Blocker.SUSPENSIONS_OFF)
        assertThat(ProposalRules.seatBlocker(seat, ProposalKind.RELEASE_LICENCE, c)).isNull()
    }

    @Test
    fun `no proposal from a degraded finding`() {
        assertThat(ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT, confidence = Confidence.DEGRADED))))).isEmpty()
    }

    @Test
    fun `an unpriced seat is never proposed for release but may be suspended`() {
        val out = ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT, minor = null, details = mapOf("daysInactive" to 120, "skuIds" to listOf("1010020027"), "lines" to listOf(line("1010020027", null, null)))))))
        assertThat(out.map { it.kind }).containsExactly(ProposalKind.SUSPEND_USER)
    }

    private val dormant get() = finding(FindingKind.DORMANT_SEAT)

    @Test
    fun `an admin seat is skipped`() = assertThat(ProposalRules.propose(ctx(listOf(dormant), adminSeats = setOf(seat)))).isEmpty()

    @Test
    fun `the connected admin is skipped`() = assertThat(ProposalRules.propose(ctx(listOf(dormant), connectedAdminSeat = seat))).isEmpty()

    @Test
    fun `an ignored seat is skipped`() = assertThat(ProposalRules.propose(ctx(listOf(dormant), ignoredSeats = setOf(seat)))).isEmpty()

    @Test
    fun `an ignored kind is skipped`() {
        val c = ctx(listOf(dormant)).copy(ignoredKinds = setOf(FindingKind.DORMANT_SEAT))
        assertThat(ProposalRules.propose(c)).isEmpty()
    }

    @Test
    fun `a seat judged degraded on this scan is never proposed on, even by a high-confidence finding`() =
        assertThat(ProposalRules.propose(ctx(listOf(dormant), degradedSeats = setOf(seat)))).isEmpty()

    @Test
    fun `an active seat is skipped`() = assertThat(ProposalRules.propose(ctx(listOf(dormant), activeSeats = setOf(seat)))).isEmpty()

    @Test
    fun `a snoozed finding is skipped`() = assertThat(ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT, state = AdminState.SNOOZED))))).isEmpty()

    @Test
    fun `an ignored finding is skipped`() = assertThat(ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT, state = AdminState.IGNORED))))).isEmpty()

    @Test
    fun `an open or recently declined release leaves only the suspend`() {
        val releaseKey = ProposalKey.of(ProposalKind.RELEASE_LICENCE, seat, "1010020027")
        assertThat(ProposalRules.propose(ctx(listOf(dormant), openKeys = setOf(releaseKey))).map { it.kind }).containsExactly(ProposalKind.SUSPEND_USER)
        assertThat(ProposalRules.propose(ctx(listOf(dormant), declined = setOf(releaseKey))).map { it.kind }).containsExactly(ProposalKind.SUSPEND_USER)
    }

    @Test
    fun `a suspended-still-licensed seat gets only a release`() {
        val out = ProposalRules.propose(ctx(listOf(finding(FindingKind.SUSPENDED_STILL_LICENSED)), suspendedSeats = setOf(seat)))
        assertThat(out.map { it.kind }).containsExactly(ProposalKind.RELEASE_LICENCE)
        assertThat(out.single().explanation).contains("suspended")
    }

    @Test
    fun `the plan decides the realisable tag and the wording`() {
        val f = finding(FindingKind.DORMANT_SEAT)
        val annual = ProposalRules.propose(ctx(listOf(f), PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))).single { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(annual.realisable).isEqualTo(Realisable.AT_RENEWAL)
        assertThat(annual.explanation).contains("1 March 2027").doesNotContain("this month")
        val unknown = ProposalRules.propose(ctx(listOf(f), PlanType.UNKNOWN)).single { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(unknown.realisable).isEqualTo(Realisable.UNKNOWN_PLAN)
        assertThat(unknown.explanation).contains("Flexible")
    }

    @Test
    fun `each licence on a multi-licence seat is released at its own figure and provenance`() {
        val f = finding(FindingKind.DORMANT_SEAT, minor = 3580, details = mapOf("daysInactive" to 100, "skuIds" to listOf("1010020020", "1010020027"),
            "lines" to listOf(line("1010020027", 1380, "LIST_PRICE_ESTIMATE"), line("1010020020", 2200, "ADMIN_DECLARED"))))
        val out = ProposalRules.propose(ctx(listOf(f), skuNames = mapOf("1010020027" to "Business Standard", "1010020020" to "Business Plus")))
        val releases = out.filter { it.kind == ProposalKind.RELEASE_LICENCE }.associateBy { it.skuId }
        assertThat(releases.keys).containsExactlyInAnyOrder("1010020027", "1010020020")
        assertThat(releases.getValue("1010020027").monthlyMinor).isEqualTo(1380L)
        assertThat(releases.getValue("1010020027").provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        assertThat(releases.getValue("1010020020").monthlyMinor).isEqualTo(2200L)
        assertThat(releases.getValue("1010020020").provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
        assertThat(releases.getValue("1010020020").explanation).contains("22.00 EUR").contains("Business Plus")
    }

    @Test
    fun `a priced licence beside an unpriced one is released alone`() {
        val f = finding(FindingKind.DORMANT_SEAT, details = mapOf("daysInactive" to 100, "skuIds" to listOf("a", "b"), "lines" to listOf(line("a", 1380, "LIST_PRICE_ESTIMATE"), line("b", null, null))))
        assertThat(ProposalRules.propose(ctx(listOf(f))).filter { it.kind == ProposalKind.RELEASE_LICENCE }.map { it.skuId }).containsExactly("a")
    }

    @Test
    fun `days are pluralised`() {
        val one = finding(FindingKind.DORMANT_SEAT, details = mapOf("daysInactive" to 1, "lines" to listOf(line("1010020027", 1380, "LIST_PRICE_ESTIMATE"))))
        assertThat(ProposalRules.propose(ctx(listOf(one))).map { it.explanation }).allMatch { it.contains("1 day.") && !it.contains("1 days") }
    }

    @Test
    fun `a seat with a REVIEW of two kinds gets two proposals with different keys`() {
        val s = UUID.randomUUID()
        val admin = finding(FindingKind.ADMIN_ROLE, seatId = s, minor = null, details = mapOf("newSinceLastScan" to true)).copy(firstScanJobId = thisScan)
        val fwd = finding(FindingKind.MAIL_FORWARDED_OUTSIDE, seatId = s, minor = null, details = mapOf("destinationDomain" to "gmail.com"))
        val out = ProposalRules.propose(ctx(listOf(admin, fwd)))
        assertThat(out).hasSize(2)
        assertThat(out.map { it.key }.toSet()).hasSize(2)
    }

    @Test
    fun `a declined domain 2SV review does not block a later seat review`() {
        val declined = "REVIEW|domain||NO_2SV"
        assertThat(ProposalKey.of(ProposalKind.REVIEW, null, null, FindingKind.NO_2SV)).isEqualTo(declined)
        val gone = finding(FindingKind.USER_GONE, seatId = UUID.randomUUID(), minor = null, details = emptyMap())
        assertThat(ProposalRules.propose(ctx(listOf(gone), declined = setOf(declined)))).hasSize(1)
    }

    @Test
    fun `no 2SV review when it is enforced for the domain`() {
        val f = finding(FindingKind.NO_2SV, seatId = UUID.randomUUID(), minor = null, details = mapOf("enforced" to true))
        assertThat(ProposalRules.propose(ctx(listOf(f)))).isEmpty()
    }

    @Test
    fun `an admin seat that is suspended and still licensed gets nothing`() {
        val f = finding(FindingKind.SUSPENDED_STILL_LICENSED)
        assertThat(ProposalRules.propose(ctx(listOf(f), adminSeats = setOf(seat)))).isEmpty()
    }

    @Test
    fun `REVIEW proposals for 2SV, new admin roles, outside forwarding and departed users`() {
        val adminNew = finding(FindingKind.ADMIN_ROLE, minor = null, details = mapOf("newSinceLastScan" to true)).copy(firstScanJobId = thisScan)
        val adminOld = finding(FindingKind.ADMIN_ROLE, seatId = UUID.randomUUID(), minor = null, details = mapOf("newSinceLastScan" to false))
        val no2sv = finding(FindingKind.NO_2SV, seatId = UUID.randomUUID(), minor = null, details = mapOf("enforced" to false))
        val fwd = finding(FindingKind.MAIL_FORWARDED_OUTSIDE, seatId = UUID.randomUUID(), minor = null, details = mapOf("destinationDomain" to "gmail.com"))
        val gone = finding(FindingKind.USER_GONE, seatId = UUID.randomUUID(), minor = null, details = emptyMap())
        val out = ProposalRules.propose(ctx(listOf(adminNew, adminOld, no2sv, fwd, gone)))
        assertThat(out).allMatch { it.kind == ProposalKind.REVIEW }
        assertThat(out.map { it.subjectId }).contains(adminNew.subjectId, fwd.subjectId, gone.subjectId).doesNotContain(adminOld.subjectId)
        val twoSv = out.single { it.subjectType == SubjectType.DOMAIN }
        assertThat(twoSv.reviewUrl).isEqualTo("https://admin.google.com/ac/security/2sv")
        assertThat(twoSv.explanation).contains("1 account")
        assertThat(out.single { it.subjectId == fwd.subjectId }.explanation).contains("gmail.com")
    }

    @Test
    fun `an ADMIN_ROLE review only for a role the previous scan saw was not there`() {
        // First scan, a blind previous scan, or an older finding: the producer says false, or said nothing.
        val notNew = finding(FindingKind.ADMIN_ROLE, minor = null, details = mapOf("newSinceLastScan" to false))
        val unsaid = finding(FindingKind.ADMIN_ROLE, seatId = UUID.randomUUID(), minor = null, details = emptyMap())
        assertThat(ProposalRules.propose(ctx(listOf(notNew, unsaid)))).isEmpty()
        val new = finding(FindingKind.ADMIN_ROLE, seatId = UUID.randomUUID(), minor = null, details = mapOf("newSinceLastScan" to true)).copy(firstScanJobId = thisScan)
        assertThat(ProposalRules.propose(ctx(listOf(notNew, new))).map { it.subjectId }).containsExactly(new.subjectId)
        // Found new by an earlier scan and kept open since (its seat degraded, or hygiene unread): the flag is stale.
        val keptOpen = new.copy(firstScanJobId = UUID.randomUUID())
        assertThat(ProposalRules.propose(ctx(listOf(keptOpen)))).isEmpty()
    }

    @Test
    fun `the release sentence for an unpriced licence names no figure`() {
        val text = ProposalText.release(false, "120", "Business Standard", null, Currency.EUR, PlanType.FLEXIBLE, null)
        assertThat(text).isEqualTo("No activity for 120 days. This seat holds a Business Standard licence. No price is known for this licence, so no saving is shown. Enter what you pay in Settings to see one.")
        assertThat(ProposalText.release(true, null, "Business Standard", 1380, Currency.EUR, PlanType.FLEXIBLE, null))
            .startsWith("This account is suspended and still holds a Business Standard licence. Releasing it saves 13.80 EUR")
        assertThat(ProposalText.suspend(null)).startsWith("No recorded activity. Suspending")
        assertThat(ProposalRules.realisable(PlanType.ANNUAL_COMMITMENT, 1)).isEqualTo(Realisable.AT_RENEWAL)
        assertThat(ProposalRules.realisable(PlanType.FLEXIBLE, null)).isEqualTo(Realisable.NONE)
    }

    @Test
    fun `the undo sentences name nobody and end with a full stop`() {
        val reassign = ProposalText.reassign("Business Standard")
        val unsuspend = ProposalText.unsuspend()
        assertThat(reassign).isEqualTo("Undo of a release you approved: the Business Standard licence goes back on this account.")
        assertThat(unsuspend).isEqualTo("Undo of a suspension you approved: sign-in is allowed again. Nothing else changes.")
        assertThat(listOf(reassign, unsuspend)).allSatisfy { assertThat(it).endsWith(".").doesNotContain("@") }
    }

    private val STEP = "\"Auto-renew my contract with fewer licenses\" under Billing"

    @Test
    fun `the annual release sentence names the step, and promises nothing without it`() {
        assertThat(ProposalText.release(false, "120", "Business Standard", 1380, Currency.EUR, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))).isEqualTo(
            "No activity for 120 days. This seat holds a Business Standard licence. Releasing it frees the seat for the next hire now. " +
                "It lowers the bill only at renewal on 1 March 2027, by up to 13.80 EUR a month, and only if you choose $STEP. " +
                "Google renews for the user accounts you have that day, so a released account that still exists may still count: check before renewal.",
        )
    }

    @Test
    fun `an annual plan with no declared date says at renewal and invents no date`() {
        val text = ProposalText.release(true, null, "Business Standard", 1380, Currency.EUR, PlanType.ANNUAL_COMMITMENT, null)
        assertThat(text).contains("It lowers the bill only at renewal, by up to 13.80 EUR a month, and only if you choose $STEP.")
    }

    @Test
    fun `the unknown plan says the same in short, in our own spelling outside Google's option name`() {
        assertThat(ProposalText.release(false, "120", "Business Standard", 1380, Currency.EUR, PlanType.UNKNOWN, null)).endsWith(
            "Releasing it saves 13.80 EUR a month: from the next cycle if you're on the Flexible plan, at renewal on an annual plan, if you renew for fewer licences.",
        )
    }

    @Test
    fun `the Flexible and unpriced release sentences do not change`() {
        assertThat(ProposalText.release(false, "120", "Business Standard", 1380, Currency.EUR, PlanType.FLEXIBLE, null))
            .endsWith("Releasing it saves 13.80 EUR a month from the next billing cycle.")
        assertThat(ProposalText.release(false, "120", "Business Standard", null, Currency.EUR, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1)))
            .endsWith("No price is known for this licence, so no saving is shown. Enter what you pay in Settings to see one.")
    }

    // ---- Super admin continuity ----

    private val sole get() = finding(FindingKind.SOLE_SUPER_ADMIN, seatId = null, minor = null, details = emptyMap()).copy(firstScanJobId = thisScan)
    private val notSigningIn get() = finding(FindingKind.SUPER_ADMIN_NOT_SIGNING_IN, minor = null, details = mapOf("lastSignInOn" to "2026-07-01")).copy(firstScanJobId = thisScan)

    @Test
    fun `one super admin raises a review of the domain's roles, naming nobody`() {
        val review = ProposalRules.propose(ctx(listOf(sole))).single()
        assertThat(review.kind).isEqualTo(ProposalKind.REVIEW)
        assertThat(review.subjectType).isEqualTo(SubjectType.DOMAIN)
        assertThat(review.subjectId).isNull()
        assertThat(review.reviewUrl).isEqualTo(ProposalRules.CONSOLE_ROLES)
        assertThat(review.about).isEqualTo(FindingKind.SOLE_SUPER_ADMIN)
        assertThat(review.realisable).isEqualTo(Realisable.NONE)
        assertThat(review.explanation).isEqualTo(
            "Only one account can administer this domain. If it is locked out, Google support is the only way back: add a second super admin and keep its recovery details current.",
        )
    }

    @Test
    fun `a super admin who has not signed in raises a review that asks to test the sign-in, even though the seat is an admin`() {
        val review = ProposalRules.propose(ctx(listOf(notSigningIn), adminSeats = setOf(seat), connectedAdminSeat = seat)).single()
        assertThat(review.kind).isEqualTo(ProposalKind.REVIEW)
        assertThat(review.subjectId).isEqualTo(seat)
        assertThat(review.reviewUrl).isEqualTo(ProposalRules.CONSOLE_ROLES)
        assertThat(review.about).isEqualTo(FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)
        assertThat(review.explanation).isEqualTo(
            "This super admin has not signed in since 1 July 2026. Test that the sign-in and 2-step verification still work, so the account is there when you need it.",
        )
        assertThat(review.explanation).doesNotContain("remove", "release", "suspend")
    }

    @Test
    fun `a finding raises its review once, on the scan that found it, so a kept finding does not raise it again after Done or expiry`() {
        val earlier = UUID.randomUUID()
        assertThat(ProposalRules.propose(ctx(listOf(sole.copy(firstScanJobId = earlier))))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(notSigningIn.copy(firstScanJobId = earlier))))).isEmpty()
    }

    @Test
    fun `no review without the date to state, nor one the admin set aside`() {
        assertThat(ProposalRules.propose(ctx(listOf(notSigningIn.copy(details = emptyMap()))))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(notSigningIn.copy(details = mapOf("lastSignInOn" to "soon")))))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(sole.copy(adminState = AdminState.IGNORED))))).isEmpty()
        val soleKey = ProposalKey.of(ProposalKind.REVIEW, null, null, FindingKind.SOLE_SUPER_ADMIN)
        assertThat(ProposalRules.propose(ctx(listOf(sole), declined = setOf(soleKey)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(sole), openKeys = setOf(soleKey)))).isEmpty()
    }

    // ---- Leaver check ----

    private val HOLDS = "Before deleting the account, transfer its Drive files: Google lets you restore a deleted user for 20 days."

    private fun suspended(usedMb: Any?, kind: FindingKind = FindingKind.SUSPENDED_STILL_LICENSED) =
        finding(kind, details = mapOf("daysInactive" to 120, "skuIds" to listOf("1010020027"), "lines" to listOf(line("1010020027", 1380, "LIST_PRICE_ESTIMATE")), "usedMb" to usedMb))

    private fun leaverSentence(usedMb: Any?, kind: FindingKind = FindingKind.SUSPENDED_STILL_LICENSED, plan: PlanType = PlanType.FLEXIBLE, storage: DomainStorage? = null) =
        ProposalRules.propose(ctx(listOf(suspended(usedMb, kind)), plan = plan, renewal = LocalDate.of(2027, 3, 1)).copy(domainStorage = storage))
            .single { it.kind == ProposalKind.RELEASE_LICENCE }.explanation

    @Test
    fun `a suspended seat's release says what it holds, word for word, after what the release does`() {
        assertThat(leaverSentence(2048)).isEqualTo(
            "This account is suspended and still holds a Business Standard licence. " +
                "Releasing it saves 13.80 EUR a month from the next billing cycle. " +
                "It holds about 2 GB. Before deleting the account, transfer its Drive files: Google lets you restore a deleted user for 20 days.",
        )
        assertThat(leaverSentence(2048, plan = PlanType.ANNUAL_COMMITMENT)).endsWith("check before renewal. It holds about 2 GB. $HOLDS")
    }

    @Test
    fun `what the account holds comes before the pool, whose it would otherwise read as`() {
        assertThat(leaverSentence(2048, storage = tightStorage)).endsWith("from the next billing cycle. It holds about 2 GB. $HOLDS $POOL_SENTENCE")
    }

    @Test
    fun `a figure of 1 GB or more rounds to whole GB, half up`() {
        assertThat(leaverSentence(1024)).contains("It holds about 1 GB. ")
        assertThat(leaverSentence(1535)).contains("It holds about 1 GB. ")
        assertThat(leaverSentence(1536)).contains("It holds about 2 GB. ")
        assertThat(leaverSentence(13_107_200L)).contains("It holds about 12,800 GB. ")
    }

    @Test
    fun `under 1 GB says less than 1 GB, a known zero included, and never about 0 GB`() {
        for (mb in listOf(1023, 512, 1, 0)) {
            assertThat(leaverSentence(mb)).contains("It holds less than 1 GB. $HOLDS").doesNotContain("0 GB")
        }
    }

    @Test
    fun `no sentence when storage is unknown, or when the stored figure is unusable`() {
        assertThat(ProposalRules.propose(ctx(listOf(finding(FindingKind.SUSPENDED_STILL_LICENSED)))).single().explanation).doesNotContain("It holds").doesNotContain("Drive")
        for (bad in listOf(null, -1, "2048", "lots")) {
            assertThat(leaverSentence(bad)).doesNotContain("It holds").doesNotContain("Drive")
        }
    }

    @Test
    fun `a seat that is not suspended never gets the sentence`() {
        assertThat(leaverSentence(2048, kind = FindingKind.DORMANT_SEAT)).doesNotContain("It holds").doesNotContain("Drive")
    }

    private fun goneReview(goneAfter: String?) = ProposalRules.propose(
        ctx(listOf(finding(FindingKind.USER_GONE, seatId = UUID.randomUUID(), minor = null, details = listOfNotNull(goneAfter?.let { "goneAfter" to it }).toMap()))),
    ).single().explanation

    @Test
    fun `a departed user's review says when it went and until when to act, nineteen days on though Google gives twenty`() {
        assertThat(goneReview("2026-10-21")).isEqualTo(
            "This account is no longer in the directory; it went after 21 October 2026. If it was deleted and its Drive files were not transferred, " +
                "Google lets you restore it for 20 days, so act by 9 November 2026 at the latest; after that the window may have closed. Check its mail too.",
        )
    }

    @Test
    fun `the review says the same before, on and after that day, and never that anything was lost`() {
        // The rules run on 28 October 2026 in [ctx]: the last day to name is the day after, the day itself, and the day before.
        val before = goneReview("2026-10-10")
        val onTheDay = goneReview("2026-10-09")
        val after = goneReview("2026-10-08")
        assertThat(onTheDay).contains("so act by 28 October 2026 at the latest; after that the window may have closed.")
        assertThat(after).contains("so act by 27 October 2026 at the latest; after that the window may have closed.")
        assertThat(ProposalText.userGone(java.time.LocalDate.of(2026, 10, 8))).isEqualTo(after)
        listOf(before, onTheDay, after).forEach { assertThat(it).doesNotContainIgnoringCase("lost").doesNotContainIgnoringCase("missed").doesNotContain("@").doesNotContain("already") }
    }

    @Test
    fun `with no date, or one that cannot be read, the review keeps the old sentence`() {
        val old = "This account is no longer in the directory. Check that its Drive files were transferred and its mail is handled."
        assertThat(goneReview(null)).isEqualTo(old)
        assertThat(goneReview("soon")).isEqualTo(old)
    }

    // ---- Storage check before a release ----

    /** Three Starter seats (the [line] SKU), using 100 GB: 60 GB is all that would be left. */
    private val tightStorage = DomainStorage(102_400, mapOf("1010020027" to 3))
    private val POOL_SENTENCE = "Check storage first: the domain uses about 100 GB, and without this licence the pool is about 60 GB."

    private fun releaseSentence(storage: DomainStorage?, plan: PlanType = PlanType.FLEXIBLE) =
        ProposalRules.propose(ctx(listOf(dormant), plan = plan, renewal = LocalDate.of(2027, 3, 1)).copy(domainStorage = storage))
            .single { it.kind == ProposalKind.RELEASE_LICENCE }

    @Test
    fun `a release that would leave storage tight says so last, and is still proposed`() {
        assertThat(releaseSentence(tightStorage).explanation).endsWith("from the next billing cycle. $POOL_SENTENCE")
        assertThat(releaseSentence(tightStorage, PlanType.ANNUAL_COMMITMENT).explanation).endsWith("check before renewal. $POOL_SENTENCE")
        assertThat(releaseSentence(tightStorage).monthlyMinor).isEqualTo(1380L)
    }

    @Test
    fun `candidates and open releases of the edition are judged together, and only those that would really be made count`() {
        val sku = "1010020027"
        // Five seats on a 30 GB edition, 100 GB used: one release leaves 120 GB (fine), two leave 90 GB (tight).
        val storage = DomainStorage(102_400, mapOf(sku to 5))
        val other = finding(FindingKind.DORMANT_SEAT, seatId = UUID.randomUUID())
        fun sentences(vararg f: Finding, open: Set<String> = emptySet(), declined: Set<String> = emptySet()) =
            ProposalRules.propose(ctx(f.toList(), openKeys = open, declined = declined).copy(domainStorage = storage)).filter { it.kind == ProposalKind.RELEASE_LICENCE }.map { it.explanation }

        assertThat(sentences(dormant).single()).doesNotContain("Check storage")
        assertThat(sentences(dormant, other)).hasSize(2).allSatisfy {
            assertThat(it).endsWith("Check storage first: the domain uses about 100 GB, and if every proposed licence is released the pool is about 90 GB.")
        }
        val openKey = ProposalKey.of(ProposalKind.RELEASE_LICENCE, UUID.randomUUID(), sku)
        assertThat(sentences(dormant, open = setOf(openKey)).single()).describedAs("one already open counts").contains("the pool is about 90 GB")
        val otherOpenKey = ProposalKey.of(ProposalKind.RELEASE_LICENCE, other.subjectId, sku)
        assertThat(sentences(dormant, other, open = setOf(otherOpenKey)).single()).describedAs("counted once, open or candidate").contains("the pool is about 90 GB")
        assertThat(sentences(dormant, other, declined = setOf(otherOpenKey)).single()).describedAs("declined and cooling down is not proposed").doesNotContain("Check storage")
        assertThat(sentences(dormant, finding(FindingKind.DORMANT_SEAT, seatId = UUID.randomUUID(), confidence = Confidence.DEGRADED)).single()).describedAs("a seat that cannot be proposed on").doesNotContain("Check storage")
    }

    @Test
    fun `no storage claim on room to spare, on unknown storage, or on a suspension`() {
        assertThat(releaseSentence(DomainStorage(1_024, mapOf("1010020027" to 3))).explanation).doesNotContain("storage")
        assertThat(releaseSentence(DomainStorage(null, mapOf("1010020027" to 3))).explanation).doesNotContain("storage")
        assertThat(releaseSentence(null).explanation).doesNotContain("storage")
        val suspend = ProposalRules.propose(ctx(listOf(dormant)).copy(domainStorage = tightStorage)).single { it.kind == ProposalKind.SUSPEND_USER }
        assertThat(suspend.explanation).doesNotContain("storage")
    }

    @Test
    fun `a release on a seat nobody signed in to says so after why it is idle`() {
        val f = finding(FindingKind.DORMANT_SEAT, details = mapOf("daysInactive" to 400, "skuIds" to listOf("1010020027"),
            "lines" to listOf(line("1010020027", 1380, "LIST_PRICE_ESTIMATE")), "neverSignedIn" to true))
        val release = ProposalRules.propose(ctx(listOf(f))).single { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(release.explanation).startsWith("No activity for 400 days. This seat holds a Business Standard licence. " + ProposalText.NEVER_SIGNED_IN)
        val g = f.copy(details = f.details + ("firstPasswordNeverSet" to true))
        assertThat(ProposalRules.propose(ctx(listOf(g))).single { it.kind == ProposalKind.RELEASE_LICENCE }.explanation)
            .contains("Nobody has ever signed in to this account (Google: first sign-in never completed), and its first password was never set.")
    }

    private fun addOnFinding(product: String, sku: String, minor: Long?, holder: String = "DORMANT", firstScan: UUID = thisScan, confidence: Confidence = Confidence.HIGH) =
        Finding(UUID.randomUUID(), tenant, FindingKind.ADDON_ON_IDLE_SEAT, SubjectType.SEAT, seat, sku, FindingKey.of(FindingKind.ADDON_ON_IDLE_SEAT, seat, sku),
            minor, minor?.let { Currency.EUR }, minor?.let { PriceProvenance.ADMIN_DECLARED }, confidence,
            mapOf("productId" to product, "skuName" to "x", "holder" to holder, "daysInactive" to 140), t0, t0, firstScan, firstScan, null, null, AdminState.OPEN, null, null)

    @Test
    fun `a priced releasable add-on on an idle seat is a release keyed by its SKU, and an unpriced one is not proposed`() {
        val c = ctx(listOf(addOnFinding("101038", "1010380002", 900)), skuNames = mapOf("1010380002" to "AppSheet Enterprise Standard"))
        val release = ProposalRules.propose(c).single()
        assertThat(release.kind).isEqualTo(ProposalKind.RELEASE_LICENCE)
        assertThat(release.key).isEqualTo("RELEASE_LICENCE|$seat|1010380002|")
        assertThat(release.monthlyMinor).isEqualTo(900L)
        assertThat(release.explanation).startsWith("No activity for 140 days. This seat holds an AppSheet Enterprise Standard licence. Releasing it saves 9.00 EUR a month")
        assertThat(ProposalRules.propose(ctx(listOf(addOnFinding("101038", "1010380002", null))))).isEmpty()
    }

    @Test
    fun `a releasable add-on whose product was not read on this scan gets no release (ruling 273)`() {
        val f = addOnFinding("101038", "1010380002", 900)
        val notRead = mapOf(
            "unread" to AddOnProducts.IDS.toSet() - "101038",
            "nothing read" to emptySet<String>(),
            "no read set" to null,
        )
        for ((why, read) in notRead) {
            assertThat(ProposalRules.propose(ctx(listOf(f), addOnRead = read))).describedAs(why).isEmpty()
        }
        assertThat(ProposalRules.propose(ctx(listOf(f), addOnRead = setOf("101038"))).map { it.kind }).containsExactly(ProposalKind.RELEASE_LICENCE)
    }

    @Test
    fun `an add-on review is raised whatever the add-on read, as before (ruling 273)`() {
        val vault = addOnFinding("Google-Vault", "Google-Vault", null, holder = "SUSPENDED")
        assertThat(ProposalRules.propose(ctx(listOf(vault), addOnRead = null)).map { it.kind }).containsExactly(ProposalKind.REVIEW)
    }

    @Test
    fun `Vault, Voice and Assured Controls get a review with their reason, once, on the scan that found them`() {
        val vault = addOnFinding("Google-Vault", "Google-Vault", null, holder = "SUSPENDED")
        val voice = addOnFinding("101033", "1010330003", 500, holder = "ARCHIVED")
        val out = ProposalRules.propose(ctx(listOf(vault, voice)))
        assertThat(out).allSatisfy { assertThat(it.kind).isEqualTo(ProposalKind.REVIEW); assertThat(it.monthlyMinor).isNull() }
        assertThat(out.map { it.key }).containsExactlyInAnyOrder("REVIEW|$seat|Google-Vault|ADDON_ON_IDLE_SEAT", "REVIEW|$seat|1010330003|ADDON_ON_IDLE_SEAT")
        assertThat(out.single { it.skuId == "Google-Vault" }.explanation).contains(ProposalText.VAULT_REASON)
        assertThat(out.single { it.skuId == "1010330003" }.explanation).contains(ProposalText.VOICE_REASON)
        assertThat(ProposalText.addOnReview("101039", "Assured Controls")).contains(ProposalText.ASSURED_CONTROLS_REASON)
        val later = addOnFinding("Google-Vault", "Google-Vault", null, firstScan = UUID.randomUUID())
        assertThat(ProposalRules.propose(ctx(listOf(later)))).describedAs("not raised again by a later scan").isEmpty()
    }

    @Test
    fun `an add-on on an admin seat, an ignored seat, or at degraded confidence gets nothing`() {
        val f = addOnFinding("101038", "1010380002", 900)
        assertThat(ProposalRules.propose(ctx(listOf(f), adminSeats = setOf(seat)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(f), ignoredSeats = setOf(seat)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(addOnFinding("101038", "1010380002", 900, confidence = Confidence.DEGRADED))))).isEmpty()
    }

    /** Ruling 186: the finding stands on a suspended seat with an ACTIVE verdict, and [ProposalRules.writeBlocker] withholds every proposal. */
    @Test
    fun `an add-on on a suspended seat that was active on this scan gets no release and no review`() {
        val c = ctx(
            listOf(addOnFinding("101038", "1010380002", 900, holder = "SUSPENDED"), addOnFinding("Google-Vault", "Google-Vault", null, holder = "SUSPENDED")),
            suspendedSeats = setOf(seat), activeSeats = setOf(seat),
        )
        assertThat(ProposalRules.writeBlocker(seat, c)).isEqualTo(ProposalRules.Blocker.ACTIVE)
        assertThat(ProposalRules.propose(c)).isEmpty()
        assertThat(ProposalRules.propose(c.copy(activeSeats = emptySet())).map { it.kind })
            .describedAs("the same seat, not active, is proposed on").containsExactlyInAnyOrder(ProposalKind.RELEASE_LICENCE, ProposalKind.REVIEW)
    }

    @Test
    fun `inventory add-ons, an unknown product and a seat judged degraded get nothing, and a known add-on name wins over the finding's`() {
        val inventory = listOf(
            addOnFinding("101034", "1010340001", 900, holder = "ARCHIVED"),
            addOnFinding("101043", "1010430001", 900),
            addOnFinding("Google-Vault", "Google-Vault-Former-Employee", null, holder = "SUSPENDED"),
            addOnFinding("101038", "1010380001", 900),
            addOnFinding("999999", "9999990001", 900),
        )
        assertThat(ProposalRules.propose(ctx(inventory))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(addOnFinding("101038", "1010380002", 900)), degradedSeats = setOf(seat)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(addOnFinding("101038", "1010380002", 900)), skuNames = emptyMap())).single().explanation)
            .describedAs("the finding's own name when no scan named the SKU").contains("holds a x licence")
    }

    /** Ruling 194: an add-on is its own subscription, on a plan the app does not know. */
    private val ADD_ON_EFFECT = "Releasing it saves 9.00 EUR a month: from the next cycle if this add-on is billed flexibly, " +
        "at its own renewal on an annual term, if you renew for fewer licences."

    @Test
    fun `an add-on release is realisable on an unknown plan whatever the Workspace plan, and never names the Workspace renewal`() {
        for ((plan, renewal) in listOf(PlanType.FLEXIBLE to null, PlanType.ANNUAL_COMMITMENT to LocalDate.of(2027, 3, 1), PlanType.UNKNOWN to null)) {
            val release = ProposalRules.propose(ctx(listOf(addOnFinding("101038", "1010380002", 900)), plan = plan, renewal = renewal)).single()
            assertThat(release.realisable).describedAs("on $plan").isEqualTo(Realisable.UNKNOWN_PLAN)
            assertThat(release.explanation).describedAs("on $plan").endsWith(ADD_ON_EFFECT)
                .doesNotContain("2027").doesNotContain(ProposalText.REDUCE_AT_RENEWAL).doesNotContain("Flexible plan")
        }
        // A Workspace licence's release still follows the declared plan.
        assertThat(ProposalRules.propose(ctx(listOf(finding(FindingKind.DORMANT_SEAT)), plan = PlanType.ANNUAL_COMMITMENT)).single { it.kind == ProposalKind.RELEASE_LICENCE }.realisable)
            .isEqualTo(Realisable.AT_RENEWAL)
    }

    @Test
    fun `an add-on release says why the account is idle the way its holder is`() {
        assertThat(ProposalText.addOnRelease("SUSPENDED", null, "Colab", 900, Currency.EUR))
            .isEqualTo("This account is suspended and still holds a Colab licence. " + ADD_ON_EFFECT)
        assertThat(ProposalText.addOnRelease("ARCHIVED", null, "Colab", 900, Currency.EUR))
            .startsWith("This account is archived and still holds a Colab licence. ")
        assertThat(ProposalText.addOnRelease("DORMANT", "1", "Colab", 900, Currency.EUR))
            .isEqualTo("No activity for 1 day. This seat holds a Colab licence. " + ADD_ON_EFFECT)
        assertThat(ProposalText.addOnRelease("DORMANT", null, "Colab", null, Currency.EUR))
            .isEqualTo("No recorded activity. This seat holds a Colab licence. No price is known for this licence, so no saving is shown. Enter what you pay in Settings to see one.")
        assertThat(ProposalText.addOnReview(com.licencereclaim.google.AddOnProducts.VOICE, "Google Voice Standard"))
            .isEqualTo("This account is not in use and still holds a Google Voice Standard licence. " + ProposalText.VOICE_REASON)
    }

    /** E2E D2: the article follows the name, so "an AppSheet …" and "an Assured Controls …", and a Workspace licence reads as it always has. */
    @Test
    fun `a licence name that starts with a vowel takes an`() {
        assertThat(ProposalText.addOnRelease("DORMANT", "97", "AppSheet Enterprise Standard", 900, Currency.EUR))
            .startsWith("No activity for 97 days. This seat holds an AppSheet Enterprise Standard licence. ")
        assertThat(ProposalText.addOnRelease("SUSPENDED", null, "AppSheet Enterprise Standard", 900, Currency.EUR))
            .startsWith("This account is suspended and still holds an AppSheet Enterprise Standard licence. ")
        assertThat(ProposalText.addOnRelease("ARCHIVED", null, "Enterprise Plus", 900, Currency.EUR))
            .startsWith("This account is archived and still holds an Enterprise Plus licence. ")
        assertThat(ProposalText.addOnReview(com.licencereclaim.google.AddOnProducts.ASSURED_CONTROLS, "Assured Controls"))
            .startsWith("This account is not in use and still holds an Assured Controls licence. ")
        assertThat(ProposalText.release(true, null, "AppSheet Enterprise Standard", 900, Currency.EUR, PlanType.FLEXIBLE, null))
            .startsWith("This account is suspended and still holds an AppSheet Enterprise Standard licence. ")
        assertThat(ProposalText.release(false, "120", "Business Standard", 1380, Currency.EUR, PlanType.FLEXIBLE, null))
            .isEqualTo("No activity for 120 days. This seat holds a Business Standard licence. Releasing it saves 13.80 EUR a month from the next billing cycle.")
        assertThat(ProposalText.release(false, null, "Google Workspace Business Plus", 1380, Currency.EUR, PlanType.FLEXIBLE, null))
            .startsWith("No recorded activity. This seat holds a Google Workspace Business Plus licence. ")
        assertThat(BriefingFactsBuilder.describe(ProposalKind.RELEASE_LICENCE, "AppSheet Enterprise Standard", 97))
            .isEqualTo("Release an AppSheet Enterprise Standard licence on a seat with no activity for 97 days")
        assertThat(BriefingFactsBuilder.describe(ProposalKind.REASSIGN_LICENCE, "AppSheet Enterprise Standard", null)).isEqualTo("Re-assign an AppSheet Enterprise Standard licence")
        assertThat(BriefingFactsBuilder.describe(ProposalKind.RELEASE_LICENCE, "Business Standard", 94))
            .isEqualTo("Release a Business Standard licence on a seat with no activity for 94 days")
        assertThat(BriefingFactsBuilder.describe(ProposalKind.RELEASE_LICENCE, null, null)).isEqualTo("Release a licence")
    }

    @Test
    fun `a dated admin role review says when, and an undated one says since the last scan`() {
        val dated = finding(FindingKind.ADMIN_ROLE, minor = null, details = mapOf("newSinceLastScan" to true, "grantedOn" to "2026-11-14"))
            .copy(firstScanJobId = thisScan)
        assertThat(ProposalRules.propose(ctx(listOf(dated))).single().explanation)
            .isEqualTo("This account was given an admin role on 14 November 2026 (Google's admin log). Check that it is intended.")
        assertThat(ProposalText.newAdmin()).isEqualTo("This account was given an admin role since the last scan. Check that it is intended.")
    }

    @Test
    fun `a departed account the log shows deleted names the date and the last day to restore, never days left`() {
        val f = finding(FindingKind.USER_GONE, seatId = UUID.randomUUID(), minor = null, details = mapOf("goneAfter" to "2026-11-12", "deletedOn" to "2026-11-18"))
        assertThat(ProposalRules.propose(ctx(listOf(f))).single().explanation).isEqualTo(
            "This account was deleted on 18 November 2026 (Google's admin log). If its Drive files were not transferred, Google lets you restore it " +
                "for 20 days, so act by 7 December 2026 at the latest; after that the window may have closed. Check its mail too.",
        )
        assertThat(ProposalRules.propose(ctx(listOf(f))).single().explanation).doesNotContain("days left")
    }

    // ---- Archived User instead of release (spec 2026-11-19 admin log §4) ----

    private val starter = "Google Workspace Business Starter"
    private val starterAu = "Google Workspace Business Starter - Archived User"

    private fun leaving(minor: Long? = 1380, provenance: String? = "LIST_PRICE_ESTIMATE", sku: String = "1010020027", confidence: Confidence = Confidence.HIGH) =
        finding(FindingKind.SUSPENDED_STILL_LICENSED, minor = minor, confidence = confidence,
            details = mapOf("daysInactive" to 120, "skuIds" to listOf(sku), "lines" to listOf(line(sku, minor, provenance))))

    private fun au(declared: Map<String, Long> = emptyMap(), holders: Set<UUID> = emptySet(), seats: Int? = null) =
        ArchivedUserFacts(Currency.EUR, declared, holders, seats)

    private fun archiveReview(
        f: Finding, facts: ArchivedUserFacts? = au(), raised: Map<String, Set<UUID>> = emptyMap(), adminSeats: Set<UUID> = emptySet(),
        tweak: (ProposalContext) -> ProposalContext = { it },
    ) = ProposalRules.propose(tweak(ctx(listOf(f), skuNames = mapOf("1010020027" to starter), adminSeats = adminSeats).copy(archivedUser = facts, raisedReviews = raised)))
        .filter { it.kind == ProposalKind.REVIEW && it.about == FindingKind.SUSPENDED_STILL_LICENSED }

    private val archiveKey get() = "REVIEW|$seat||SUSPENDED_STILL_LICENSED"

    @Test
    fun `without the scan hook's Archived User facts no Archived User review is raised`() {
        assertThat(archiveReview(leaving(), facts = null)).isEmpty()
    }

    @Test
    fun `a suspended, still licensed seat gets one Archived User review beside its release, with no figure, word for word`() {
        val all = ProposalRules.propose(ctx(listOf(leaving()), skuNames = mapOf("1010020027" to starter)).copy(archivedUser = au()))
        assertThat(all.map { it.kind }).containsExactlyInAnyOrder(ProposalKind.RELEASE_LICENCE, ProposalKind.REVIEW)
        val review = all.single { it.kind == ProposalKind.REVIEW }
        assertThat(review.key).isEqualTo("REVIEW|$seat||SUSPENDED_STILL_LICENSED")
        assertThat(review.monthlyMinor).isNull()
        assertThat(review.realisable).isEqualTo(Realisable.NONE)
        assertThat(review.reviewUrl).isEqualTo(ProposalRules.CONSOLE_USERS)
        assertThat(review.explanation).isEqualTo(
            "If you need to keep this person's mail and files, archiving the account keeps them without a $starter licence: " +
                "Google bills a $starterAu licence instead, and frees the $starter licence for reassignment within 24 hours. " +
                "Google publishes no Archived User price. Enter what you pay for $starterAu in Settings to compare. " +
                "You may need to buy an Archived User subscription first; the Admin console offers it when you archive. " +
                "An archived account cannot sign in, and add-on licences such as Vault or Voice stay on it until you remove them. " +
                "To bring it back later you need a free $starter licence; without one, unarchiving fails. " +
                "What freeing the licence saves depends on your plan, as for a release.",
        )
    }

    @Test
    fun `the price sentence uses only the admin's own Archived User price`() {
        fun priceSentence(f: Finding, declared: Long) = archiveReview(f, au(mapOf("1010340005" to declared))).single().explanation
        assertThat(priceSentence(leaving(), 400)).contains("With the price you entered, that is 4.00 EUR a month instead of 13.80 EUR (list price).")
        assertThat(priceSentence(leaving(provenance = "ADMIN_DECLARED"), 400)).contains("that is 4.00 EUR a month instead of 13.80 EUR.")
        assertThat(priceSentence(leaving(), 2000)).contains("With the price you entered, 20.00 EUR a month, archiving does not cost less than this licence (13.80 EUR).")
        assertThat(priceSentence(leaving(minor = null, provenance = null), 400)).contains("You entered 4.00 EUR a month for it; no price is known for this licence to compare with.")
    }

    @Test
    fun `the subscription sentence says how many accounts are already archived only when the product was read with some`() {
        assertThat(archiveReview(leaving(), au(seats = 2)).single().explanation)
            .contains("Your domain already has 2 accounts on Archived User licences; check that one is free before archiving.")
        assertThat(archiveReview(leaving(), au(seats = 1)).single().explanation).contains("Your domain already has 1 account on Archived User licences;")
        for (seats in listOf(0, null)) {
            assertThat(archiveReview(leaving(), au(seats = seats)).single().explanation)
                .contains("You may need to buy an Archived User subscription first; the Admin console offers it when you archive.")
        }
    }

    @Test
    fun `raised once per finding, never on an archived holder, an admin, another edition or a doubtful finding`() {
        val f = leaving()
        assertThat(archiveReview(f, raised = mapOf(archiveKey to setOf(f.id)))).describedAs("raised on this finding before").isEmpty()
        assertThat(archiveReview(f, raised = mapOf(archiveKey to setOf(UUID.randomUUID())))).describedAs("raised on an earlier finding of the seat").hasSize(1)
        assertThat(archiveReview(f, raised = mapOf("REVIEW|$seat||USER_GONE" to setOf(f.id)))).describedAs("another review's key").hasSize(1)
        assertThat(ProposalRules.archiveReviewKey(seat)).isEqualTo(archiveKey)
        assertThat(archiveReview(leaving(), au(holders = setOf(seat)))).isEmpty()
        assertThat(archiveReview(leaving(), adminSeats = setOf(seat))).isEmpty()
        assertThat(archiveReview(leaving(sku = "1010020030"))).isEmpty()
        assertThat(archiveReview(leaving(confidence = Confidence.DEGRADED))).isEmpty()
        assertThat(ProposalRules.archiveReviews(ctx(listOf(f), skuNames = mapOf("1010020027" to starter)).copy(archivedUser = au(), raisedReviews = mapOf(archiveKey to setOf(f.id)))))
            .describedAs("the texts to refresh ignore what was raised").hasSize(1)
    }

    @Test
    fun `an ignored seat or an ignored kind gets no Archived User review, and no text to refresh`() {
        val f = leaving()
        assertThat(archiveReview(f, tweak = { it.copy(ignoredSeats = setOf(seat)) })).isEmpty()
        assertThat(archiveReview(f, tweak = { it.copy(ignoredKinds = setOf(FindingKind.SUSPENDED_STILL_LICENSED)) })).isEmpty()
        assertThat(ProposalRules.archiveReviews(ctx(listOf(f), ignoredSeats = setOf(seat)).copy(archivedUser = au()))).isEmpty()
        assertThat(archiveReview(f, tweak = { it.copy(openProposalKeys = setOf(archiveKey)) })).describedAs("already open").isEmpty()
    }

    // ---- Spec 2026-11-20: admin sign-in strength, super admin recovery, mail DNS ----

    private val noPasskey get() = finding(FindingKind.ADMIN_NO_PASSKEY, minor = null, details = mapOf("superAdmin" to true, "twoSvProtected" to true))
    private val noRecovery get() = finding(FindingKind.SUPER_ADMIN_NO_RECOVERY, minor = null, details = emptyMap())
    private fun dnsGap(vararg gaps: String, spfCount: Int? = null) =
        finding(FindingKind.MAIL_DNS_GAP, seatId = null, minor = null, details = mapOf("domain" to "example.com", "gaps" to gaps.toList()) + (spfCount?.let { mapOf("spfCount" to it) } ?: emptyMap()))

    @Test
    fun `an admin without a passkey gets one review of the account, on an admin seat too, verbatim`() {
        val review = ProposalRules.propose(ctx(listOf(noPasskey), adminSeats = setOf(seat), connectedAdminSeat = seat)).single()
        assertThat(review.kind).isEqualTo(ProposalKind.REVIEW)
        assertThat(review.subjectId).isEqualTo(seat)
        assertThat(review.about).isEqualTo(FindingKind.ADMIN_NO_PASSKEY)
        assertThat(review.reviewUrl).isEqualTo(ProposalRules.CONSOLE_USERS)
        assertThat(review.monthlyMinor).isNull()
        assertThat(review.realisable).isEqualTo(Realisable.NONE)
        assertThat(review.explanation).isEqualTo(
            "This admin account has no passkey or security key, so its second sign-in step can be phished. Ask its owner to add a passkey " +
                "under their Google Account's security settings, and consider requiring security keys for admin accounts.",
        )
        val phone = ProposalRules.propose(ctx(listOf(noPasskey.copy(details = noPasskey.details + ("phoneCodeOn" to "2026-11-02"))))).single()
        assertThat(phone.explanation).isEqualTo(
            "This admin account has no passkey or security key, so its second sign-in step can be phished. It signed in with a code sent to a phone " +
                "on 2 November 2026. Ask its owner to add a passkey under their Google Account's security settings, and consider requiring security keys for admin accounts.",
        )
        assertThat(ProposalText.adminNoPasskey(null)).isEqualTo(review.explanation)
    }

    @Test
    fun `a super admin with no recovery details gets one review, verbatim`() {
        val review = ProposalRules.propose(ctx(listOf(noRecovery), adminSeats = setOf(seat))).single()
        assertThat(review.kind).isEqualTo(ProposalKind.REVIEW)
        assertThat(review.subjectId).isEqualTo(seat)
        assertThat(review.about).isEqualTo(FindingKind.SUPER_ADMIN_NO_RECOVERY)
        assertThat(review.reviewUrl).isEqualTo(ProposalRules.CONSOLE_USERS)
        assertThat(review.explanation).isEqualTo(
            "Google shows no recovery email or recovery phone on this super admin account. If its password or second step is lost, getting back in " +
                "needs another super admin or Google support. Add both, and keep them current.",
        )
    }

    @Test
    fun `a mail DNS gap gets one domain review, one sentence per gap in order, linking the first gap's guide`() {
        val review = ProposalRules.propose(ctx(listOf(dnsGap("MX_NONE", "SPF_MULTIPLE", "DMARC_INVALID", spfCount = 2)))).single()
        assertThat(review.kind).isEqualTo(ProposalKind.REVIEW)
        assertThat(review.subjectType).isEqualTo(SubjectType.DOMAIN)
        assertThat(review.subjectId).isNull()
        assertThat(review.about).isEqualTo(FindingKind.MAIL_DNS_GAP)
        assertThat(review.reviewUrl).isEqualTo(ProposalRules.HELP_MX)
        assertThat(review.explanation).isEqualTo(
            "example.com has no MX record, so mail for it is not routed to Google. " +
                "example.com publishes 2 SPF records; receivers must treat that as an error, so none of them counts. " +
                "example.com's DMARC record has no valid policy (p=). " +
                "These are public DNS records, set where your domain's DNS is hosted, not in the Admin console.",
        )
        assertThat(ProposalRules.propose(ctx(listOf(dnsGap("SPF_PASS_ALL", "DMARC_NONE")))).single().reviewUrl).isEqualTo(ProposalRules.HELP_SPF)
        assertThat(ProposalRules.propose(ctx(listOf(dnsGap("DMARC_MULTIPLE")))).single().reviewUrl).isEqualTo(ProposalRules.HELP_DMARC)
        assertThat(ProposalRules.HELP_SPF).isEqualTo("https://knowledge.workspace.google.com/admin/security/set-up-spf")
        assertThat(ProposalRules.HELP_DMARC).isEqualTo("https://knowledge.workspace.google.com/admin/security/set-up-dmarc")
        assertThat(ProposalRules.HELP_MX).isEqualTo("https://knowledge.workspace.google.com/admin/domains/set-up-mx-records-for-google-workspace")
    }

    @Test
    fun `every mail DNS sentence is the spec's`() {
        val d = "example.com"
        val gaps = com.licencereclaim.dns.MailDnsGap.entries
        assertThat(ProposalText.mailDnsGap(d, gaps, spfCount = 3)).isEqualTo(
            "example.com has no MX record, so mail for it is not routed to Google. " +
                "example.com publishes no SPF record, so receivers cannot tell which servers may send its mail. " +
                "example.com publishes 3 SPF records; receivers must treat that as an error, so none of them counts. " +
                "example.com's SPF record ends in \"+all\" or a bare \"all\", which lets any server send as it. " +
                "example.com publishes no DMARC policy. " +
                "example.com publishes more than one DMARC record; receivers ignore them all. " +
                "example.com's DMARC record has no valid policy (p=). " +
                "These are public DNS records, set where your domain's DNS is hosted, not in the Admin console.",
        )
        assertThat(ProposalText.mailDnsGap(d, listOf(com.licencereclaim.dns.MailDnsGap.SPF_MULTIPLE))).describedAs("a count that was not kept is not invented")
            .startsWith("example.com publishes more than one SPF record;")
    }

    private fun look(
        mx: com.licencereclaim.dns.MxStatus? = com.licencereclaim.dns.MxStatus.GOOGLE,
        spf: com.licencereclaim.dns.SpfStatus? = com.licencereclaim.dns.SpfStatus.GOOGLE,
        dmarc: com.licencereclaim.dns.DmarcStatus? = com.licencereclaim.dns.DmarcStatus.ENFORCED,
        fetched: Boolean = true,
    ) = MailDnsLook(com.licencereclaim.persistence.MailDnsRecord("example.com", fetched, null, t0, mx, spf, dmarc, null, null, com.licencereclaim.dns.DkimStatus.FOUND))

    @Test
    fun `a mail DNS review says only what this scan saw -- a fixed gap goes, the one left stays, and the link follows it`() {
        val f = dnsGap("SPF_NONE", "DMARC_NONE").let { it.copy(details = it.details + ("gapsSeenOn" to mapOf("SPF_NONE" to "2026-10-28", "DMARC_NONE" to "2026-10-28"))) }
        val both = ProposalRules.propose(ctx(listOf(f)).copy(mailDnsLook = look(spf = com.licencereclaim.dns.SpfStatus.NONE, dmarc = com.licencereclaim.dns.DmarcStatus.NONE))).single()
        assertThat(both.explanation).startsWith("example.com publishes no SPF record").contains("example.com publishes no DMARC policy.")
        assertThat(both.reviewUrl).isEqualTo(ProposalRules.HELP_SPF)

        val one = ProposalRules.mailDnsReviews(ctx(listOf(f)).copy(mailDnsLook = look(dmarc = com.licencereclaim.dns.DmarcStatus.NONE))).single()
        assertThat(one.explanation).isEqualTo(
            "example.com publishes no DMARC policy. These are public DNS records, set where your domain's DNS is hosted, not in the Admin console.",
        )
        assertThat(one.reviewUrl).isEqualTo(ProposalRules.HELP_DMARC)
        assertThat(one.key).isEqualTo(both.key)
    }

    @Test
    fun `a gap this scan could not look up is never stated as current -- it says when it was last seen`() {
        val f = dnsGap("DMARC_NONE").let { it.copy(details = it.details + ("gapsSeenOn" to mapOf("DMARC_NONE" to "2026-10-21"))) }
        val unknown = ProposalRules.mailDnsReviews(ctx(listOf(f)).copy(mailDnsLook = look(dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN))).single()
        assertThat(unknown.explanation).isEqualTo(
            "example.com's DMARC policy could not be looked up on the scan of 28 October 2026; it was last seen missing on 21 October 2026. " +
                "These are public DNS records, set where your domain's DNS is hosted, not in the Admin console.",
        )
        assertThat(unknown.reviewUrl).isEqualTo(ProposalRules.HELP_DMARC)
        assertThat(ProposalRules.mailDnsReviews(ctx(listOf(f)).copy(mailDnsLook = look(fetched = false, mx = null, spf = null, dmarc = null))).single().explanation)
            .describedAs("a look that did not run").startsWith("example.com's DMARC policy could not be looked up on the scan of 28 October 2026;")
        assertThat(ProposalRules.mailDnsReviews(ctx(listOf(f)).copy(mailDnsLook = MailDnsLook(null))).single().explanation)
            .describedAs("no look recorded").contains("could not be looked up")

        // A carried gap (ruling 482) beside a current one, each in its own words and in the review's order.
        val carried = dnsGap("SPF_NONE").let {
            it.copy(details = it.details + ("gapsUnknown" to listOf("DMARC_NONE")) + ("gapsSeenOn" to mapOf("SPF_NONE" to "2026-10-28", "DMARC_NONE" to "2026-10-21")))
        }
        assertThat(ProposalRules.propose(ctx(listOf(carried)).copy(mailDnsLook = look(spf = com.licencereclaim.dns.SpfStatus.NONE, dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN))).single().explanation)
            .isEqualTo(
                "example.com publishes no SPF record, so receivers cannot tell which servers may send its mail. " +
                    "example.com's DMARC policy could not be looked up on the scan of 28 October 2026; it was last seen missing on 21 October 2026. " +
                    "These are public DNS records, set where your domain's DNS is hosted, not in the Admin console.",
            )
    }

    @Test
    fun `every gap has its own could-not-look-up words, and a review whose gaps are all fixed while another record is unknown says so`() {
        val all = dnsGap("MX_NONE", "SPF_PASS_ALL", "DMARC_INVALID")
        val text = ProposalRules.mailDnsReviews(ctx(listOf(all)).copy(mailDnsLook = look(mx = com.licencereclaim.dns.MxStatus.UNKNOWN, spf = com.licencereclaim.dns.SpfStatus.UNKNOWN, dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN))).single().explanation
        // No gapsSeenOn kept (a finding from before it existed): the finding's last sighting, t0's date.
        assertThat(text).contains("example.com's MX record could not be looked up on the scan of 28 October 2026; it was last seen missing on 1 October 2026.")
            .contains("example.com's SPF record could not be looked up on the scan of 28 October 2026; it was last seen ending in \"+all\" or a bare \"all\" on 1 October 2026.")
            .contains("example.com's DMARC record could not be looked up on the scan of 28 October 2026; it was last seen with no valid policy (p=) on 1 October 2026.")
        assertThat(ProposalText.mailDnsGapUnknown("example.com", com.licencereclaim.dns.MailDnsGap.SPF_MULTIPLE, LocalDate.of(2026, 10, 28), LocalDate.of(2026, 10, 1)))
            .isEqualTo("example.com's SPF record could not be looked up on the scan of 28 October 2026; it was last seen as more than one record on 1 October 2026.")
        assertThat(ProposalText.mailDnsGapUnknown("example.com", com.licencereclaim.dns.MailDnsGap.DMARC_MULTIPLE, LocalDate.of(2026, 10, 28), LocalDate.of(2026, 10, 1)))
            .isEqualTo("example.com's DMARC record could not be looked up on the scan of 28 October 2026; it was last seen as more than one record on 1 October 2026.")
        assertThat(ProposalText.mailDnsGapUnknown("example.com", com.licencereclaim.dns.MailDnsGap.SPF_NONE, LocalDate.of(2026, 10, 28), LocalDate.of(2026, 10, 1)))
            .isEqualTo("example.com's SPF record could not be looked up on the scan of 28 October 2026; it was last seen missing on 1 October 2026.")

        val fixed = ProposalRules.mailDnsReviews(ctx(listOf(dnsGap("SPF_NONE"))).copy(mailDnsLook = look(mx = com.licencereclaim.dns.MxStatus.UNKNOWN))).single()
        assertThat(fixed.explanation).isEqualTo(
            "The gaps this review named were not found on the scan of 28 October 2026, but example.com's MX record could not be looked up then, " +
                "so Radar keeps it open until it can check. These are public DNS records, set where your domain's DNS is hosted, not in the Admin console.",
        )
        assertThat(fixed.reviewUrl).isEqualTo(ProposalRules.HELP_MX)
        assertThat(ProposalRules.mailDnsReviews(ctx(listOf(dnsGap("SPF_NONE"))).copy(mailDnsLook = look()))).describedAs("all fixed and known: nothing to say").isEmpty()
        assertThat(ProposalRules.mailDnsReviews(ctx(listOf(dnsGap("SPF_NONE").copy(adminState = AdminState.SNOOZED))).copy(mailDnsLook = look(spf = com.licencereclaim.dns.SpfStatus.NONE))))
            .describedAs("a snoozed finding's open review is still reworded").hasSize(1)
    }

    @Test
    fun `each new review is raised once per finding, not again after Done or expiry, and again on a new finding`() {
        for (f in listOf(noPasskey, noRecovery, dnsGap("DMARC_NONE"))) {
            val key = ProposalRules.propose(ctx(listOf(f))).single().key
            assertThat(ProposalRules.propose(ctx(listOf(f)).copy(raisedReviews = mapOf(key to setOf(f.id))))).describedAs("${f.kind} raised before on this finding").isEmpty()
            assertThat(ProposalRules.propose(ctx(listOf(f)).copy(raisedReviews = mapOf(key to setOf(UUID.randomUUID()))))).describedAs("${f.kind} on a new finding").hasSize(1)
            assertThat(ProposalRules.propose(ctx(listOf(f), openKeys = setOf(key)))).isEmpty()
            assertThat(ProposalRules.propose(ctx(listOf(f.copy(adminState = AdminState.SNOOZED))))).isEmpty()
            assertThat(ProposalRules.propose(ctx(listOf(f)).copy(ignoredKinds = setOf(f.kind)))).isEmpty()
        }
        assertThat(ProposalRules.propose(ctx(listOf(dnsGap())))).describedAs("a finding with no gap listed raises nothing").isEmpty()
    }

    @Test
    fun `a review's key names the finding kind it is about, and no other key does`() {
        val seat = UUID.randomUUID()
        assertThat(ProposalKey.about(ProposalKey.of(ProposalKind.REVIEW, seat, null, FindingKind.ADMIN_NO_PASSKEY))).isEqualTo(FindingKind.ADMIN_NO_PASSKEY)
        assertThat(ProposalKey.about(ProposalKey.of(ProposalKind.REVIEW, null, null, FindingKind.MAIL_DNS_GAP))).isEqualTo(FindingKind.MAIL_DNS_GAP)
        assertThat(ProposalKey.about(ProposalKey.of(ProposalKind.REVIEW, seat, null))).describedAs("an older review's key").isNull()
        assertThat(ProposalKey.about(ProposalKey.of(ProposalKind.RELEASE_LICENCE, seat, "1010020027"))).isNull()
        assertThat(ProposalKey.about("REVIEW|domain||NOT_A_KIND")).isNull()
        assertThat(ProposalKey.about("garbage")).isNull()
    }
}
