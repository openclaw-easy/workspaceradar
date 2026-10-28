package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.AdminState
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.PreferenceKind
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class AgentRepositoriesTest : PostgresTestBase() {
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var seats: SeatRepository
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var prefs: AgentPreferenceRepository

    private val now = Instant.parse("2026-10-28T08:00:00Z")

    private fun tenantWithSeat(tag: String): Pair<Tenant, UUID> {
        val t = tenants.create("C-$tag", "$tag.test")
        val user = GoogleUser("u-$tag", "u@$tag.test", false, false, "/", Instant.parse("2020-01-01T00:00:00Z"), null)
        return t to seats.upsertAll(t.id, listOf(user)).getValue(user.id)
    }

    private fun job(t: Tenant): UUID = jobs.create(t.id, 90).id

    private fun dormant(seat: UUID, minor: Long? = 1380) = FindingCandidate(
        FindingKind.DORMANT_SEAT, SubjectType.SEAT, seat, null, minor, minor?.let { Currency.EUR }, minor?.let { PriceProvenance.LIST_PRICE_ESTIMATE }, Confidence.HIGH, mapOf("daysInactive" to 100),
    )

    @Test
    fun `reconcile creates, keeps, updates and resolves findings by key`() {
        val (t, seat) = tenantWithSeat("rec")
        val j1 = job(t); val j2 = job(t); val j3 = job(t)
        val r1 = findings.reconcile(t.id, j1, now, listOf(dormant(seat)), emptySet())
        assertThat(r1.created).hasSize(1); assertThat(r1.resolved).isEmpty()
        val r2 = findings.reconcile(t.id, j2, now.plusSeconds(60), listOf(dormant(seat, 2000)), emptySet())
        assertThat(r2.created).isEmpty(); assertThat(r2.resolved).isEmpty()
        val f = findings.open(t.id).single()
        assertThat(f.monthlyMinor).isEqualTo(2000L)
        assertThat(f.firstScanJobId).isEqualTo(j1); assertThat(f.lastScanJobId).isEqualTo(j2)
        val r3 = findings.reconcile(t.id, j3, now.plusSeconds(120), emptyList(), emptySet())
        assertThat(r3.resolved).containsExactly(f.id)
        assertThat(findings.open(t.id)).isEmpty()
        assertThat(findings.find(t.id, f.id)!!.resolvedByScanJobId).isEqualTo(j3)
        assertThat(findings.resolvedByScan(t.id, j3)).hasSize(1)
        // A later scan that shows the situation again creates a new row; the resolved one is history.
        val r4 = findings.reconcile(t.id, job(t), now.plusSeconds(180), listOf(dormant(seat)), emptySet())
        assertThat(r4.created).hasSize(1)
    }

    @Test
    fun `keepOpenKeys leaves a finding untouched when its seat is degraded this scan`() {
        val (t, seat) = tenantWithSeat("keep")
        findings.reconcile(t.id, job(t), now, listOf(dormant(seat)), emptySet())
        val key = dormant(seat).key
        val r = findings.reconcile(t.id, job(t), now.plusSeconds(60), emptyList(), setOf(key))
        assertThat(r.resolved).isEmpty()
        assertThat(findings.open(t.id).single().lastSeenAt).isEqualTo(now)
    }

    @Test
    fun `admin state - snooze until a date, ignore with a reason, reopen`() {
        val (t, seat) = tenantWithSeat("state")
        findings.reconcile(t.id, job(t), now, listOf(dormant(seat)), emptySet())
        val id = findings.open(t.id).single().id
        assertThat(findings.setAdminState(t.id, id, AdminState.SNOOZED, LocalDate.of(2026, 12, 1), null)).isTrue()
        assertThat(findings.find(t.id, id)!!.snoozedUntil).isEqualTo(LocalDate.of(2026, 12, 1))
        assertThat(findings.setAdminState(t.id, id, AdminState.IGNORED, null, "service account")).isTrue()
        assertThat(findings.find(t.id, id)!!.ignoreReason).isEqualTo("service account")
        assertThat(findings.setAdminState(t.id, id, AdminState.OPEN, null, null)).isTrue()
        assertThat(findings.find(t.id, id)!!.snoozedUntil).isNull()
        assertThat(findings.setAdminState(UUID.randomUUID(), id, AdminState.OPEN, null, null)).describedAs("another tenant").isFalse()
    }

    @Test
    fun `proposals - insert, open, decide once, expire, cooldown keys`() {
        val (t, seat) = tenantWithSeat("prop")
        val cand = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "sku", emptyList(), 1380, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "why")
        val ids = proposals.insertAll(t.id, listOf(cand), now, now.plusSeconds(14 * 86400))
        assertThat(ids).hasSize(1)
        assertThat(proposals.insertAll(t.id, listOf(cand), now, now.plusSeconds(14 * 86400))).describedAs("same key while open").isEmpty()
        assertThat(proposals.openKeys(t.id)).containsExactly(cand.key)
        assertThat(proposals.open(t.id, now, LocalDate.of(2026, 10, 28)).single().explanation).isEqualTo("why")
        assertThat(proposals.decide(t.id, ids.single(), ProposalState.DECLINED, "admin@prop.test", DecisionChannel.APP, "keep it", null)).isTrue()
        assertThat(proposals.decide(t.id, ids.single(), ProposalState.DECLINED, "admin@prop.test", DecisionChannel.APP, null, null)).describedAs("already decided").isFalse()
        assertThat(proposals.declinedKeysSince(t.id, now.minusSeconds(1))).containsExactly(cand.key)
        assertThat(proposals.open(t.id, now, LocalDate.of(2026, 10, 28))).isEmpty()
        val again = proposals.insertAll(t.id, listOf(cand), now, now.minusSeconds(1))
        assertThat(proposals.expire(t.id, now)).isEqualTo(1)
        assertThat(proposals.find(t.id, again.single())!!.state).isEqualTo(ProposalState.EXPIRED)
    }

    @Test
    fun `a snoozed proposal is not open until its date`() {
        val (t, seat) = tenantWithSeat("snz")
        val cand = ProposalCandidate(ProposalKind.SUSPEND_USER, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "why")
        val id = proposals.insertAll(t.id, listOf(cand), now, now.plusSeconds(14 * 86400)).single()
        assertThat(proposals.snooze(t.id, id, LocalDate.of(2026, 11, 5))).isTrue()
        assertThat(proposals.open(t.id, now, LocalDate.of(2026, 11, 4))).isEmpty()
        assertThat(proposals.open(t.id, now, LocalDate.of(2026, 11, 5))).hasSize(1)
    }

    @Test
    fun `preferences are unique per value and tenant-scoped`() {
        val (t, seat) = tenantWithSeat("pref")
        val p = prefs.add(t.id, PreferenceKind.IGNORE_SEAT, seat.toString(), "shared account", "admin@pref.test")!!
        assertThat(prefs.add(t.id, PreferenceKind.IGNORE_SEAT, seat.toString(), null, null)).isNull()
        assertThat(prefs.ignoredSeats(t.id)).containsExactly(seat)
        prefs.add(t.id, PreferenceKind.IGNORE_KIND, "THIRD_PARTY_APP", null, null)
        assertThat(prefs.ignoredKinds(t.id)).containsExactly(FindingKind.THIRD_PARTY_APP)
        assertThat(prefs.delete(UUID.randomUUID(), p.id)).isFalse()
        assertThat(prefs.delete(t.id, p.id)).isTrue()
        assertThat(prefs.list(t.id)).hasSize(1)
    }

    @Test
    fun `cross-tenant reads return nothing`() {
        val (a, seat) = tenantWithSeat("iso-a")
        val (b, _) = tenantWithSeat("iso-b")
        findings.reconcile(a.id, job(a), now, listOf(dormant(seat)), emptySet())
        val id = findings.open(a.id).single().id
        assertThat(findings.find(b.id, id)).isNull()
        assertThat(findings.open(b.id)).isEmpty()
    }

    @Test
    fun `wakeSnoozed reopens findings whose date has come`() {
        val (t, seat) = tenantWithSeat("wake")
        findings.reconcile(t.id, job(t), now, listOf(dormant(seat)), emptySet())
        val id = findings.open(t.id).single().id
        findings.setAdminState(t.id, id, AdminState.SNOOZED, LocalDate.of(2026, 11, 5), null)
        assertThat(findings.wakeSnoozed(t.id, LocalDate.of(2026, 11, 4))).isEqualTo(0)
        assertThat(findings.wakeSnoozed(UUID.randomUUID(), LocalDate.of(2026, 11, 5))).describedAs("another tenant").isEqualTo(0)
        assertThat(findings.wakeSnoozed(t.id, LocalDate.of(2026, 11, 5))).isEqualTo(1)
        val f = findings.find(t.id, id)!!
        assertThat(f.adminState).isEqualTo(AdminState.OPEN); assertThat(f.snoozedUntil).isNull()
    }

    @Test
    fun `a proposal whose finding resolved is skipped as changed`() {
        val (t, seat) = tenantWithSeat("skip")
        val fid = UUID.randomUUID()
        val cand = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "sku", listOf(fid), 1380, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "why")
        val id = proposals.insertAll(t.id, listOf(cand), now, now.plusSeconds(86400)).single()
        assertThat(proposals.find(t.id, id)!!.findingIds).containsExactly(fid)
        assertThat(proposals.skipWhoseFindingResolved(t.id, listOf(UUID.randomUUID()), now)).isEqualTo(0)
        assertThat(proposals.skipWhoseFindingResolved(UUID.randomUUID(), listOf(fid), now)).describedAs("another tenant").isEqualTo(0)
        assertThat(proposals.skipWhoseFindingResolved(t.id, listOf(fid), now)).isEqualTo(1)
        val p = proposals.find(t.id, id)!!
        assertThat(p.state).isEqualTo(ProposalState.SKIPPED_CHANGED); assertThat(p.decidedAt).isEqualTo(now)
        assertThat(proposals.skipWhoseFindingResolved(t.id, emptyList(), now)).isEqualTo(0)
    }

    @Test
    fun `byIds is tenant-scoped and markDone only finishes a proposed REVIEW`() {
        val (t, seat) = tenantWithSeat("done")
        val (other, _) = tenantWithSeat("done-o")
        val review = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "check")
        val release = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "sku", emptyList(), null, null, null, Realisable.NONE, "r")
        val ids = proposals.insertAll(t.id, listOf(review, release), now, now.plusSeconds(86400))
        assertThat(proposals.byIds(t.id, ids)).hasSize(2)
        assertThat(proposals.byIds(other.id, ids)).isEmpty()
        assertThat(proposals.byIds(t.id, emptyList())).isEmpty()
        val reviewId = proposals.open(t.id, now, LocalDate.of(2026, 10, 28)).single { it.kind == ProposalKind.REVIEW }.id
        val releaseId = ids.single { it != reviewId }
        assertThat(proposals.markDone(t.id, releaseId)).describedAs("not a REVIEW").isFalse()
        assertThat(proposals.markDone(other.id, reviewId)).describedAs("another tenant").isFalse()
        assertThat(proposals.markDone(t.id, reviewId)).isTrue()
        val p = proposals.find(t.id, reviewId)!!
        assertThat(p.state).isEqualTo(ProposalState.EXECUTED); assertThat(p.doneDeclaredAt).isNotNull()
        assertThat(proposals.markDone(t.id, reviewId)).describedAs("already done").isFalse()
    }

    @Test
    fun `a degraded candidate for a kept key leaves the row as it was`() {
        val (t, seat) = tenantWithSeat("deg")
        findings.reconcile(t.id, job(t), now, listOf(dormant(seat)), emptySet())
        val degraded = dormant(seat, 5000).copy(confidence = Confidence.DEGRADED)
        findings.reconcile(t.id, job(t), now.plusSeconds(60), listOf(degraded), setOf(degraded.key))
        val f = findings.open(t.id).single()
        assertThat(f.confidence).isEqualTo(Confidence.HIGH)
        assertThat(f.monthlyMinor).isEqualTo(1380L)
        assertThat(f.lastSeenAt).isEqualTo(now)
    }

    @Test
    fun `mutations aimed at another tenant change nothing`() {
        val (a, seatA) = tenantWithSeat("mut-a")
        val (b, seatB) = tenantWithSeat("mut-b")
        val later = now.plusSeconds(30 * 86400)
        findings.reconcile(a.id, job(a), now, listOf(dormant(seatA)), emptySet())
        findings.reconcile(b.id, job(b), now, listOf(dormant(seatB)), emptySet())
        val fa = findings.open(a.id).single()
        findings.setAdminState(a.id, fa.id, AdminState.SNOOZED, LocalDate.of(2026, 11, 5), null)
        val reviewA = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seatA, null, listOf(fa.id), null, null, null, Realisable.NONE, "why")
        val pa = proposals.insertAll(a.id, listOf(reviewA), now, now.plusSeconds(14 * 86400)).single()
        val reviewB = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seatB, null, emptyList(), null, null, null, Realisable.NONE, "why")
        proposals.insertAll(b.id, listOf(reviewB), now, now.plusSeconds(14 * 86400))
        val findingBefore = findings.find(a.id, fa.id)
        val proposalBefore = proposals.find(a.id, pa)

        // B's scan sees nothing: B's own finding resolves, A's must not.
        assertThat(findings.reconcile(b.id, job(b), later, emptyList(), emptySet()).resolved).hasSize(1)
        assertThat(proposals.decide(b.id, pa, ProposalState.DECLINED, "x", DecisionChannel.APP, null, null)).isFalse()
        assertThat(proposals.snooze(b.id, pa, LocalDate.of(2027, 1, 1))).isFalse()
        assertThat(proposals.expire(b.id, later.plusSeconds(86400))).isEqualTo(1) // B's own only
        assertThat(findings.setAdminState(b.id, fa.id, AdminState.IGNORED, null, "x")).isFalse()
        assertThat(findings.wakeSnoozed(b.id, LocalDate.of(2027, 1, 1))).isEqualTo(0)
        assertThat(proposals.skipWhoseFindingResolved(b.id, listOf(fa.id), later)).isEqualTo(0)
        assertThat(proposals.markDone(b.id, pa)).isFalse()

        assertThat(findings.find(a.id, fa.id)).isEqualTo(findingBefore)
        assertThat(proposals.find(a.id, pa)).isEqualTo(proposalBefore)
    }

    @Test
    fun `decide accepts only APPROVED or DECLINED`() {
        val (t, seat) = tenantWithSeat("dec")
        val cand = ProposalCandidate(ProposalKind.SUSPEND_USER, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "why")
        val id = proposals.insertAll(t.id, listOf(cand), now, now.plusSeconds(86400)).single()
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            proposals.decide(t.id, id, ProposalState.EXECUTED, "a", DecisionChannel.APP, null, null)
        }
        assertThat(proposals.find(t.id, id)!!.state).isEqualTo(ProposalState.PROPOSED)
    }
}
