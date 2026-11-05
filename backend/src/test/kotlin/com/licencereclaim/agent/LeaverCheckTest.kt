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
import com.licencereclaim.savings.SavingsLabels
import com.licencereclaim.scan.SavingsRecomputeService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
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

    // ---- a departed account ----

    private fun long(d: LocalDate) = d.format(SavingsLabels.longDate)

    private fun acting(d: LocalDate) =
        "This account is no longer in the directory; it went after ${long(d)}. If it was deleted and its Drive files were not transferred, " +
            "Google lets you restore it for 20 days, so act by ${long(d.plusDays(20))} at the latest. Check its mail too."

    private fun closed(d: LocalDate) =
        "This account is no longer in the directory; it went after ${long(d)}. If it was deleted and its Drive files were not transferred, " +
            "Google lets you restore it for 20 days, and that window may already have closed. Check its mail too."

    private fun review(id: UUID, seat: UUID) = proposals.open(id, Instant.now(), LocalDate.now().plusDays(1)).single { it.kind == ProposalKind.REVIEW && it.subjectId == seat }

    /** A scan that started [startedAt] with the user, then this one without: the seat of the departed user. */
    private fun departed(id: UUID, startedAt: Instant): UUID {
        val first = scan(id, domain(three, emptyMap()))
        jobs.backdateStartedAt(first.id, startedAt)
        scan(id, domain(three.filter { it.id != "idle-2" }, emptyMap()))
        return seat(id, "idle-2@")
    }

    private fun setGoneAfter(id: UUID, seat: UUID, json: String) {
        jdbc.sql("update agent_finding set details = ?::jsonb where tenant_id = ? and subject_id = ? and kind = 'USER_GONE'").params(json, id, seat).update()
    }

    @Test
    fun `gone after is the previous scan's start date in the tenant's time zone, and E is twenty days on`() {
        val id = connected("zone")
        val zone = ZoneId.of("Pacific/Auckland")
        tenants.setTimeZone(id, zone)
        // 11:30 UTC is already the next day in Auckland, so a UTC or a Berlin date would be a day out.
        val utcDay = LocalDate.now(ZoneOffset.UTC).minusDays(3)
        val startedAt = utcDay.atTime(11, 30).toInstant(ZoneOffset.UTC)
        val on = startedAt.atZone(zone).toLocalDate()
        assertThat(on).isEqualTo(utcDay.plusDays(1))

        val gone = departed(id, startedAt)

        assertThat(findings.open(id).single { it.kind == FindingKind.USER_GONE }.details["goneAfter"]).isEqualTo(on.toString())
        assertThat(review(id, gone).explanation).isEqualTo(acting(on))
    }

    @Test
    fun `a previous scan long past says the window may have closed`() {
        val id = connected("closed")
        val startedAt = Instant.now().minusSeconds(30L * 24 * 3600)
        val gone = departed(id, startedAt)
        assertThat(review(id, gone).explanation).isEqualTo(closed(startedAt.atZone(tenant(id).timeZone).toLocalDate()))
    }

    @Test
    fun `a later scan rewrites an open review whose window has since passed, resolved finding and all`() {
        val id = connected("rewrite-review")
        val gone = departed(id, Instant.now().minusSeconds(3L * 24 * 3600))
        val row = review(id, gone)
        val longAgo = LocalDate.now(tenant(id).timeZone).minusDays(40)
        setGoneAfter(id, gone, """{"goneAfter":"$longAgo"}""")

        scan(id, domain(three.filter { it.id != "idle-2" }, emptyMap()))

        assertThat(findings.byIds(id, row.findingIds).single().resolvedAt).describedAs("still gone: the finding has resolved").isNotNull()
        assertThat(proposals.find(id, row.id)!!.explanation).isEqualTo(closed(longAgo))
        assertThat(proposals.find(id, row.id)!!.state).isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `a review with no date keeps its sentence, and a decided review is left as it was`() {
        val id = connected("left")
        val gone = departed(id, Instant.now().minusSeconds(3L * 24 * 3600))
        val row = review(id, gone)

        setGoneAfter(id, gone, "{}")
        jdbc.sql("update agent_proposal set explanation = 'older words' where id = ?").param(row.id).update()
        scan(id, domain(three.filter { it.id != "idle-2" }, emptyMap()))
        assertThat(proposals.find(id, row.id)!!.explanation).describedAs("no date, nothing to rewrite from").isEqualTo("older words")

        setGoneAfter(id, gone, """{"goneAfter":"${LocalDate.now().minusDays(40)}"}""")
        decisions.decide(tenant(id), row.id, ProposalDecision.DONE, null, 7, false, "admin@leaverc-left.test")
        scan(id, domain(three.filter { it.id != "idle-2" }, emptyMap()))
        assertThat(proposals.find(id, row.id)!!.explanation).isEqualTo("older words")
    }

    @Test
    fun `the rewrite runs with no open release at all`() {
        val id = connected("only-review")
        val gone = departed(id, Instant.now().minusSeconds(3L * 24 * 3600))
        val row = review(id, gone)
        jdbc.sql("update agent_proposal set state = 'SKIPPED_CHANGED' where tenant_id = ? and kind = 'RELEASE_LICENCE'").param(id).update()
        val longAgo = LocalDate.now(tenant(id).timeZone).minusDays(40)
        setGoneAfter(id, gone, """{"goneAfter":"$longAgo"}""")

        recompute.changePlan(id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1))

        assertThat(proposals.find(id, row.id)!!.explanation).isEqualTo(closed(longAgo))
    }
}
