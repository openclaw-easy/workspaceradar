package com.licencereclaim.agent

import com.licencereclaim.persistence.DriveNews
import com.licencereclaim.persistence.SkuCoverage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Drive sharing spec §6.3-§6.4: the `DRIVE_SHARING` part, template only, counts only, and every other part as it was. */
class BriefingDriveTest {
    private val since = LocalDate.of(2026, 11, 14)
    private val all = BriefingDrive(public = 1, published = 2, link = 3, outside = 4, outsideDomains = 2, members = 1, since = since)
    private val links = BriefingEmail.Links("https://app.test/home", { "https://app.test/p/$it" }, "https://app.test/u", "https://app.test/settings")

    @Test
    fun `the lead says each bit in the spec's order, each only above zero, since the date`() {
        assertThat(BriefingTemplate.driveLead(all)).isEqualTo(
            "In Google's Drive log since 14 November 2026: 1 file made public on the web, 2 published to the web, 3 shared with anyone who " +
                "has the link, 4 shared with people outside your domain (2 domains), 1 outside person added to shared drives.",
        )
        assertThat(BriefingTemplate.driveLead(BriefingDrive(link = 2, outside = 1, outsideDomains = 1, members = 3, since = since))).isEqualTo(
            "In Google's Drive log since 14 November 2026: 2 files shared with anyone who has the link, 1 shared with people outside your domain " +
                "(1 domain), 3 outside people added to shared drives.",
        )
        // Outside sharing Google marked external without naming a domain: no domain count.
        assertThat(BriefingTemplate.driveLead(BriefingDrive(outside = 1, since = since))).isEqualTo("In Google's Drive log since 14 November 2026: 1 file shared with people outside your domain.")
        assertThat(BriefingTemplate.driveLead(BriefingDrive(members = 1, since = since))).isEqualTo("In Google's Drive log since 14 November 2026: 1 outside person added to shared drives.")
    }

    @Test
    fun `a first look, a partial read, and silent or unchecked SKUs say so`() {
        assertThat(BriefingTemplate.driveLead(BriefingDrive(public = 1, since = since, firstLook = true)))
            .isEqualTo("In Google's Drive log in the 7 days before this scan: 1 file made public on the web.")
        assertThat(BriefingTemplate.driveLead(BriefingDrive(public = 1, since = since, incomplete = true, silentSkus = listOf("Google Workspace Business Starter"), unreadSkus = listOf("A", "B", "C"))))
            .isEqualTo(
                "In Google's Drive log since 14 November 2026: 1 file made public on the web. Part of the Drive log could not be read on this scan, " +
                    "so there may be more. Google's Drive log shows nothing for accounts on Google Workspace Business Starter, so their files are " +
                    "not counted. Google's Drive log could not be checked for accounts on A, B and C on this scan, so their files may not be counted.",
            )
    }

    @Test
    fun `the facts come from the scan's news, SKU names for ids, SILENT apart from the rest, dated in the tenant's zone`() {
        val news = DriveNews(Instant.parse("2026-11-13T23:30:00Z"), false, public = 1, outside = 2, outsideDomains = 1, incomplete = true, notCovered = listOf("s1", "s2", "s3"))
        val d = BriefingDrive.of(news, mapOf("s1" to SkuCoverage.SILENT, "s2" to SkuCoverage.UNREAD), mapOf("s1" to "Starter", "s2" to "Plus"), ZoneId.of("Europe/Berlin"))
        assertThat(d).isEqualTo(BriefingDrive(public = 1, outside = 2, outsideDomains = 1, since = since, incomplete = true, silentSkus = listOf("Starter"), unreadSkus = listOf("Plus", "s3")))
    }

    @Test
    fun `the part sits between FLAGGED and PROPOSE, only with something to say, and is the template's alone`() {
        assertThat(BriefingPart.entries.indexOf(BriefingPart.DRIVE_SHARING)).isEqualTo(BriefingPart.entries.indexOf(BriefingPart.FLAGGED) + 1)
        // Alert center spec §5.2: Google's alerts sit between it and PROPOSE.
        assertThat(BriefingPart.entries.indexOf(BriefingPart.PROPOSE)).isEqualTo(BriefingPart.entries.indexOf(BriefingPart.DRIVE_SHARING) + 2)
        val f = BriefingFixtures.everything().copy(flagged = BriefingFlagged(spam = 1), drive = all)
        assertThat(f.parts()).containsSubsequence(BriefingPart.FLAGGED, BriefingPart.DRIVE_SHARING, BriefingPart.PROPOSE)
        assertThat(BriefingFixtures.everything().copy(drive = BriefingDrive(since = since, incomplete = true, unreadWhole = true)).parts()).doesNotContain(BriefingPart.DRIVE_SHARING)
        assertThat(BriefingPart.DRIVE_SHARING).isNotIn(BriefingTemplate.MODEL_PARTS)
        assertThat(f.stable().drive).isEqualTo(BriefingDrive.NONE)
        // The model's words never stand for it: complete() always gives the template's lead.
        val model = BriefingText("h", mapOf(BriefingPart.DRIVE_SHARING to "model words"))
        assertThat(BriefingTemplate.complete(f, model).leads[BriefingPart.DRIVE_SHARING]).isEqualTo(BriefingTemplate.driveLead(all))
    }

