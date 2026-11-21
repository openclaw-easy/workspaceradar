package com.licencereclaim.agent

import com.licencereclaim.config.FeatureGates
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Drive sharing spec §7.2 (ruling 676, as ruling 542): with `DRIVE_SHARING_ENABLED` off, a tenant's open `DRIVE_FILES_PUBLIC`
 * findings and reviews (made while it was on) are neither resolved nor shown: left out of every list in SQL, so a page is full and a
 * short page still means "the end" for Approve all; out of Home's counts and the briefing; not found by id.
 */
class DriveHiddenTest : AgentTestBase() {
    @Autowired lateinit var findingRepo: FindingRepository
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var gates: FeatureGates
    @Autowired lateinit var composer: BriefingComposer

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    private fun page(t: java.util.UUID, path: String) =
        objectMapper.readTree(mockMvc.get(path) { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    @Test
    fun `with the gate off a Drive finding and its review are hidden everywhere and never resolved`() {
        val (t, j) = runFixtureScan("drive-hidden")
        val tenant = tenants.find(t)!!
        assertThat(gates.driveSharing(tenant)).isFalse()
        assertThat(gates.hiddenKinds(tenant)).contains(FindingKind.DRIVE_FILES_PUBLIC)
        val seat = anySeatId(t)
        val drive = FindingCandidate(FindingKind.DRIVE_FILES_PUBLIC, SubjectType.SEAT, seat, null, null, null, null, Confidence.HIGH, mapOf("open" to 1))
        // Kept open with everything else this scan has, as if the gate had been on when it was raised.
        findingRepo.reconcile(t, j, now, listOf(drive), findingRepo.open(t).map { it.key }.toSet())
        val f = findingRepo.openOfKind(t, FindingKind.DRIVE_FILES_PUBLIC).single()
        val review = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seat, null, listOf(f.id), null, null, null, Realisable.NONE, "drive review", ProposalRules.CONSOLE_HOME, FindingKind.DRIVE_FILES_PUBLIC)
        proposalRepo.insertAll(t, listOf(review), now, now.plus(14, ChronoUnit.DAYS))
        val p = proposalRepo.open(t, now, LocalDate.now()).single { it.explanation == "drive review" }

        val all = proposalRepo.open(t, now, LocalDate.now()).filter { it.state == ProposalState.PROPOSED }
        val listed = page(t, "/api/v1/agent/proposals?state=PROPOSED&size=200")
        assertThat(listed.map { it["id"].asText() }).doesNotContain(p.id.toString()).hasSize((all.size - 1).coerceAtMost(200))
        assertThat(page(t, "/api/v1/agent/findings?size=200&kind=DRIVE_FILES_PUBLIC")).isEmpty()
        assertThat(page(t, "/api/v1/agent/findings?size=200").map { it["kind"].asText() }).doesNotContain("DRIVE_FILES_PUBLIC")
        assertThat(page(t, "/api/v1/agent/home")["findingCounts"].has("DRIVE_FILES_PUBLIC")).isFalse()
        mockMvc.get("/api/v1/agent/proposals/${p.id}") { signedIn(t) }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/agent/proposals/${p.id}/decision") {
            signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"DONE"}"""
        }.andExpect { status { isNotFound() } }
        mockMvc.put("/api/v1/agent/findings/${f.id}/state") {
            signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"state":"IGNORED"}"""
        }.andExpect { status { isNotFound() } }
        val facts = composer.factsFor(tenant, jobs.find(t, j)!!, sample = false)!!
        assertThat(facts.proposals.map { it.id }).doesNotContain(p.id)
        assertThat(facts.drive).isEqualTo(BriefingDrive.NONE)
        assertThat(page(t, "/api/v1/agent/home")["ask"].map { it["id"].asText() }).doesNotContain("DRIVE_SHARED_OUTSIDE")

        // A scan with the gate off reads nothing of Drive and resolves nothing of it: the finding and the review stand as they were.
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        assertThat(jdbc.sql("select count(*) from drive_sharing_scan where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()
        assertThat(findingRepo.openOfKind(t, FindingKind.DRIVE_FILES_PUBLIC).map { it.id }).containsExactly(f.id)
        assertThat(proposalRepo.find(t, p.id)!!.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(proposalRepo.find(t, p.id)!!.explanation).isEqualTo("drive review")
    }
}
