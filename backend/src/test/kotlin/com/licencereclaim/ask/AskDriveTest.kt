package com.licencereclaim.ask

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.persistence.DriveNews
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.DriveOwnerRow
import com.licencereclaim.persistence.DriveSharingScanRecord
import com.licencereclaim.persistence.SkuCoverage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** Drive sharing spec §6.5: the Ask chip's states, from Security's own rows, honest in every state (spec 2026-11-20 §1.1). */
class AskDriveTest {
    private val s = AskFixtures.scan()
    private val alice = AskFixtures.seat(1)
    private val bob = AskFixtures.seat(2)
    private val emails = mapOf(alice to "alice@example.test", bob to "bob@example.test")
    private val start = Instant.parse("2026-10-20T09:00:00Z")

    private fun scan(
        fetched: Boolean = true, partial: Set<String> = emptySet(), coverage: Map<String, SkuCoverage> = mapOf("std" to SkuCoverage.LOGGED), reason: String? = null,
    ) = DriveSharingScanRecord(
        fetched, reason, start, AskFixtures.STARTED, if (fetched) DriveLogEvents.NAMES.toSet() - partial else emptySet(), partial,
        if (fetched) emptySet() else DriveLogEvents.NAMES.toSet(), emptySet(), 3, 0, coverage, DriveNews.NONE, emptyList(), true,
    )

    private fun row(kind: DriveOwnerKind, seat: UUID?, public: Int = 0, link: Int = 0, published: Int = 0, outside: Int = 0, members: Int = 0, domains: List<String> = emptyList(), memberDomains: List<String> = emptyList()) =
        DriveOwnerRow(kind, seat, public, link, published, outside, 0, 0, 0, members, domains, 0, memberDomains, 0, start.plusSeconds(86_400), AskFixtures.STARTED, public + link + published, 0, 0)

    private fun answer(scan: DriveSharingScanRecord?, rows: List<DriveOwnerRow> = emptyList(), proposals: OpenProposals? = null) =
        AskFixtures.honest(SecurityAnswers.driveSharedOutside(s, DriveInputs(scan, rows, emails, mapOf("std" to "Business Starter", "plus" to "Business Plus"), proposals)))

    @Test
    fun `ANSWERED names each owner in Security's order with its counts in Security's words, and the review when there is one`() {
        val f = AskFixtures.finding(FindingKind.DRIVE_FILES_PUBLIC, alice)
        val review = AskFixtures.proposal(ProposalKind.REVIEW, alice, listOf(f), minor = null, about = FindingKind.DRIVE_FILES_PUBLIC)
        val a = answer(scan(), listOf(
            row(DriveOwnerKind.SEAT, bob, outside = 2, domains = listOf("gmail.com", "partner.example")),
            row(DriveOwnerKind.SEAT, alice, public = 1, published = 1, link = 2),
            row(DriveOwnerKind.SHARED_DRIVE, bob, members = 1, memberDomains = listOf("agency.example")),
        ), OpenProposals(listOf(review), listOf(f)))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("2 people made files public or shared them outside the domain in the last 30 days (Google's Drive log).")
        assertThat(a.items.map { it.label }).containsExactly("alice@example.test", "bob@example.test", "Files in shared drives, changed by bob@example.test")
        assertThat(a.items[0].detail).isEqualTo("1 public on the web · 1 published to the web · 2 shareable with anyone who has the link")
        assertThat(a.items[0].proposalId).isEqualTo(review.id)
        assertThat(a.items[1].detail).isEqualTo("2 shared outside with gmail.com (personal Google accounts), partner.example")
        assertThat(a.items[2].detail).isEqualTo("added 1 outside person to shared drives (agency.example)")
        assertThat(a.figures.single().value).isEqualTo(2)
        assertThat(a.next.single().href).isEqualTo("/security#drive-sharing")
        assertThat(a.notes).containsExactly("The log shows sharing changes, not everything that is shared: a file shared before 20 October 2026 is not counted.")
    }