    @Test
    fun `every other part, the headline and the email are byte for byte what they were without it`() {
        for (base in listOf(BriefingFixtures.everything(), BriefingFixtures.priced(), BriefingFixtures.proposeOnly(), BriefingFixtures.changesOnly())) {
            val with = base.copy(drive = all)
            val before = BriefingTemplate.write(base)
            val after = BriefingTemplate.write(with)
            assertThat(after.headline).isEqualTo(before.headline)
            assertThat(after.leads - BriefingPart.DRIVE_SHARING).isEqualTo(before.leads)
            val plain = BriefingEmail.render(base, before, emptyMap(), links, "Radar", "a@x.test").text
            val drive = BriefingEmail.render(with, after, emptyMap(), links, "Radar", "a@x.test").text
            assertThat(drive.replace(BriefingTemplate.driveLead(all) + "\n\n", "")).isEqualTo(plain)
        }
    }

    @Test
    fun `alone it has its own headline, and a change email about it names the domain once`() {
        val f = BriefingFixtures.empty().copy(drive = all)
        assertThat(BriefingTemplate.write(f).headline).isEqualTo("Files shared outside example.test")
        assertThat(BriefingEmail.subject(f, BriefingTemplate.write(f).headline, RoutineKind.CHANGES)).isEqualTo("What changed on example.test: Drive sharing")
        assertThat(BriefingEmail.subject(f, BriefingTemplate.write(f).headline)).isEqualTo("Your weekly briefing for example.test: Files shared outside example.test")
        // After the admin log and Google's warnings, as the lead order is.
        assertThat(BriefingTemplate.write(f.copy(adminLog = BriefingAdminLog(suspended = 1))).headline).isEqualTo("Admin changes on example.test")
        assertThat(ChangesRoutine.worthSending(f, findingsMoved = false)).isTrue()
        assertThat(ChangesRoutine.worthSending(BriefingFixtures.empty(), findingsMoved = false)).isFalse()
    }

    @Test
    fun `a read not available is said under the coverage note, only when the scan before read it, and the email names nobody`() {
        val unread = BriefingFixtures.priced().copy(drive = BriefingDrive(unreadWhole = true))
        val text = BriefingEmail.render(unread, BriefingTemplate.write(unread), emptyMap(), links, "Radar", "a@x.test").text
        assertThat(text).contains("From the scan of 21 October 2026.\n\nGoogle's Drive log was not available on this scan.\n\n")
        val quiet = BriefingFixtures.priced().copy(drive = BriefingDrive.NONE)
        assertThat(BriefingEmail.render(quiet, BriefingTemplate.write(quiet), emptyMap(), links, "Radar", "a@x.test").text).doesNotContain("Drive")
        val withAll = BriefingFixtures.priced().copy(drive = all)
        val body = BriefingEmail.render(withAll, BriefingTemplate.write(withAll), emptyMap(), links, "Radar", "a@x.test")
        assertThat(body.text.replace("a@x.test", "")).doesNotContain("@")
    }

    @Test
    fun `a week with the part is never quiet`() {
        val previous = Instant.parse("2026-10-14T06:00:00Z")
        fun facts(drive: BriefingDrive) = BriefingFactsBuilder.build(
            BriefingInputs(
                primaryDomain = "example.test", planType = com.licencereclaim.savings.PlanType.FLEXIBLE, renewalDate = null,
                summary = com.licencereclaim.savings.SavingsSummary(com.licencereclaim.money.Currency.EUR, com.licencereclaim.money.Money(1380, com.licencereclaim.money.Currency.EUR), null, null, com.licencereclaim.savings.PlanType.FLEXIBLE, 1, 0, 0, 0, 5, emptyMap()),
                scanStartedAt = Instant.parse("2026-10-21T06:00:00Z"), thresholdDays = 90, zone = ZoneId.of("UTC"), openFindings = emptyList(),
                openProposals = emptyList(), skuNames = emptyMap(), createdThisScan = emptyList(), latestChange = null, today = LocalDate.of(2026, 10, 21),
                sample = false, previousBriefingAt = previous, drive = drive,
            ),
        )
        assertThat(facts(BriefingDrive.NONE).quiet).isTrue()
        assertThat(facts(all).quiet).isFalse()
        assertThat(facts(all).drive).isEqualTo(all)
    }
}
