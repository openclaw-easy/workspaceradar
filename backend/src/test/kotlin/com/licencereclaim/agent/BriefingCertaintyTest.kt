package com.licencereclaim.agent

import com.licencereclaim.google.CustomerStorage
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.SavingsRecomputeService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The email must never speak with more certainty than the data allows, and every figure stays real
 * and correctly labelled (Rules 3 and 9): real scans of a fake domain through the real hook and composer.
 */
class BriefingCertaintyTest : AgentTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var contexts: ProposalContexts
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var recompute: SavingsRecomputeService
    @Autowired lateinit var decisions: ProposalDecisionService
    @Autowired lateinit var prefs: AgentPreferenceRepository

    private data class Queued(val subject: String, val text: String)

    private fun connected(tag: String, alsoFlexible: Boolean = false): UUID {
        seedPrices(alsoFlexible)
        val t = tenants.create("C-cert-$tag", "cert-$tag.test")
        credentials.save(t.id, "admin@cert-$tag.test", "refresh-$tag", listOf("scope"))
        return t.id
    }

    private fun scan(id: UUID, client: GoogleWorkspaceClient = FixtureDomain.client) =
        orchestrator.runNow(id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    private fun tenant(id: UUID) = tenants.find(id)!!
    private fun open(id: UUID) = proposals.open(id, Instant.now(), LocalDate.now())
    private fun releases(id: UUID) = open(id).filter { it.kind == ProposalKind.RELEASE_LICENCE }

    private fun email(id: UUID, period: String = "2026-W01"): Queued {
        val t = tenant(id)
        composer.compose(t, jobs.latestFinished(id)!!, RoutineKind.WEEKLY_BRIEFING, period, "admin@${t.primaryDomain}", sample = false)
        return jdbc.sql("select subject, rendered_text from agent_message where tenant_id = ? and period_key = ?").params(id, period)
            .query { rs, _ -> Queued(rs.getString(1), rs.getString(2)) }.single()
    }

    /** Three never-signed-in users on Business Standard, created long ago; [partial] dates only partly landed. */
    private fun smallDomain(partial: Set<LocalDate> = emptySet()): FakeGoogleWorkspaceClient {
        val ids = listOf("u1", "u2", "u3")
        val users = ids.map { GoogleUser(it, "$it@fixture.example", false, false, "/", Instant.parse("2020-01-01T00:00:00Z"), null) }
        val licences = ids.map { LicenceAssignment("$it@fixture.example", "Google-Apps", FixtureDomain.SKU_STANDARD, FixtureDomain.SKU_STANDARD) }
        val usage = FixtureDomain.sampleDates.associateWith { ids.map { u -> UsageReportRow(u, mapOf("accounts:last_login_time" to null)) } }
        return FakeGoogleWorkspaceClient(users, licences, usage, partialDates = partial)
    }

    private class Archiving(val domain: GoogleWorkspaceClient, val archived: String?) : GoogleWorkspaceClient by domain {
        override fun listUsers() = domain.listUsers().map { if (it.id == archived) it.copy(archived = true) else it }
    }

    // ---- a scan that could not see everything ----

    @Test
    fun `a partial scan that judged nobody does not say nothing needs your attention`() {
        val id = connected("nobody")
        val job = scan(id, smallDomain(FixtureDomain.sampleDates.toSet()))
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)
        val sample = jdbc.sql("select subject, rendered_text from agent_message where tenant_id = ? and sample").param(id)
            .query { rs, _ -> Queued(rs.getString(1), rs.getString(2)) }.single()
        assertThat(sample.subject).doesNotContain(BriefingTemplate.CLEAN_HEADLINE)
        assertThat(sample.text).contains("I could not judge 3 seats on this scan").doesNotContain(BriefingTemplate.CLEAN_HEADLINE)
    }

    @Test
    fun `a rescan whose reports all came back partial says how much it could not judge`() {
        val id = connected("rescan")
        scan(id)
        scan(id, FixtureDomain.clientWithPartialDates(FixtureDomain.sampleDates.toSet()))
        assertThat(email(id).text).contains("I could not judge ")
    }

    @Test
    fun `a partial scan cannot resolve a never-used finding, and an ignored one stays ignored`() {
        val id = connected("never-used")
        jobs.backdateStartedAt(scan(id).id, Instant.now().minus(Duration.ofDays(31)))
        scan(id)
        val ignored = findings.open(id).filter { it.kind == FindingKind.NEVER_USED_LICENCE }.also { assertThat(it).hasSize(3) }.first()
        findings.setAdminState(id, ignored.id, AdminState.IGNORED, null, "contractor, known")

        scan(id, FixtureDomain.clientWithPartialDates(FixtureDomain.sampleDates.toSet()))
        assertThat(findings.find(id, ignored.id)!!.resolvedAt).isNull()

        scan(id)
        val after = findings.open(id).single { it.key == ignored.key }
        assertThat(after.id).isEqualTo(ignored.id)
        assertThat(after.adminState).isEqualTo(AdminState.IGNORED)
    }

    // ---- figures that changed after the proposal was made ----

    @Test
    fun `a currency change never labels an old figure in the new currency`() {
        val id = connected("currency")
        scan(id)
        val before = releases(id).first()
        assertThat(before.currency).isEqualTo(Currency.EUR)
        val figure = com.licencereclaim.money.MoneyText.grouped(before.monthlyMinor!!)

        recompute.changeCurrency(id, Currency.USD)

        // No USD list price exists, so a rule-made release has no figure left to offer: withdrawn, not relabelled.
        assertThat(releases(id)).isEmpty()
        assertThat(proposals.find(id, before.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(email(id).text).doesNotContain("$figure USD").doesNotContain("$figure EUR")

        // A declared rate and the next scan bring it back, in the new currency, with no cool-down.
        recompute.applyPriceOverride(id, FixtureDomain.SKU_STANDARD, Money(1000, Currency.USD), "admin")
        scan(id)
        val standard = releases(id).filter { it.skuId == FixtureDomain.SKU_STANDARD }
        assertThat(standard).isNotEmpty.allSatisfy {
            assertThat(it.currency).isEqualTo(Currency.USD)
            assertThat(it.monthlyMinor).isEqualTo(1000L)
            assertThat(it.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
        }
    }

    @Test
    fun `a plan change rewrites the realisability and the sentence of what is open, at once`() {
        val id = connected("plan", alsoFlexible = true)
        recompute.changePlan(id, PlanType.FLEXIBLE, null)
        scan(id)
        assertThat(releases(id).map { it.realisable }.toSet()).containsOnly(Realisable.NOW)

        val renewal = LocalDate.of(2027, 3, 1)
        recompute.changePlan(id, PlanType.ANNUAL_COMMITMENT, renewal)

        assertThat(releases(id)).isNotEmpty.allSatisfy {
            assertThat(it.realisable).isEqualTo(Realisable.AT_RENEWAL)
            assertThat(it.explanation).doesNotContain("next billing cycle").contains("at renewal on 1 March 2027")
        }
        // The renewal date alone moves the sentence too.
        recompute.changePlan(id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 6, 1))
        assertThat(releases(id).first().explanation).contains("at renewal on 1 June 2027")
    }

    @Test
    fun `an open proposal's figure follows the declared price, at once and after a rescan`() {
        val id = connected("price")
        scan(id)
        fun enterprise() = releases(id).filter { it.skuId == FixtureDomain.SKU_ENTERPRISE }
        assertThat(enterprise()).isNotEmpty

        recompute.applyPriceOverride(id, FixtureDomain.SKU_ENTERPRISE, Money(1000, Currency.EUR), "admin")
        assertThat(enterprise()).allSatisfy {
            assertThat(it.monthlyMinor).isEqualTo(1000L)
            assertThat(it.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
            assertThat(it.explanation).contains("10.00 EUR")
        }

        scan(id)
        assertThat(enterprise().map { it.monthlyMinor }.toSet()).containsOnly(1000L)
    }

    @Test
    fun `an approved proposal keeps the figure the admin approved`() {
        val id = connected("approved")
        scan(id)
        val release = releases(id).first { it.skuId == FixtureDomain.SKU_ENTERPRISE }
        assertThat(proposals.decide(id, release.id, ProposalState.APPROVED, "admin", DecisionChannel.APP, null, null, Instant.now())).isTrue()

        recompute.applyPriceOverride(id, FixtureDomain.SKU_ENTERPRISE, Money(1000, Currency.EUR), "admin")

        assertThat(proposals.find(id, release.id)!!.monthlyMinor).isEqualTo(release.monthlyMinor)
    }

    @Test
    fun `a release the admin made keeps its row when its price is taken away, with no figure and saying so`() {
        val id = connected("admin-made")
        recompute.applyPriceOverride(id, FixtureDomain.SKU_ENTERPRISE, Money(1000, Currency.EUR), "admin")
        scan(id)
        val rule = releases(id).first { it.skuId == FixtureDomain.SKU_ENTERPRISE }
        val seat = rule.subjectId!!
        // The admin asks for a release of a seat the rules left alone (an ignored seat).
        assertThat(proposals.decide(id, rule.id, ProposalState.DECLINED, "admin", DecisionChannel.APP, null, null, Instant.now())).isTrue()
        val made = decisions.create(tenant(id), seat, ProposalKind.RELEASE_LICENCE, FixtureDomain.SKU_ENTERPRISE) as ProposalOutcome.Created

        recompute.changeCurrency(id, Currency.GBP)

        val row = proposals.find(id, made.id)!!
        assertThat(row.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(row.monthlyMinor).isNull()
        assertThat(row.currency).isNull()
        assertThat(row.provenance).isNull()
        assertThat(row.realisable).isEqualTo(Realisable.NONE)
        assertThat(row.explanation).startsWith(ProposalDecisionService.BY_YOU).contains("No price is known")
    }

    // ---- storage check before a release ----

    /** [smallDomain]'s three seats, all on the one SKU the fixture calls Standard and Google's IDs call Business Starter: 60 GB would be left. */
    private fun withStorage(usedMb: Long?) = object : GoogleWorkspaceClient by smallDomain() {
        override fun getCustomerStorage(date: LocalDate) = CustomerStorage(usedMb != null, date.takeIf { usedMb != null }, usedMb, null, if (usedMb == null) "NO_REPORT_DATA" else null)
    }

    /** All three seats are proposed, so it is their combined effect: nothing would be left. */
    private val tight = "Check storage first: the domain uses about 100 GB, and if every proposed licence is released the pool is about 0 GB."

    @Test
    fun `a rule's release, one the admin makes and every rewrite of them state a tight pool, and a later scan takes it back`() {
        val id = connected("storage", alsoFlexible = true)
        recompute.changePlan(id, PlanType.FLEXIBLE, null)
        scan(id, withStorage(102_400))
        val rule = releases(id).first()
        assertThat(rule.explanation).endsWith("from the next billing cycle. $tight")

        // The admin's own: the same sentence behind "Proposed by you".
        decisions.decide(tenant(id), rule.id, ProposalDecision.DECLINE, null, 7, false, "admin@cert-storage.test")
        val made = decisions.create(tenant(id), rule.subjectId!!, ProposalKind.RELEASE_LICENCE, rule.skuId) as ProposalOutcome.Created
        val mine = proposals.find(id, made.id)!!
        assertThat(mine.explanation).startsWith(ProposalDecisionService.BY_YOU).endsWith(tight)

        // A plan change rewrites what is open, and the sentence survives it.
        recompute.changePlan(id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))
        assertThat(releases(id)).isNotEmpty.allSatisfy { assertThat(it.explanation).contains("at renewal on 1 March 2027").endsWith(tight) }

        // The next scan measures less, or nothing: what is open no longer says it.
        scan(id, withStorage(0))
        assertThat(releases(id)).isNotEmpty.allSatisfy { assertThat(it.explanation).doesNotContain("Check storage") }
        scan(id, withStorage(102_400))
        assertThat(releases(id)).isNotEmpty.allSatisfy { assertThat(it.explanation).endsWith(tight) }
        scan(id, withStorage(null))
        assertThat(releases(id)).isNotEmpty.allSatisfy { assertThat(it.explanation).doesNotContain("Check storage") }
    }

    @Test
    fun `open and new releases are judged together, every rewrite agrees, and a later scan's count updates or removes the sentence`() {
        val id = connected("storage-together", alsoFlexible = true)
        recompute.changePlan(id, PlanType.FLEXIBLE, null)
        val sku = FixtureDomain.SKU_STANDARD
        // Ten seats on Starter's 30 GB: 300 GB in all, of which 200 GB is used. One release is fine; five are not.
        fun domainOf(idle: Int): GoogleWorkspaceClient {
            val users = (0 until 10).map { GoogleUser("u$it", "u$it@fixture.example", false, false, "/", Instant.parse("2020-01-01T00:00:00Z"), null) }
            val licences = users.map { LicenceAssignment(it.primaryEmail, "Google-Apps", sku, sku) }
            val recent = "${FixtureDomain.TODAY.minusDays(2)}T00:00:00.000Z"
            val usage = FixtureDomain.sampleDates.associateWith { users.mapIndexed { i, u -> UsageReportRow(u.id, mapOf("accounts:last_login_time" to if (i < idle) null else recent)) } }
            return object : GoogleWorkspaceClient by FakeGoogleWorkspaceClient(users, licences, usage) {
                override fun getCustomerStorage(date: LocalDate) = CustomerStorage(true, date, 204_800, null)
            }
        }
        val together = "Check storage first: the domain uses about 200 GB, and if every proposed licence is released the pool is about 150 GB."
        scan(id, domainOf(5))
        assertThat(releases(id)).hasSize(5).allSatisfy { assertThat(it.explanation).endsWith(together) }

        // A price or plan change rewrites what is open and keeps the count.
        recompute.changePlan(id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))
        assertThat(releases(id)).hasSize(5).allSatisfy { assertThat(it.explanation).contains("at renewal on 1 March 2027").endsWith(together) }

        // A later scan with one idle seat: the others turned active and are withdrawn, and alone it is fine.
        scan(id, domainOf(1))
        assertThat(releases(id)).hasSize(1).allSatisfy { assertThat(it.explanation).doesNotContain("Check storage") }

        // Three idle again: new ones join the open one, and every sentence, old and new, says the same.
        scan(id, domainOf(3))
        assertThat(releases(id)).hasSize(3).allSatisfy { assertThat(it.explanation).endsWith("the domain uses about 200 GB, and if every proposed licence is released the pool is about 210 GB.") }
    }

    @Test
    fun `the check at the moment of acting reads no storage, and the one that words a sentence does`() {
        val id = connected("storage-lazy")
        val job = scan(id, withStorage(102_400))
        val now = Instant.now()
        val forWording = contexts.forFinishedScan(tenant(id), job, now, LocalDate.now())
        val forActing = contexts.forWriteCheck(tenant(id), job, now, LocalDate.now())
        assertThat(forWording.domainStorage).isNotNull()
        assertThat(forActing.domainStorage).isNull()
        assertThat(forActing).describedAs("all else the same").isEqualTo(forWording.copy(domainStorage = null))
    }

    @Test
    fun `a tight pool never holds a release back, and the fixture's mixed editions make no storage claim`() {
        val id = connected("storage-mixed")
        val mixed = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getCustomerStorage(date: LocalDate) = CustomerStorage(true, date, 999_999_999, null)
        }
        scan(id, mixed)
        assertThat(releases(id)).isNotEmpty.allSatisfy { assertThat(it.explanation).doesNotContain("Check storage") }

        val small = connected("storage-open")
        scan(small, withStorage(102_400))
        assertThat(releases(small)).hasSize(3).allSatisfy { assertThat(it.state).isEqualTo(ProposalState.PROPOSED) }
    }

    // ---- archived users ----

    @Test
    fun `an archived user is not a departed user, and coming back is not a new one`() {
        val id = connected("archived")
        scan(id)
        val seat = seatIdByEmailPrefix(id, "bs-dormant-0@")

        scan(id, Archiving(FixtureDomain.client, "bs-dormant-0"))
        assertThat(findings.open(id).filter { it.kind == FindingKind.USER_GONE && it.subjectId == seat }).isEmpty()
        assertThat(open(id).filter { it.subjectId == seat && it.kind == ProposalKind.REVIEW }).isEmpty()

        scan(id)
        assertThat(findings.open(id).filter { it.kind == FindingKind.NEW_USER && it.subjectId == seat }).isEmpty()
    }

    // ---- what the admin said to leave alone ----

    @Test
    fun `never on a release counts as ignored in the briefing`() {
        val id = connected("never")
        val job = scan(id, smallDomain())
        val release = releases(id).first()
        decisions.decide(tenant(id), release.id, ProposalDecision.DECLINE, "no", 0, true, "admin")

        val facts = composer.factsFor(tenant(id), job, sample = false)!!

        assertThat(facts.idleIgnored).isEqualTo(1)
        assertThat(facts.idle.count).describedAs("the dashboard's count is untouched").isEqualTo(3)
    }

    @Test
    fun `an ignored kind of finding leaves the watch list`() {
        val id = connected("kind")
        val job = scan(id, FixtureDomain.clientWith(admins = setOf("bs-active-0")))
        assertThat(composer.factsFor(tenant(id), job, sample = false)!!.watch.adminRoles).isEqualTo(1)

        prefs.add(id, PreferenceKind.IGNORE_KIND, FindingKind.ADMIN_ROLE.name, "known", "admin")
        assertThat(composer.factsFor(tenant(id), job, sample = false)!!.watch.adminRoles).isZero()
    }
}