    @Test
    fun `a SKU nobody on whom used Drive is no reason for at least, and its none seen gives the reason (ruling 725)`() {
        val a = answer(scan(coverage = mapOf("std" to SkuCoverage.LOGGED, "plus" to SkuCoverage.NO_SIGNAL)))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.notes).contains("None seen for accounts on Business Plus: nobody on them used Drive in the last 30 days.")
        val other = AskFixtures.honest(SecurityAnswers.driveSharedOutside(s.copy(agent = "Scout"), DriveInputs(scan(), listOf(row(DriveOwnerKind.UNMATCHED, null, public = 1)), emails, emptyMap(), null)))
        assertThat(other.items.single().label).isEqualTo("Accounts Scout has no record of")
    }

    @Test
    fun `a row with outside files and outside members names each one's domains, never the members' as shared with (Batch B review 10)`() {
        val a = answer(scan(), listOf(row(DriveOwnerKind.SHARED_DRIVE, bob, outside = 1, members = 2, domains = listOf("partner.example"), memberDomains = listOf("agency.example"))))
        assertThat(a.items.single().detail).isEqualTo("1 shared outside with partner.example · added 2 outside people to shared drives (agency.example)")
    }

    @Test
    fun `none is said only from a full read with every SKU covered`() {
        val a = answer(scan())
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("No files were made public or shared outside the domain in the last 30 days, as far as Google's Drive log shows.")
        assertThat(a.items).isEmpty()
    }

    @Test
    fun `accounts on no licence Radar could check make it PARTIAL, never none, and say how many (final review 10)`() {
        val one = answer(scan().copy(uncoveredSeats = 1))
        assertThat(one.state).isEqualTo(AskState.PARTIAL)
        assertThat(one.sentence).isEqualTo("Google's Drive log, as far as Radar could read it, shows no file made public or shared outside the domain in the last 30 days.")
        assertThat(one.notes).contains("1 account could not be checked on this scan, since it holds no licence Radar could check: files it owns may have been shared without Radar seeing it.")
        val many = answer(scan().copy(uncoveredSeats = 3), listOf(row(DriveOwnerKind.SEAT, alice, public = 1)))
        assertThat(many.state).isEqualTo(AskState.PARTIAL)
        assertThat(many.sentence).startsWith("At least 1 person")
        assertThat(many.notes).contains("3 accounts could not be checked on this scan, since they hold no licence Radar could check: files they own may have been shared without Radar seeing it.")
    }

    @Test
    fun `a read cut short or a SKU not covered is PARTIAL, at least, with Security's sentence, and never none`() {
        val cut = answer(scan(partial = setOf(DriveLogEvents.USER_ACCESS, DriveLogEvents.VISIBILITY_HR)), listOf(row(DriveOwnerKind.SEAT, alice, link = 2)))
        assertThat(cut.state).isEqualTo(AskState.PARTIAL)
        assertThat(cut.sentence).isEqualTo("At least 1 person made files public or shared them outside the domain in the last 30 days (Google's Drive log).")
        assertThat(cut.items.single().detail).isEqualTo("at least 2 shareable with anyone who has the link")
        assertThat(cut.notes.first()).isEqualTo(
            "Google's Drive log had more sharing events than Radar reads in one scan, or part of it could not be read (sharing with people outside " +
                "your domain, changes through folders). The counts here are what Radar read: there may be more.",
        )
        val silent = answer(scan(coverage = mapOf("std" to SkuCoverage.SILENT, "plus" to SkuCoverage.UNREAD)))
        assertThat(silent.state).isEqualTo(AskState.PARTIAL)
        assertThat(silent.sentence).isEqualTo("Google's Drive log, as far as Radar could read it, shows no file made public or shared outside the domain in the last 30 days.")
        assertThat(silent.notes).contains(
            "Accounts on Business Starter are not covered: Google's Drive log shows none of their own files' activity, though they used Drive. " +
                "Files they own may have been shared without Radar seeing it.",
            "Accounts on Business Plus could not be checked on this scan: files they own may have been shared without Radar seeing it.",
        )
        // Batch B review 2: a SKU not covered makes the count of people a lower bound too.
        val uncovered = answer(scan(coverage = mapOf("std" to SkuCoverage.SILENT)), listOf(row(DriveOwnerKind.SEAT, alice, public = 1)))
        assertThat(uncovered.state).isEqualTo(AskState.PARTIAL)
        assertThat(uncovered.sentence).isEqualTo("At least 1 person made files public or shared them outside the domain in the last 30 days (Google's Drive log).")
        assertThat(uncovered.items.single().detail).describedAs("the row read in full keeps its exact count").isEqualTo("1 public on the web")
        // A row that names nobody makes the count of people a lower bound (ruling 718).
        val nameless = answer(scan(), listOf(row(DriveOwnerKind.UNMATCHED, null, public = 1), row(DriveOwnerKind.SHARED_DRIVE, null, link = 1)))
        assertThat(nameless.state).isEqualTo(AskState.ANSWERED)
        assertThat(nameless.sentence).startsWith("At least 2 people")
        assertThat(nameless.items.map { it.label }).containsExactly(
            "Files in shared drives, changed by someone outside your domain or not named", "Accounts Radar has no record of",
        ).let { }
    }

    @Test
    fun `UNKNOWN on a refused or unread log, with Security's sentence and nothing else`() {
        val refused = answer(scan(fetched = false, reason = "REFUSED:HTTP_403:forbidden"))
        assertThat(refused.state).isEqualTo(AskState.UNKNOWN)
        assertThat(refused.sentence).isEqualTo(
            "Google did not return its Drive log for your domain (Google's answer: 403 forbidden). Your edition may not include it, or the " +
                "connected admin may not be allowed to see Drive reports. Radar cannot say whether files were shared.",
        )
        assertThat(refused.figures).isEmpty()
        for (unread in listOf(scan(fetched = false, reason = "PERMISSION_DENIED"), null)) {
            val a = answer(unread)
            assertThat(a.state).isEqualTo(AskState.UNKNOWN)
            assertThat(a.sentence).isEqualTo("Google's Drive log could not be read on this scan, so no sharing is shown. That does not mean there was none.")
            assertThat(a.items).isEmpty()
        }
        assertThat(AskFixtures.honest(SecurityAnswers.driveOff(s)).state).isEqualTo(AskState.UNKNOWN)
    }
}
