package com.licencereclaim.agent

import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.CustomerStorage
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.LeaverStorageRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.SavingsRecomputeService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Spec 2026-11-05 §5, through real scans, the real hook and the real rewrites: what a leaver's proposals say, and when. */
class LeaverCheckTest : AgentTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var storage: LeaverStorageRepository
    @Autowired lateinit var recompute: SavingsRecomputeService
    @Autowired lateinit var decisions: ProposalDecisionService

    private val holds = "Before deleting the account, transfer its Drive files: Google lets you restore a deleted user for 20 days."
    private val tight = "Check storage first: the domain uses about 100 GB, and without this licence the pool is about 60 GB."

    private fun connected(tag: String, flexible: Boolean = false): UUID {
        seedPrices(flexible)
        val t = tenants.create("C-leaverc-$tag", "leaverc-$tag.test")
        credentials.save(t.id, "admin@leaverc-$tag.test", "refresh-$tag", listOf("scope"))
        if (flexible) recompute.changePlan(t.id, PlanType.FLEXIBLE, null)
        return t.id
    }

    private fun user(id: String, suspended: Boolean = false, archived: Boolean = false) =
        GoogleUser(id, "$id@fixture.example", suspended, archived, "/", Instant.parse("2020-01-01T00:00:00Z"), null)

    /**
     * [users] in a domain where nobody has signed in; all licensed on the one SKU unless named in [unlicensed].
     * [usedMb]: the storage report for the suspended and archived, null for a report Google has no data for.
     */
    private fun domain(users: List<GoogleUser>, usedMb: Map<String, Long>?, poolUsedMb: Long? = null, unlicensed: Set<String> = emptySet()): GoogleWorkspaceClient {
        val licences = users.filter { it.id !in unlicensed }.map { LicenceAssignment(it.primaryEmail, "Google-Apps", FixtureDomain.SKU_STANDARD, FixtureDomain.SKU_STANDARD) }
        val usage = FixtureDomain.sampleDates.associateWith { users.map { u -> UsageReportRow(u.id, mapOf("accounts:last_login_time" to null)) } }
        val fake = FakeGoogleWorkspaceClient(users, licences, usage)
        return object : GoogleWorkspaceClient by fake {
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
                if ("accounts:used_quota_in_mb" !in parameters) return fake.getUserUsageReport(date, parameters)
                return UsageReport(date, usedMb.orEmpty().map { (id, mb) -> UsageReportRow(id, mapOf("accounts:used_quota_in_mb" to mb.toString())) })
            }

            override fun getCustomerStorage(date: LocalDate) =
                CustomerStorage(poolUsedMb != null, date.takeIf { poolUsedMb != null }, poolUsedMb, null, if (poolUsedMb == null) "NO_REPORT_DATA" else null)
        }
    }

    private fun scan(id: UUID, client: GoogleWorkspaceClient) = orchestrator.runNow(id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    private fun tenant(id: UUID) = tenants.find(id)!!
    private fun seat(id: UUID, prefix: String) = seats.emails(id).entries.single { it.value.startsWith(prefix) }.key
    private fun release(id: UUID, seat: UUID) = proposals.open(id, Instant.now(), LocalDate.now().plusDays(1)).single { it.kind == ProposalKind.RELEASE_LICENCE && it.subjectId == seat }

    private val three = listOf(user("leaver", suspended = true), user("idle-1"), user("idle-2"))

    @Test
    fun `a rule's release, one the admin makes and every rewrite carry what the account holds, and a later scan takes it back`() {
        val id = connected("rewrite", flexible = true)
        scan(id, domain(three, mapOf("leaver" to 2048)))
        val leaver = seat(id, "leaver@")
        assertThat(findings.open(id).single { it.subjectId == leaver && it.kind == FindingKind.SUSPENDED_STILL_LICENSED }.details["usedMb"]).isEqualTo(2048)
        val rule = release(id, leaver)
        assertThat(rule.explanation).endsWith("from the next billing cycle. It holds about 2 GB. $holds")

        // The admin's own: the same sentence behind "Proposed by you".
        decisions.decide(tenant(id), rule.id, ProposalDecision.DECLINE, null, 7, false, "admin@leaverc-rewrite.test")
        val made = decisions.create(tenant(id), leaver, ProposalKind.RELEASE_LICENCE, rule.skuId) as ProposalOutcome.Created
        assertThat(proposals.find(id, made.id)!!.explanation).startsWith(ProposalDecisionService.BY_YOU).endsWith("It holds about 2 GB. $holds")

        // A plan change rewrites what is open, and the sentence survives it.
        recompute.changePlan(id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))
        assertThat(release(id, leaver).explanation).contains("at renewal on 1 March 2027").endsWith("It holds about 2 GB. $holds")

        // The next scan measures more: the rewrite says so. Then it cannot tell: the sentence goes, and no zero takes its place.
        scan(id, domain(three, mapOf("leaver" to 5120)))
        assertThat(release(id, leaver).explanation).endsWith("It holds about 5 GB. $holds")
        scan(id, domain(three, null))
        assertThat(release(id, leaver).explanation).doesNotContain("It holds").doesNotContain("Drive")
        assertThat(findings.open(id).single { it.subjectId == leaver && it.kind == FindingKind.SUSPENDED_STILL_LICENSED }.details).doesNotContainKey("usedMb")
    }

    @Test
    fun `the storage check and what the account holds stay in one order through a rewrite`() {
        val id = connected("order", flexible = true)
        scan(id, domain(three, mapOf("leaver" to 2048), poolUsedMb = 102_400))
        val leaver = seat(id, "leaver@")
        assertThat(release(id, leaver).explanation).endsWith("It holds about 2 GB. $holds $tight")
        recompute.changePlan(id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))
        assertThat(release(id, leaver).explanation).endsWith("check before renewal. It holds about 2 GB. $holds $tight")
    }

    @Test
    fun `a dormant enabled seat's release never mentions it, though the report lists it`() {
        val id = connected("enabled", flexible = true)
        scan(id, domain(three, mapOf("leaver" to 2048, "idle-1" to 4096)))
        assertThat(storage.usedMbBySeat(id, jobs.latestFinished(id)!!.id)).containsOnlyKeys(seat(id, "leaver@"))
        assertThat(release(id, seat(id, "idle-1@")).explanation).doesNotContain("It holds").doesNotContain("Drive")
    }

    @Test
    fun `an unlicensed suspended seat and an archived seat are stored, and raise nothing, on any scan`() {
        val id = connected("no-finding")
        val users = three + user("unlicensed", suspended = true) + user("archived", archived = true)
        val client = domain(users, mapOf("unlicensed" to 2048, "archived" to 4096, "leaver" to 1024), unlicensed = setOf("unlicensed"))
        scan(id, client)
        scan(id, client)

        val unlicensed = seat(id, "unlicensed@")
        val archived = seat(id, "archived@")
        assertThat(storage.usedMbBySeat(id, jobs.latestFinished(id)!!.id)).containsKeys(unlicensed, archived)
        assertThat(findings.open(id).filter { it.subjectId == unlicensed || it.subjectId == archived }).isEmpty()
        assertThat(proposals.open(id, Instant.now(), LocalDate.now().plusDays(1)).filter { it.subjectId == unlicensed || it.subjectId == archived }).isEmpty()
    }
}
