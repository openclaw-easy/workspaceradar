package com.licencereclaim.ask

import com.licencereclaim.adminlog.LeaverChecklistService
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.CustomerStorage
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.get
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Spec 2026-11-20 §3 and §6: stored rows only, the tenant's own, the screens' own figures, and the budget (ruling 334). */
@Import(StatementCounter.Wrapper::class)
class AskServiceTest : AgentTestBase() {
    @Autowired lateinit var ask: AskService
    @Autowired lateinit var prices: SkuPriceRepository
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var findingRepo: FindingRepository
    @Autowired lateinit var leaverChecklists: LeaverChecklistService

    /** Passes every call through to [delegate] until armed; armed, any call to Google throws and is counted (ruling 276). */
    private class Tripwire(private val delegate: GoogleWorkspaceClient) : InvocationHandler {
        @Volatile var armed = false
        val calls = AtomicInteger()
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            val a = args ?: emptyArray()
            if (method.declaringClass == Any::class.java) return method.invoke(delegate, *a)
            if (armed) {
                calls.incrementAndGet()
                throw IllegalStateException("Ask Radar called Google: ${method.name}")
            }
            return try { method.invoke(delegate, *a) } catch (e: InvocationTargetException) { throw e.targetException }
        }
    }

    /** The fixture domain on Business Standard only, using 100 GB: the edition card recommends Starter (as `EditionFitApiTest`). */
    private val standardDomain = object : GoogleWorkspaceClient by FixtureDomain.client {
        override fun listLicenceAssignments(): List<LicenceAssignment> =
            FixtureDomain.client.listLicenceAssignments().map { it.copy(skuId = "1010020028", skuName = "Google Workspace Business Standard") }
        override fun getCustomerStorage(date: LocalDate): CustomerStorage = CustomerStorage(true, date, 100L * 1024, null)
        override fun hasVaultActivity(start: Instant, end: Instant): Boolean? = false
    }

    private fun total(t: UUID, jobId: UUID, query: String): Long = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/seats?size=1$query") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )["totalCount"].asLong()

    private fun counted(a: AskAnswer): Long = a.figures.first { it.unit == AskUnit.COUNT }.value

    @Test
    fun `every question is answered from stored rows, with Google out of reach (ruling 276)`() {
        seedPrices()
        val tenant = tenants.create("C-ask-tripwire", "ask-tripwire.test")
        val wire = Tripwire(FixtureDomain.client)
        val client = Proxy.newProxyInstance(GoogleWorkspaceClient::class.java.classLoader, arrayOf(GoogleWorkspaceClient::class.java), wire) as GoogleWorkspaceClient
        val ran = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        wire.armed = true
        val t = tenants.find(tenant.id)!!
        val job = jobs.find(tenant.id, ran.id)!!
        val answers = AskQuestion.entries.associateWith { ask.answer(t, job, it) }
        assertThat(wire.calls.get()).describedAs("calls to Google while asking").isZero()
        assertThat(answers.keys).containsExactlyInAnyOrderElementsOf(AskQuestion.entries)
        assertThat(answers.values).allSatisfy { assertThat(it.sentence).isNotBlank() }
        answers.values.forEach { AskFixtures.honest(it) }
    }

    @Test
    fun `each people answer counts exactly the list its link opens, and the idle figure is Home's (Rule 9)`() {
        val (t, j) = runFixtureScan("ask-rule9")
        val tenant = tenants.find(t)!!
        val job = jobs.find(t, j)!!
        val savings = ask.answer(tenant, job, AskQuestion.SAVINGS_WHEN)
        assertThat(counted(savings)).isGreaterThan(0).isEqualTo(total(t, j, "&state=DORMANT&licensed=true"))
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home?jobId=$j") { signedIn(t) }.andReturn().response.contentAsString)["number"]
        assertThat(counted(savings)).isEqualTo(home["count"].asLong())
        assertThat(savings.figures.single { it.unit == AskUnit.MONEY_MONTHLY }.value).isEqualTo(home["monthlyMinor"].asLong())
        assertThat(counted(ask.answer(tenant, job, AskQuestion.SUSPENDED_LICENSED))).isEqualTo(total(t, j, "&suspended=true&licensed=true"))
        assertThat(counted(ask.answer(tenant, job, AskQuestion.LAST_LOGIN_WRONG))).isEqualTo(total(t, j, "&lastLoginMisleading=true"))
    }

    @Test
    fun `never used counts the People list once Radar has watched the licences for 30 days`() {
        val (t, first) = runFixtureScan("ask-never-used")
        jdbc.sql("update scan_job set started_at = started_at - interval '31 days' where id = ?").param(first).update()
        val second = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val a = ask.answer(tenants.find(t)!!, jobs.find(t, second.id)!!, AskQuestion.NEVER_USED)
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(counted(a)).isEqualTo(total(t, second.id, "&neverUsed=true"))
        val joined = ask.answer(tenants.find(t)!!, jobs.find(t, second.id)!!, AskQuestion.JOINED_LEFT)
        assertThat(joined.state).describedAs("a previous scan exists now").isEqualTo(AskState.ANSWERED)
    }

    @Test
    fun `the edition and unassigned answers say the figures their screens show (Rule 9)`() {
        seedPrices()
        val tenant = tenants.create("C-ask-edition", "ask-edition.test")
        prices.upsertOverride(tenant.id, "1010020028", Money(1360, Currency.EUR), "admin@ask-edition.test")
        prices.upsertOverride(tenant.id, "1010020027", Money(680, Currency.EUR), "admin@ask-edition.test")
        val ran = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, standardDomain, FixtureDomain.TODAY)
        prices.upsertCommitment(tenant.id, "1010020028", FixtureDomain.EXPECTED_TOTAL_SEATS + 10)
        val t = tenants.find(tenant.id)!!
        val job = jobs.find(tenant.id, ran.id)!!

        val fit = objectMapper.readTree(mockMvc.get("/api/v1/scans/${job.id}/edition-fit") { signedIn(t.id) }.andReturn().response.contentAsString)
        assertThat(fit["state"].asText()).isEqualTo("RECOMMENDED")
        assertThat(ask.answer(t, job, AskQuestion.CHEAPER_EDITION).figures.single().value).isEqualTo(fit["monthlySaving"]["minorUnits"].asLong())

        val unassigned = objectMapper.readTree(mockMvc.get("/api/v1/tenant/unassigned-seats") { signedIn(t.id) }.andReturn().response.contentAsString)
        val paid = ask.answer(t, job, AskQuestion.PAID_UNASSIGNED)
        assertThat(paid.figures.single { it.unit == AskUnit.MONEY_MONTHLY }.value).isEqualTo(unassigned["monthlyValue"]["minorUnits"].asLong())
    }

    /** Every id an answer names: its seats, its linked proposals, its buttons' proposals, and those in its links. */
    private fun ids(a: AskAnswer): Set<String> =
        (a.items.flatMap { listOfNotNull(it.seatId, it.proposalId) } + a.next.flatMap { it.proposalIds }).map { it.toString() }.toSet() +
            (a.items.mapNotNull { it.href } + a.next.mapNotNull { it.href } + listOfNotNull(a.listHref)).flatMap { UUID_TEXT.findAll(it).map { m -> m.value }.toList() }

    @Test
    fun `no answer names another tenant's seat or proposal (tenant isolation)`() {
        val (a, ja) = runFixtureScan("ask-iso-a")
        val (b, jb) = runFixtureScan("ask-iso-b")
        val now = Instant.now()
        val today = LocalDate.now(ZoneOffset.UTC).plusDays(1)
        fun proposalIds(t: UUID) = proposalRepo.open(t, now, today).map { it.id.toString() }.toSet()
        assertThat(proposalIds(b)).describedAs("the other tenant has open proposals to leak").isNotEmpty()
        val bIds = proposalIds(b) + (seats.emails(b).keys + findingRepo.open(b).map { it.id }).map { it.toString() }
        val tenant = tenants.find(a)!!
        val job = jobs.find(a, ja)!!
        val named = AskQuestion.entries.flatMap { ids(ask.answer(tenant, job, it)) }.toSet()
        assertThat(named intersect proposalIds(a)).describedAs("some answer links this tenant's own proposals").isNotEmpty()
        assertThat(named intersect bIds).describedAs("ids of tenant B in tenant A's answers").isEmpty()
        assertThat(proposalIds(a) + seats.emails(a).keys.map { it.toString() }).describedAs("every id named is tenant A's").containsAll(named)
        assertThat(jobs.find(a, jb)).describedAs("tenant B's scan is not tenant A's").isNull()
    }

    @Test
    fun `the idle and last-sign-in counts are People's seatRowCount, and every misread row is listed`() {
        val (t, j) = runFixtureScan("ask-rowcount")
        val tenant = tenants.find(t)!!
        val job = jobs.find(t, j)!!
        val idle = ask.answer(tenant, job, AskQuestion.SAVINGS_WHEN)
        assertThat(counted(idle)).isEqualTo(results.seatRowCount(t, j, com.licencereclaim.dormancy.DormancyState.DORMANT, licensed = true).toLong())
        val missed = ask.answer(tenant, job, AskQuestion.LAST_LOGIN_WRONG)
        val rows = results.seatRowCount(t, j, null, lastLoginMisleadingOnly = true)
        assertThat(rows).isPositive()
        assertThat(counted(missed)).isEqualTo(rows.toLong())
        assertThat(missed.items.size + missed.moreCount).describedAs("listed plus the rest").isEqualTo(rows)
    }

    @Test
    fun `the add-on answer lists every line it counts (count equals list)`() {
        val readAll = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun listAddOnAssignments(): AddOnListing = AddOnListing(emptyList(), AddOnProducts.IDS.associateWith { AddOnRead.READ })
        }
        seedPrices()
        val tenant = tenants.create("C-ask-addons", "ask-addons.test")
        val ran = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, readAll, FixtureDomain.TODAY)
        val held = seats.emails(tenant.id).keys.sorted().take(AskAnswers.MAX_ITEMS + 2)
        findingRepo.reconcile(
            tenant.id, ran.id, Instant.now(),
            held.map { FindingCandidate(FindingKind.ADDON_ON_IDLE_SEAT, SubjectType.SEAT, it, "1010380002", null, null, null, Confidence.HIGH, mapOf("productId" to "101038", "holder" to "DORMANT")) },
            findingRepo.open(tenant.id).map { it.key }.toSet(),
        )
        val a = ask.answer(tenants.find(tenant.id)!!, jobs.find(tenant.id, ran.id)!!, AskQuestion.ADDONS_ON_IDLE)
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(counted(a)).isEqualTo(held.size.toLong())
        assertThat(a.items.size + a.moreCount).isEqualTo(held.size)
    }

    @Test
    fun `leavers and joined-or-left link only the checklists People shows (ruling 322)`() {
        val logRead = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>): AdminLogListing = AdminLogListing.allRead(emptyList())
        }
        seedPrices()
        val tenant = tenants.create("C-ask-leavers", "ask-leavers.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, logRead, FixtureDomain.TODAY)
        val without = FixtureDomain.clientWithout("bs-dormant-0")
        val gone = object : GoogleWorkspaceClient by without {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>): AdminLogListing = AdminLogListing.allRead(emptyList())
        }
        val second = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, gone, FixtureDomain.TODAY)
        val t = tenants.find(tenant.id)!!
        val job = jobs.find(tenant.id, second.id)!!
        val shown = leaverChecklists.forScan(t, job).map { it.entry.seatId }.toSet()
        assertThat(shown).describedAs("People shows a Leavers checklist on this scan").isNotEmpty()

        val leaving = ask.answer(t, job, AskQuestion.LEAVERS)
        assertThat(leaving.listHref).isEqualTo(PeopleAnswers.LEAVERS_ANCHOR)

        val joined = ask.answer(t, job, AskQuestion.JOINED_LEFT)
        val goneItems = joined.items.filter { it.href != null }
        assertThat(goneItems).describedAs("the gone account's checklist is linked").isNotEmpty()
        assertThat(goneItems).allSatisfy { assertThat(it.seatId).isIn(shown); assertThat(it.href).isEqualTo("/people#leaver-${it.seatId}") }
    }

    @Test
    fun `each answer stays within its measured statement ceiling and a generous 3 s (ruling 334)`() {
        val (t, j) = runFixtureScan("ask-budget")
        val tenant = tenants.find(t)!!
        val job = jobs.find(t, j)!!
        AskQuestion.entries.forEach { ask.answer(tenant, job, it) }
        assertThat(STATEMENT_CEILINGS.keys).containsExactlyInAnyOrderElementsOf(AskQuestion.entries)
        AskQuestion.entries.forEach { q ->
            val start = System.nanoTime()
            val (_, statements) = StatementCounter.counting { ask.answer(tenant, job, q) }
            val ms = (System.nanoTime() - start) / 1_000_000
            assertThat(statements).describedAs("$q: SQL statements on a 316-seat domain").isLessThanOrEqualTo(STATEMENT_CEILINGS.getValue(q))
            assertThat(ms).describedAs("$q: ms").isLessThan(3_000)
        }
    }

    private companion object {
        val UUID_TEXT = Regex("""[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""")

        /**
         * Ruling 334: each question's statements, measured on the fixture scan (one finished scan, billing off). They replace spec
         * §3's "at most eight queries": the answers reuse the screens' readers, each several statements. A rise is a deliberate edit.
         */
        val STATEMENT_CEILINGS = mapOf(
            AskQuestion.SAVINGS_WHEN to 12, AskQuestion.SUSPENDED_LICENSED to 7, AskQuestion.NEVER_USED to 6, AskQuestion.CHEAPER_EDITION to 11,
            AskQuestion.GEMINI_NO_ACTIVITY to 2, AskQuestion.ADDONS_ON_IDLE to 8, AskQuestion.PAID_UNASSIGNED to 9, AskQuestion.LEAVERS to 14,
            AskQuestion.JOINED_LEFT to 5, AskQuestion.LAST_LOGIN_WRONG to 3, AskQuestion.ADMINS_NO_2SV to 5, AskQuestion.WHO_ADMINS to 5,
            AskQuestion.FORWARDING_OUTSIDE to 5, AskQuestion.ADMIN_CHANGES to 9, AskQuestion.MAIL_ACCESS to 4,
        )
    }
}
