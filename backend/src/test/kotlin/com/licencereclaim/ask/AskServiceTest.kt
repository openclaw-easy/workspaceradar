package com.licencereclaim.ask

import com.licencereclaim.adminlog.LeaverChecklistService
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.billing.seedFinishedScan
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.AiAddOnListing
import com.licencereclaim.google.ForwardingActivity
import com.licencereclaim.google.ForwardingEvent
import com.licencereclaim.google.GeminiActivity
import com.licencereclaim.google.CustomerStorage
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.scan.SavingsRecomputeService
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
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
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
    @Autowired lateinit var recompute: SavingsRecomputeService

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
        // Each tenant's open proposals as the service reads them: its own today, from scanOf.
        fun proposalIds(t: UUID) = proposalRepo.open(t, now, ask.scanOf(tenants.find(t)!!, jobs.latestFinished(t)!!).today).map { it.id.toString() }.toSet()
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

    /** The fixture with a Gemini Business seat (no Gemini activity) and one forwarding event to an outside domain. */
    private val wiredDomain = object : GoogleWorkspaceClient by FixtureDomain.client {
        override fun listAiAddOnAssignments(): AiAddOnListing =
            AiAddOnListing(listOf(LicenceAssignment("bs-dormant-0", "101068", "1010680001", "Gemini Business")), fetched = true)
        override fun getGeminiActivity(start: Instant, end: Instant, userEmails: Collection<String>): GeminiActivity =
            GeminiActivity(emptyMap(), fetched = true, windowStart = start, windowEnd = end)
        override fun getMailForwardingEvents(start: Instant, end: Instant): ForwardingActivity =
            ForwardingActivity(listOf(ForwardingEvent("bp-active-0@fixture.example", "gmail.com", end.minusSeconds(86_400 * 5))), true, start, end)
    }

    @Test
    fun `the service hands each answer the inputs its ruling names (wiring)`() {
        seedPrices()
        val tenant = tenants.create("C-ask-wiring", "ask-wiring.test")
        val first = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, wiredDomain, FixtureDomain.TODAY)
        jdbc.sql("update scan_job set started_at = started_at - interval '31 days' where id = ?").param(first.id).update()
        val second = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, wiredDomain, FixtureDomain.TODAY)
        val job = jobs.find(tenant.id, second.id)!!

        // NEVER_USED: a finding last seen on the older scan is not in the figure; only those last seen on this one are.
        val seat = seats.emails(tenant.id).keys.sorted().first()
        findingRepo.reconcile(
            tenant.id, first.id, Instant.now(),
            listOf(FindingCandidate(FindingKind.NEVER_USED_LICENCE, SubjectType.SEAT, seat, "old-sku", 99_900, Currency.EUR, PriceProvenance.ADMIN_DECLARED, Confidence.HIGH)),
            findingRepo.open(tenant.id).map { it.key }.toSet(),
        )
        val onThisScan = findingRepo.open(tenant.id).filter { it.kind == FindingKind.NEVER_USED_LICENCE && it.lastScanJobId == job.id && it.currency == Currency.EUR }
        val never = ask.answer(tenants.find(tenant.id)!!, job, AskQuestion.NEVER_USED)
        assertThat(never.state).isEqualTo(AskState.ANSWERED)
        assertThat(never.figures.firstOrNull { it.unit == AskUnit.MONEY_MONTHLY }?.value ?: 0L)
            .describedAs("the never-used figure, without the older scan's finding").isEqualTo(onThisScan.mapNotNull { it.monthlyMinor }.sum())

        // GEMINI_NO_ACTIVITY: the listing was fetched, so the seats are read and the Gemini Business seat is listed.
        val gemini = ask.answer(tenants.find(tenant.id)!!, job, AskQuestion.GEMINI_NO_ACTIVITY)
        assertThat(gemini.state).isEqualTo(AskState.ANSWERED)
        assertThat(gemini.items.map { it.label }).contains("bs-dormant-0@fixture.example")

        // FORWARDING_OUTSIDE: the seat's address in mixed case still finds its seat (lower-cased keys).
        val forwarder = seatIdByEmailPrefix(tenant.id, "bp-active-0@")
        jdbc.sql("update seat set primary_email = 'BP-Active-0@Fixture.Example' where id = ?").param(forwarder).update()
        val forwarding = ask.answer(tenants.find(tenant.id)!!, job, AskQuestion.FORWARDING_OUTSIDE)
        assertThat(forwarding.items.single().seatId).isEqualTo(forwarder)

        // A USD tenant's answers are in USD: AskScan.currency is the tenant's, so a USD never-used finding is the figure. It is
        // a listed (seat, SKU): the figure covers the licences the list shows, nothing else (ruling 348).
        assertThat(recompute.changeCurrency(tenant.id, Currency.USD)).describedAs("no scan in flight").isNull()
        val (listedSeat, listedSkus) = results.neverUsedSeatSkus(tenant.id, job.id).entries.sortedBy { it.key }.first()
        val usdKey = com.licencereclaim.agent.FindingKey.of(FindingKind.NEVER_USED_LICENCE, listedSeat, listedSkus.sorted().first())
        findingRepo.reconcile(
            tenant.id, job.id, Instant.now(),
            listOf(FindingCandidate(FindingKind.NEVER_USED_LICENCE, SubjectType.SEAT, listedSeat, listedSkus.sorted().first(), 50_000, Currency.USD, PriceProvenance.ADMIN_DECLARED, Confidence.HIGH)),
            findingRepo.open(tenant.id).map { it.key }.toSet() - usdKey,
        )
        val usd = tenants.find(tenant.id)!!
        assertThat(ask.scanOf(usd, job).currency).isEqualTo(Currency.USD)
        val usdOnThisScan = findingRepo.open(tenant.id).filter { it.kind == FindingKind.NEVER_USED_LICENCE && it.lastScanJobId == job.id && it.currency == Currency.USD }
        val usdFigure = ask.answer(usd, job, AskQuestion.NEVER_USED).figures.single { it.unit == AskUnit.MONEY_MONTHLY }
        assertThat(usdFigure.currency).isEqualTo(Currency.USD)
        assertThat(usdFigure.value).isEqualTo(usdOnThisScan.mapNotNull { it.monthlyMinor }.sum()).isPositive()
        val figures = AskQuestion.entries.flatMap { ask.answer(usd, job, it).figures }.filter { it.unit == AskUnit.MONEY_MONTHLY }
        assertThat(figures.map { it.currency }).allSatisfy { assertThat(it).isEqualTo(Currency.USD) }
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
            assertThat(statements).describedAs(
                "$q: SQL statements on a 316-seat domain; over the ceiling, look first at the shared readers it calls " +
                    "(SavingsReader.read, EditionFitService.assess, DomainLicenceService.unassigned, AddOnWatch.read, " +
                    "LeaverChecklistService.forScan, AdminLogReader.briefing/newOn) for a per-row query",
            ).isLessThanOrEqualTo(STATEMENT_CEILINGS.getValue(q))
            assertThat(ms).describedAs("$q: ms").isLessThan(3_000)
        }
    }

    @Test
    fun `before the agent has reconciled the scan, no finding-derived none is said (final review 3)`() {
        val tenant = tenants.create("C-ask-unreconciled", "ask-unreconciled.test")
        // Two finished scans the hook never ran on (as when AgentScanHook.afterScan failed): no finding names either.
        seedFinishedScan(jdbc, tenant.id, 3, startedAt = Instant.now().minus(8, ChronoUnit.DAYS))
        val latest = seedFinishedScan(jdbc, tenant.id, 3)
        // Just finished: inside ruling 360's grace, so a missing reconcile still reads as not finished.
        jdbc.sql("update scan_job set finished_at = now() where id = ?").param(latest).update()
        val t = tenants.find(tenant.id)!!
        val job = jobs.find(tenant.id, latest)!!
        assertThat(findingRepo.touchedByScan(tenant.id, latest)).isFalse()
        for (q in listOf(AskQuestion.LEAVERS, AskQuestion.JOINED_LEFT)) {
            val a = AskFixtures.honest(ask.answer(t, job, q))
            assertThat(a.state).describedAs("$q").isEqualTo(AskState.UNKNOWN)
            assertThat(a.sentence).isEqualTo("Radar has not finished its checks on this scan yet; ask again in a minute.")
        }
        val (ft, fj) = runFixtureScan("ask-reconciled")
        assertThat(findingRepo.touchedByScan(ft, fj)).describedAs("the hook ran on the fixture scan").isTrue()
        assertThat(findingRepo.touchedByScan(tenant.id, fj)).describedAs("tenant-scoped").isFalse()
    }

    @Test
    fun `the hook counts as run 5 minutes after the scan finished, exactly at the boundary (ruling 360)`() {
        val finished = Instant.parse("2026-11-20T10:00:00Z")
        assertThat(AskService.hookSettled(finished, finished.plus(AskService.HOOK_GRACE))).isTrue()
        assertThat(AskService.hookSettled(finished, finished.plus(AskService.HOOK_GRACE).minusMillis(1))).isFalse()
        assertThat(AskService.hookSettled(null, finished.plusSeconds(86_400))).describedAs("never marked finished").isFalse()
    }

    /** Two finished scans no finding names (the hook never ran, or ran and found nothing), the latest finished [minutesAgo]. */
    private fun cleanDomain(tag: String, minutesAgo: Long): Pair<com.licencereclaim.persistence.Tenant, com.licencereclaim.persistence.ScanJob> {
        val tenant = tenants.create("C-ask-$tag", "ask-$tag.test")
        seedFinishedScan(jdbc, tenant.id, 3, startedAt = Instant.now().minus(8, ChronoUnit.DAYS))
        val latest = seedFinishedScan(jdbc, tenant.id, 3, startedAt = Instant.now().minus(minutesAgo + 2, ChronoUnit.MINUTES))
        jdbc.sql("update scan_job set finished_at = now() - make_interval(mins => ?) where id = ?").params(minutesAgo.toInt(), latest).update()
        return tenants.find(tenant.id)!! to jobs.find(tenant.id, latest)!!
    }

    @Test
    fun `a clean domain whose scan finished minutes ago is answered none, one just finished is not yet (ruling 360)`() {
        val (t, job) = cleanDomain("clean-10", minutesAgo = 10)
        assertThat(job.finishedAt).isNotNull()
        assertThat(findingRepo.touchedByScan(t.id, job.id)).isFalse()
        val leavers = AskFixtures.honest(ask.answer(t, job, AskQuestion.LEAVERS))
        assertThat(leavers.state).isEqualTo(AskState.ANSWERED)
        assertThat(leavers.sentence).isEqualTo("No suspended account still holds a licence, and no account has gone since the last scan.")
        val joined = AskFixtures.honest(ask.answer(t, job, AskQuestion.JOINED_LEFT))
        assertThat(joined.state).isEqualTo(AskState.ANSWERED)
        assertThat(joined.sentence).startsWith("Since the scan of").endsWith("no account joined or left the directory.")

        val (rt, recent) = cleanDomain("clean-4", minutesAgo = 4)
        for (q in listOf(AskQuestion.LEAVERS, AskQuestion.JOINED_LEFT)) {
            assertThat(ask.answer(rt, recent, q).state).describedAs("$q, 4 minutes after finishing").isEqualTo(AskState.UNKNOWN)
        }
    }

    @Test
    fun `a tenant west of UTC reads the scan's date and today in its own zone (final review 13)`() {
        val (t, j) = runFixtureScan("ask-la")
        val la = ZoneId.of("America/Los_Angeles")
        tenants.setTimeZone(t, la)
        // 03:00 UTC on a past day: the evening before in Los Angeles.
        val started = Instant.now().minus(1, ChronoUnit.DAYS).atZone(ZoneOffset.UTC).toLocalDate().atTime(3, 0).toInstant(ZoneOffset.UTC)
        jdbc.sql("update scan_job set started_at = ? where id = ?").params(java.sql.Timestamp.from(started), j).update()
        val tenant = tenants.find(t)!!
        val job = jobs.find(t, j)!!
        val before = Instant.now().atZone(la).toLocalDate()
        val s = ask.scanOf(tenant, job)
        val after = Instant.now().atZone(la).toLocalDate()
        val laDay = started.atZone(ZoneOffset.UTC).toLocalDate().minusDays(1)
        assertThat(s.scanOn).isEqualTo(laDay)
        assertThat(s.today).isIn(before, after)
        assertThat(s.zone).isEqualTo(la)
        val savings = ask.answer(tenant, job, AskQuestion.SAVINGS_WHEN, s)
        assertThat(savings.figures.first().source).isEqualTo("People, Idle, scan of ${AskText.date(laDay)}")
        AskQuestion.entries.forEach { AskFixtures.honest(ask.answer(tenant, job, it, s)) }
    }

    @Test
    fun `a PARTIAL scan is answered like any finished scan, honestly (final review 13)`() {
        val (t, j) = runFixtureScan("ask-partial")
        jdbc.sql("update scan_job set status = ? where id = ?").params(ScanStatus.PARTIAL.name, j).update()
        val tenant = tenants.find(t)!!
        val job = jobs.find(t, j)!!
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)
        val answers = AskQuestion.entries.map { AskFixtures.honest(ask.answer(tenant, job, it)) }
        assertThat(answers).allSatisfy { assertThat(it.sentence).isNotBlank() }
        assertThat(counted(answers.single { it.question == AskQuestion.SAVINGS_WHEN })).isEqualTo(total(t, j, "&state=DORMANT&licensed=true"))
    }

    private companion object {
        val UUID_TEXT = Regex("""[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""")

        /**
         * Ruling 334: each question's statements as measured on the fixture scan (one finished scan, billing off), plus 2: room for
         * an unrelated change to a shared reader, while a query per row (316 seats) still fails at once. They replace spec §3's
         * "at most eight queries": the answers reuse the screens' readers, each several statements. Final review (rulings 351, 354):
         * SUSPENDED_LICENSED 7 to 10 (its seatRowCount, and the Leavers section's two reads), NEVER_USED 6 to 7 and LAST_LOGIN_WRONG
         * 3 to 4 (their seatRowCount).
         */
        private val MEASURED = mapOf(
            AskQuestion.SAVINGS_WHEN to 12, AskQuestion.SUSPENDED_LICENSED to 10, AskQuestion.NEVER_USED to 7, AskQuestion.CHEAPER_EDITION to 11,
            AskQuestion.GEMINI_NO_ACTIVITY to 2, AskQuestion.ADDONS_ON_IDLE to 8, AskQuestion.PAID_UNASSIGNED to 9, AskQuestion.LEAVERS to 14,
            AskQuestion.JOINED_LEFT to 5, AskQuestion.LAST_LOGIN_WRONG to 4, AskQuestion.ADMINS_NO_2SV to 5, AskQuestion.WHO_ADMINS to 5,
            AskQuestion.FORWARDING_OUTSIDE to 5, AskQuestion.ADMIN_CHANGES to 9, AskQuestion.MAIL_ACCESS to 4,
        )
        val STATEMENT_CEILINGS = MEASURED.mapValues { it.value + 2 }
    }
}
