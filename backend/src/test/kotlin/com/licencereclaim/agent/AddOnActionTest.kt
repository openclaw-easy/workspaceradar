package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.SkuPriceRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID

/** Spec 2026-11-19 §3 and correction 1: an add-on release goes through the existing writer, under the add-on's product. */
class AddOnActionTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var prices: SkuPriceRepository
    @Autowired lateinit var decisions: ProposalDecisionService

    private val sku = "1010380002"
    private val holder = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-dormant-0@") }

    /** [renamed]: Licensing still names the holder's old address, which no Directory user has (an unmatched assignment). */
    private fun client(held: Boolean, unread: Boolean = false, renamed: Boolean = false, extra: List<LicenceAssignment> = emptyList()): FakeGoogleWorkspaceClient {
        val full = ActivitySignalMapper().parameterNames()
        val address = if (renamed) "old-name-of-bs-dormant-0@nowhere.test" else holder.primaryEmail
        return FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                (if (held && !unread) listOf(LicenceAssignment(address, "101038", sku, "AppSheet Enterprise Standard")) else emptyList()) + extra,
                AddOnProducts.IDS.associateWith { if (unread && it == "101038") AddOnRead.UNREAD else AddOnRead.READ },
            ),
        )
    }

    private fun scanned(tag: String): UUID {
        seedPrices()
        val tenant = tenants.create("C-addon-act-$tag", "addon-act-$tag.test")
        credentials.save(tenant.id, "admin@addon-act-$tag.test", "refresh-$tag", OAuthScopes.SENSITIVE)
        prices.upsertOverride(tenant.id, sku, Money(900, Currency.EUR), "admin@addon-act-$tag.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client(held = true), FixtureDomain.TODAY)
        return tenant.id
    }

    private fun addOnRelease(t: UUID): Proposal {
        val seat = seatIdByEmailPrefix(t, "bs-dormant-0@")
        return proposals.open(t, Instant.now(), FixtureDomain.TODAY).single { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE && it.skuId == sku }
    }

    private fun approve(t: UUID, p: Proposal): Proposal {
        assertThat(proposals.decide(t, p.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()
        return proposals.find(t, p.id)!!
    }

    @Autowired lateinit var openFigures: OpenProposalFigures

    @Test
    fun `an add-on release is on an unknown plan when made and when its figure is refreshed, whatever the Workspace plan (ruling 194)`() {
        seedPrices()
        val tenant = tenants.create("C-addon-act-plan", "addon-act-plan.test")
        credentials.save(tenant.id, "admin@addon-act-plan.test", "refresh-plan", OAuthScopes.SENSITIVE)
        prices.upsertOverride(tenant.id, sku, Money(900, Currency.EUR), "admin@addon-act-plan.test")
        tenants.updatePlan(tenant.id, com.licencereclaim.savings.PlanType.FLEXIBLE, null)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client(held = true), FixtureDomain.TODAY)
        val made = addOnRelease(tenant.id)
        assertThat(made.realisable).isEqualTo(Realisable.UNKNOWN_PLAN)
        assertThat(made.explanation).contains("if this add-on is billed flexibly").doesNotContain("next billing cycle")

        tenants.updatePlan(tenant.id, com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT, java.time.LocalDate.of(2027, 3, 31))
        openFigures.refresh(tenant.id)
        val refreshed = proposals.find(tenant.id, made.id)!!
        assertThat(refreshed.realisable).isEqualTo(Realisable.UNKNOWN_PLAN)
        assertThat(refreshed.explanation).contains("at its own renewal on an annual term").doesNotContain("2027").doesNotContain(ProposalText.REDUCE_AT_RENEWAL)
    }

    @Test
    fun `an approved add-on release is read and deleted under the add-on's product, and can be undone`() {
        val t = scanned("ok")
        val p = approve(t, addOnRelease(t))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(record.productId).isEqualTo("101038")
        assertThat(writer.calls.map { it.verb to it.endpoint }).containsExactly(
            "GET" to "directory.users.get", "GET" to "licensing.licenseAssignments.get", "DELETE" to "licensing.licenseAssignments.delete",
        )
        assertThat(writer.calls[2].requestJson).contains("\"productId\":\"101038\"").contains("\"skuId\":\"$sku\"")

        writer.reset()
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, "{}"))
        // The connected admin: anyone else is refused as a replaced admin (SIGN_IN_AGAIN).
        assertThat(decisions.undo(tenants.find(t)!!, record.id, "admin@addon-act-ok.test")).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(writer.writes.map { it.verb to it.endpoint }).containsExactly("POST" to "licensing.licenseAssignments.insert")
        assertThat(writer.writes.single().requestJson).contains("\"productId\":\"101038\"")
    }

    @Test
    fun `an undone add-on release is not proposed again while its product is unread, and is once a scan reads it (ruling 273)`() {
        val t = scanned("redo")
        val p = approve(t, addOnRelease(t))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        writer.reset()
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, "{}"))
        assertThat(decisions.undo(tenants.find(t)!!, record.id, "admin@addon-act-redo.test")).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(proposals.find(t, p.id)!!.state).describedAs("the release stays executed; its undo is a row of its own").isEqualTo(ProposalState.EXECUTED)

        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = true, unread = true), FixtureDomain.TODAY)
        assertThat(openReleases(t)).describedAs("AppSheet unread: nothing on this scan measured the licence").isZero()

        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = true), FixtureDomain.TODAY)
        assertThat(openReleases(t)).describedAs("read again, the licence is back on the seat").isEqualTo(1)
    }

    private fun openReleases(t: UUID): Int =
        proposals.openForSeat(t, seatIdByEmailPrefix(t, "bs-dormant-0@")).count { it.kind == ProposalKind.RELEASE_LICENCE && it.skuId == sku && it.state == ProposalState.PROPOSED }

    @Test
    fun `a scan that read the product and no longer lists it withdraws an open add-on release`() {
        val t = scanned("gone")
        val p = addOnRelease(t)
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = false), FixtureDomain.TODAY)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `a scan that still lists the add-on keeps its open release`() {
        val t = scanned("kept")
        val p = addOnRelease(t)
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = true), FixtureDomain.TODAY)
        assertThat(proposals.find(t, p.id)!!.state).describedAs("still assigned: the saving is still there").isEqualTo(ProposalState.PROPOSED)
        assertThat(proposals.find(t, p.id)!!.explanation).describedAs("reworded as an add-on by the figures refresh")
            .startsWith("No activity for ").contains("This seat holds an AppSheet Enterprise Standard licence. Releasing it saves 9.00 EUR a month")
    }

    @Test
    fun `an add-on release is neither withdrawn nor settled by a scan that could not read its product`() {
        // Withdrawn: an open release survives a scan that could not read its product.
        val t = scanned("unread")
        val open = addOnRelease(t)
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = true, unread = true), FixtureDomain.TODAY)
        assertThat(proposals.find(t, open.id)!!.state).describedAs("absent from an unread product proves nothing").isEqualTo(ProposalState.PROPOSED)

        // Settled: approved and run while the newest scan read the product, the write's answer lost, then a blind scan.
        val u = scanned("unknown")
        val p = approve(u, addOnRelease(u))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"))
        assertThat(executor.execute(tenants.find(u)!!, p.id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        orchestrator.runNow(u, FixtureDomain.THRESHOLD_DAYS, client(held = true, unread = true), FixtureDomain.TODAY)
        assertThat(proposals.find(u, p.id)!!.state).describedAs("held until a scan reads the product (ruling 181)").isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(u, p.id)!!.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(actions.latestForProposal(u, p.id)!!.outcome).describedAs("the unknown row is not relabelled").isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(writer.writes).describedAs("never sent twice").hasSize(1)

        orchestrator.runNow(u, FixtureDomain.THRESHOLD_DAYS, client(held = false), FixtureDomain.TODAY)
        assertThat(proposals.find(u, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(actions.latestForProposal(u, p.id)!!.let { it.outcome to it.reason }).isEqualTo(ActionOutcome.DONE to "SETTLED_BY_SCAN")
    }

    @Test
    fun `an unknown add-on release that a reading scan still lists is settled as failed`() {
        val u = scanned("notlanded")
        val p = approve(u, addOnRelease(u))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"))
        assertThat(executor.execute(tenants.find(u)!!, p.id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        orchestrator.runNow(u, FixtureDomain.THRESHOLD_DAYS, client(held = true), FixtureDomain.TODAY)
        assertThat(proposals.find(u, p.id)!!.state).describedAs("the add-on is still assigned: it did not land").isEqualTo(ProposalState.FAILED)
    }

    /** Ruling 188: Licensing still names the holder's old address, so the add-on's absence from the seat proves nothing. */
    @Test
    fun `an unknown add-on release whose holder Licensing names by an old address is neither settled nor withdrawn`() {
        val u = scanned("renamed")
        val p = approve(u, addOnRelease(u))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"))
        assertThat(executor.execute(tenants.find(u)!!, p.id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        orchestrator.runNow(u, FixtureDomain.THRESHOLD_DAYS, client(held = true, renamed = true), FixtureDomain.TODAY)
        val held = proposals.find(u, p.id)!!
        assertThat(held.state).describedAs("a missing add-on whose assignment was left unmatched is not proof it was released").isEqualTo(ProposalState.APPROVED)
        assertThat(held.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(actions.latestForProposal(u, p.id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(writer.writes).describedAs("never sent twice").hasSize(1)

        orchestrator.runNow(u, FixtureDomain.THRESHOLD_DAYS, client(held = false), FixtureDomain.TODAY)
        assertThat(proposals.find(u, p.id)!!.state).describedAs("Licensing caught up: the add-on is gone").isEqualTo(ProposalState.EXECUTED)
    }

    /** Ruling 187: whatever made the proposal, the executor releases only an add-on the rules would. */
    @Test
    fun `an approved release of a review or inventory add-on is skipped without a call to Google`() {
        val t = tenants.create("C-addon-act-guard", "addon-act-guard.test").id
        credentials.save(t, "admin@addon-act-guard.test", "refresh-guard", OAuthScopes.SENSITIVE)
        seedPrices()
        val held = listOf(
            LicenceAssignment(holder.primaryEmail, AddOnProducts.VAULT, "Google-Vault", "Google Vault"),
            LicenceAssignment(holder.primaryEmail, AddOnProducts.ARCHIVED_USER, "1010340001", "Archived User"),
        )
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = false, extra = held), FixtureDomain.TODAY)
        val seat = seatIdByEmailPrefix(t, "bs-dormant-0@")
        val now = Instant.now()
        for (skuId in listOf("Google-Vault", "1010340001")) {
            val id = proposals.insertAll(
                t, listOf(ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, skuId, emptyList(), 900, Currency.EUR, null, Realisable.NOW, "hand-made")),
                now, now.plusSeconds(86_400), CreatedVia.ADMIN,
            ).single()
            assertThat(proposals.decide(t, id, ProposalState.APPROVED, "admin@addon-act-guard.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()
            val record = executor.execute(tenants.find(t)!!, id)!!
            assertThat(record.outcome to record.reason).describedAs(skuId).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "SEAT_NOT_ELIGIBLE")
            assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        }
        assertThat(writer.calls).describedAs("not even a read").isEmpty()
    }

    /** Controller ruling (a): the synchronous runner runs the approval inside the blind scan, so the scan itself must skip it. */
    @Test
    fun `an approval run while the newest scan could not read its product writes nothing`() {
        val t = scanned("blind")
        val p = approve(t, addOnRelease(t))
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client(held = true, unread = true), FixtureDomain.TODAY)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        val record = actions.latestForProposal(t, p.id)!!
        assertThat(record.outcome to record.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "PRODUCT_UNKNOWN")
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `a Vault review on an idle seat is never executed`() {
        val t = tenants.create("C-addon-act-vault", "addon-act-vault.test").id
        credentials.save(t, "admin@addon-act-vault.test", "refresh-vault", OAuthScopes.SENSITIVE)
        val vault = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, ActivitySignalMapper().parameterNames()).rows },
            addOns = AddOnListing(
                listOf(LicenceAssignment(holder.primaryEmail, AddOnProducts.VAULT, "Google-Vault", "Google Vault")),
                AddOnProducts.IDS.associateWith { AddOnRead.READ },
            ),
        )
        seedPrices()
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, vault, FixtureDomain.TODAY)
        val seat = seatIdByEmailPrefix(t, "bs-dormant-0@")
        val open = proposals.open(t, Instant.now(), FixtureDomain.TODAY).filter { it.subjectId == seat && it.skuId == "Google-Vault" }
        val review = open.single()
        assertThat(review.kind).isEqualTo(ProposalKind.REVIEW)
        assertThat(review.explanation).contains(ProposalText.VAULT_REASON)
        assertThat(review.monthlyMinor).isNull()
        assertThat(proposals.decide(t, review.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()
        assertThat(executor.execute(tenants.find(t)!!, review.id)).isNull()
        assertThat(writer.calls).isEmpty()
    }
}
