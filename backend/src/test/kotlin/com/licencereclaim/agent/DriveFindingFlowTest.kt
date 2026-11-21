package com.licencereclaim.agent

import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.SkuCoverage
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Drive sharing spec §6.1-§6.4 through the scan hook with the gate on: raised from the stored rows, updated in place, kept open by
 * every unknown (a read not fetched, the finding's names cut short, a SILENT or UNREAD SKU), resolved only when the log covers the
 * owner and shows nothing open; the review raised once; the briefing part and Home's line from the stored news.
 */
class DriveFindingFlowTest : DriveOnTestBase() {
    @Autowired lateinit var hook: AgentScanHook
    @Autowired lateinit var findingRepo: FindingRepository
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var composer: BriefingComposer

    private val allLogged = listOf(FixtureDomain.SKU_STANDARD, FixtureDomain.SKU_PLUS, FixtureDomain.SKU_ENTERPRISE, FixtureDomain.SKU_FRONTLINE)
        .associateWith { SkuCoverage.LOGGED }

    private fun scanAgain(t: UUID): UUID = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id

    private fun open(t: UUID) = findingRepo.openOfKind(t, FindingKind.DRIVE_FILES_PUBLIC)

    @Test
    fun `raised from the rows with its review, kept open by every unknown, and resolved only when the log covers the owner`() {
        val (t, j1) = runFixtureScan("drive-flow")
        val alice = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        val address = seats.emails(t).getValue(alice)
        val actor = ReclamationCalculator.seatIdFor(t, "bs-active-1")
        seedDrive(t, j1, coverage = allLogged, owners = listOf(
            OwnerSeed(DriveOwnerKind.SEAT, alice, public = 1, link = 2),
            OwnerSeed(DriveOwnerKind.SHARED_DRIVE, actor, link = 1, members = 1),
            OwnerSeed(DriveOwnerKind.SEAT, ReclamationCalculator.seatIdFor(t, "bs-active-2"), outside = 2, domains = listOf("partner.example")),
        ))
        hook.afterScan(t, jobs.find(t, j1)!!)
        assertThat(open(t).map { it.subjectId }).containsExactlyInAnyOrder(alice, actor)
        val reviews = proposalRepo.open(t, Instant.now(), LocalDate.now()).filter { ProposalKey.about(it.key) == FindingKind.DRIVE_FILES_PUBLIC }
        assertThat(reviews).hasSize(2)
        val aliceReview = reviews.single { it.subjectId == alice }
        assertThat(aliceReview.explanation).contains("made 1 file public on the web and made 2 shareable", "filter by owner $address")
        assertThat(aliceReview.reviewUrl).isEqualTo(ProposalRules.CONSOLE_HOME)
        assertThat(aliceReview.monthlyMinor).isNull()
        assertThat(reviews.single { it.subjectId == actor }.explanation).contains("this account, in shared drives,", "filter by actor")

        // Home's chip counts the people; Home's line comes from the stored news.
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(home["findingCounts"]["DRIVE_FILES_PUBLIC"].asInt()).isEqualTo(2)

        // A read that was not fetched keeps both, whatever the rows (there are none).
        val j2 = scanAgain(t)
        seedDrive(t, j2, fetched = false, read = emptySet(), reason = "REFUSED:HTTP_403:forbidden")
        hook.afterScan(t, jobs.find(t, j2)!!)
        assertThat(open(t)).hasSize(2)

        // The finding's names cut short: nothing open is resolved or touched (alice's stays as it was), and a seat newly seen is
        // raised from what was read, with "at least".
        val j3 = scanAgain(t)
        val newcomer = ReclamationCalculator.seatIdFor(t, "bs-active-3")
        seedDrive(t, j3, partial = setOf(DriveLogEvents.VISIBILITY), coverage = allLogged, owners = listOf(
            OwnerSeed(DriveOwnerKind.SEAT, alice, public = 1), OwnerSeed(DriveOwnerKind.SEAT, newcomer, link = 1),
        ))
        hook.afterScan(t, jobs.find(t, j3)!!)
        assertThat(open(t).map { it.subjectId }).containsExactlyInAnyOrder(alice, actor, newcomer)
        assertThat(open(t).single { it.subjectId == alice }.details).containsEntry("open", 3).containsEntry("atLeast", false)
        assertThat(open(t).single { it.subjectId == newcomer }.details).containsEntry("atLeast", true)
        val open3 = proposalRepo.open(t, Instant.now(), LocalDate.now())
        assertThat(open3.single { it.subjectId == newcomer && ProposalKey.about(it.key) == FindingKind.DRIVE_FILES_PUBLIC }.explanation)
            .contains("this account made at least 1 file shareable with anyone who has the link.")
        assertThat(open3.single { it.key == aliceReview.key }.id).describedAs("raised once").isEqualTo(aliceReview.id)

        // Read in full and nothing open, but their SKU is SILENT: not covered, never "no longer shared".
        val j4 = scanAgain(t)
        seedDrive(t, j4, coverage = allLogged + (FixtureDomain.SKU_STANDARD to SkuCoverage.SILENT))
        hook.afterScan(t, jobs.find(t, j4)!!)
        assertThat(open(t).map { it.subjectId }).containsExactlyInAnyOrder(alice, actor, newcomer)

        // Read in full, every SKU LOGGED, nothing open: both resolve, and their reviews are withdrawn.
        val j5 = scanAgain(t)
        seedDrive(t, j5, coverage = allLogged)
        val result = hook.afterScan(t, jobs.find(t, j5)!!)!!
        assertThat(open(t)).isEmpty()
        assertThat(result.resolved).hasSizeGreaterThanOrEqualTo(3)
        assertThat(proposalRepo.open(t, Instant.now(), LocalDate.now()).filter { ProposalKey.about(it.key) == FindingKind.DRIVE_FILES_PUBLIC }).isEmpty()
    }

    @Test
    fun `the briefing part and Home's line come from the scan's news, counts only, and a refused read after a read one says so`() {
        val (t, j1) = runFixtureScan("drive-brief")
        val news = """{"since":"2026-11-14T08:00:00Z","firstLook":false,"public":1,"link":2,"outside":3,"outsideDomains":2,"members":1,
            "incomplete":true,"notCovered":["${FixtureDomain.SKU_FRONTLINE}"]}"""
        seedDrive(t, j1, coverage = allLogged + (FixtureDomain.SKU_FRONTLINE to SkuCoverage.SILENT), news = news)
        val tenant = tenants.find(t)!!
        val facts = composer.factsFor(tenant, jobs.find(t, j1)!!, sample = false)!!
        assertThat(facts.drive.public).isEqualTo(1)
        assertThat(facts.drive.silentSkus).hasSize(1).allSatisfy { assertThat(it).doesNotContain("@") }
        assertThat(facts.parts()).contains(BriefingPart.DRIVE_SHARING)
        val line = BriefingTemplate.lead(BriefingPart.DRIVE_SHARING, facts)
        assertThat(line).startsWith("In Google's Drive log since 14 November 2026: 1 file made public on the web, 2 shared with anyone who has the link,")
            .contains("Part of the Drive log could not be read on this scan, so there may be more.")
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(home["driveLine"].asText()).isEqualTo(line)

        val j2 = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
        seedDrive(t, j2, fetched = false, read = emptySet(), reason = "PERMISSION_DENIED")
        val after = composer.factsFor(tenant, jobs.find(t, j2)!!, sample = false)!!
        assertThat(after.drive).isEqualTo(BriefingDrive(unreadWhole = true))
        assertThat(after.parts()).doesNotContain(BriefingPart.DRIVE_SHARING)
        // And the scan after that one, which did not read it either: said once only.
        val j3 = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
        seedDrive(t, j3, fetched = false, read = emptySet(), reason = "PERMISSION_DENIED")
        assertThat(composer.factsFor(tenant, jobs.find(t, j3)!!, sample = false)!!.drive).isEqualTo(BriefingDrive.NONE)
    }
}
