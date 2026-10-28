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
import com.licencereclaim.agent.CreatedVia
import com.licencereclaim.agent.RoutineKind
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
    @Autowired lateinit var routines: AgentRoutineRepository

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
        assertThat(proposals.decide(t.id, ids.single(), ProposalState.DECLINED, "admin@prop.test", DecisionChannel.APP, "keep it", null, now)).isTrue()
        assertThat(proposals.decide(t.id, ids.single(), ProposalState.DECLINED, "admin@prop.test", DecisionChannel.APP, null, null, now)).describedAs("already decided").isFalse()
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
        assertThat(proposals.snooze(t.id, id, LocalDate.of(2026, 11, 5), now, now)).isTrue()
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
    fun `a review of a departed user is not skipped when its USER_GONE finding resolves`() {
        val (t, seat) = tenantWithSeat("skip-gone")
        val gone = UUID.randomUUID()
        val admin = UUID.randomUUID()
        val goneReview = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seat, null, listOf(gone), null, null, null, Realisable.NONE, "gone", "https://admin.google.com/ac/users", FindingKind.USER_GONE)
        val adminReview = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seat, null, listOf(admin), null, null, null, Realisable.NONE, "admin", "https://admin.google.com/ac/roles", FindingKind.ADMIN_ROLE)
        val (goneId, adminId) = proposals.insertAll(t.id, listOf(goneReview, adminReview), now, now.plusSeconds(14 * 86400))
        assertThat(proposals.skipWhoseFindingResolved(t.id, listOf(gone, admin), now)).isEqualTo(1)
        assertThat(proposals.find(t.id, goneId)!!.state).describedAs("runs to its expiry").isEqualTo(ProposalState.PROPOSED)
        assertThat(proposals.find(t.id, adminId)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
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
        assertThat(proposals.markDone(t.id, releaseId, now)).describedAs("not a REVIEW").isFalse()
        assertThat(proposals.markDone(other.id, reviewId, now)).describedAs("another tenant").isFalse()
        assertThat(proposals.markDone(t.id, reviewId, now)).isTrue()
        val p = proposals.find(t.id, reviewId)!!
        assertThat(p.state).isEqualTo(ProposalState.EXECUTED); assertThat(p.doneDeclaredAt).isNotNull()
        assertThat(proposals.markDone(t.id, reviewId, now)).describedAs("already done").isFalse()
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
        assertThat(proposals.decide(b.id, pa, ProposalState.DECLINED, "x", DecisionChannel.APP, null, null, now)).isFalse()
        assertThat(proposals.snooze(b.id, pa, LocalDate.of(2027, 1, 1), now, now)).isFalse()
        assertThat(proposals.expire(b.id, later.plusSeconds(86400))).isEqualTo(1) // B's own only
        assertThat(findings.setAdminState(b.id, fa.id, AdminState.IGNORED, null, "x")).isFalse()
        assertThat(findings.wakeSnoozed(b.id, LocalDate.of(2027, 1, 1))).isEqualTo(0)
        assertThat(proposals.skipWhoseFindingResolved(b.id, listOf(fa.id), later)).isEqualTo(0)
        assertThat(proposals.markDone(b.id, pa, now)).isFalse()

        assertThat(findings.find(a.id, fa.id)).isEqualTo(findingBefore)
        assertThat(proposals.find(a.id, pa)).isEqualTo(proposalBefore)
    }

    @Test
    fun `decide accepts only APPROVED or DECLINED`() {
        val (t, seat) = tenantWithSeat("dec")
        val cand = ProposalCandidate(ProposalKind.SUSPEND_USER, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "why")
        val id = proposals.insertAll(t.id, listOf(cand), now, now.plusSeconds(86400)).single()
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            proposals.decide(t.id, id, ProposalState.EXECUTED, "a", DecisionChannel.APP, null, null, now)
        }
        assertThat(proposals.find(t.id, id)!!.state).isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `decisions and done are stamped with the time the caller passes`() {
        val (t, seat) = tenantWithSeat("stamp")
        val review = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "check")
        val release = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "sku", emptyList(), 1380, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "r")
        val (reviewId, releaseId) = proposals.insertAll(t.id, listOf(review, release), now, now.plusSeconds(86400), CreatedVia.ADMIN)
        assertThat(proposals.find(t.id, releaseId)!!.createdVia).isEqualTo(CreatedVia.ADMIN)
        val decidedAt = Instant.parse("2026-10-28T09:30:00Z")
        assertThat(proposals.decide(t.id, releaseId, ProposalState.DECLINED, "a", DecisionChannel.APP, null, null, decidedAt)).isTrue()
        assertThat(proposals.find(t.id, releaseId)!!.decidedAt).isEqualTo(decidedAt)
        assertThat(proposals.markDone(t.id, reviewId, decidedAt.plusSeconds(60))).isTrue()
        assertThat(proposals.find(t.id, reviewId)!!.doneDeclaredAt).isEqualTo(decidedAt.plusSeconds(60))
    }

    @Test
    fun `a snooze keeps the row alive past its wake-up day, never shortens it`() {
        val (t, seat) = tenantWithSeat("snz-exp")
        val cand = ProposalCandidate(ProposalKind.SUSPEND_USER, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "why")
        val id = proposals.insertAll(t.id, listOf(cand), now, now.plusSeconds(86400)).single()
        val later = now.plusSeconds(60 * 86400)
        assertThat(proposals.snooze(t.id, id, LocalDate.of(2026, 12, 1), later, now)).isTrue()
        assertThat(proposals.find(t.id, id)!!.expiresAt).isEqualTo(later)
        assertThat(proposals.snooze(t.id, id, LocalDate.of(2026, 11, 1), now, now)).isTrue()
        assertThat(proposals.find(t.id, id)!!.expiresAt).isEqualTo(later)
    }

    @Test
    fun `proposal pages - PROPOSED is what open means, other states newest decision first`() {
        val (t, seat) = tenantWithSeat("ppage")
        val cands = (1..3).map { ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "sku-$it", emptyList(), 100L * it, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "r$it") }
        val ids = proposals.insertAll(t.id, cands, now, now.plusSeconds(86400))
        val today = LocalDate.of(2026, 10, 28)
        assertThat(proposals.page(t.id, ProposalState.PROPOSED, now, today, 0, 2).map { it.monthlyMinor }).containsExactly(300L, 200L)
        assertThat(proposals.page(t.id, ProposalState.PROPOSED, now, today, 1, 2).map { it.monthlyMinor }).containsExactly(100L)
        proposals.decide(t.id, ids[0], ProposalState.DECLINED, "a", DecisionChannel.APP, null, null, now)
        proposals.decide(t.id, ids[1], ProposalState.DECLINED, "a", DecisionChannel.APP, null, null, now.plusSeconds(5))
        assertThat(proposals.page(t.id, ProposalState.DECLINED, now, today, 0, 10).map { it.id }).containsExactly(ids[1], ids[0])
        assertThat(proposals.openForSeat(t.id, seat).map { it.id }).containsExactly(ids[2])
        assertThat(proposals.openForSeat(UUID.randomUUID(), seat)).isEmpty()
    }

    @Test
    fun `finding pages filter by kind, seat and resolution, and byIds is tenant-scoped`() {
        val (t, seat) = tenantWithSeat("fpage")
        val (other, _) = tenantWithSeat("fpage-o")
        val j = job(t)
        findings.reconcile(t.id, j, now, listOf(dormant(seat), dormant(seat).copy(kind = FindingKind.NO_2SV, monthlyMinor = null, currency = null, provenance = null)), emptySet())
        val all = findings.page(t.id, null, false, null, 0, 10)
        assertThat(all).hasSize(2)
        assertThat(all.first().kind).describedAs("the figure first").isEqualTo(FindingKind.DORMANT_SEAT)
        assertThat(findings.page(t.id, FindingKind.NO_2SV, false, null, 0, 10)).hasSize(1)
        assertThat(findings.page(t.id, null, false, UUID.randomUUID(), 0, 10)).isEmpty()
        assertThat(findings.page(t.id, null, false, seat, 1, 1)).hasSize(1)
        findings.reconcile(t.id, job(t), now.plusSeconds(60), listOf(dormant(seat)), emptySet())
        assertThat(findings.page(t.id, null, false, null, 0, 10)).hasSize(1)
        assertThat(findings.page(t.id, null, true, null, 0, 10).last().resolvedAt).isNotNull()
        assertThat(findings.byIds(t.id, all.map { it.id })).hasSize(2)
        assertThat(findings.byIds(other.id, all.map { it.id })).isEmpty()
        assertThat(findings.byIds(t.id, emptyList())).isEmpty()
    }

    @Test
    fun `skipping a period records it without a run time`() {
        val (t, _) = tenantWithSeat("skip-period")
        routines.set(t.id, RoutineKind.WEEKLY_BRIEFING, true, "a@skip-period.test", "a@skip-period.test", now)
        routines.skipPeriod(t.id, RoutineKind.WEEKLY_BRIEFING, "2026-W44")
        val r = routines.find(t.id, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(r.lastPeriod).isEqualTo("2026-W44")
        assertThat(r.lastRunAt).isNull()
    }

    @Test
    fun `a proposal past its expiry can no longer be decided or done`() {
        val (t, seat) = tenantWithSeat("expired")
        val review = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "check")
        val release = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "sku", emptyList(), null, null, null, Realisable.NONE, "r")
        val (reviewId, releaseId) = proposals.insertAll(t.id, listOf(review, release), now, now.plusSeconds(60))
        val later = now.plusSeconds(61)
        assertThat(proposals.decide(t.id, releaseId, ProposalState.DECLINED, "a", DecisionChannel.APP, null, null, later)).isFalse()
        assertThat(proposals.markDone(t.id, reviewId, later)).isFalse()
        // Nor snoozed: that would push the expiry out and revive a row the next scan is about to expire.
        assertThat(proposals.snooze(t.id, releaseId, LocalDate.of(2026, 11, 5), later.plusSeconds(30 * 86400), later)).isFalse()
        assertThat(proposals.find(t.id, releaseId)!!.expiresAt).isEqualTo(now.plusSeconds(60))
        assertThat(proposals.decide(t.id, releaseId, ProposalState.DECLINED, "a", DecisionChannel.APP, null, null, now.plusSeconds(59))).isTrue()
    }
}
