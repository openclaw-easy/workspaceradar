package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.DriveNews
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.DriveOwnerRow
import com.licencereclaim.persistence.DriveSharingScanRecord
import com.licencereclaim.persistence.SkuCoverage
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Drive sharing spec §6.1-§6.2: the `DRIVE_FILES_PUBLIC` finding (raise, update, every way it stays open) and its review. */
class DriveFindingTest {
    private val alice = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val bob = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private val carol = UUID.fromString("00000000-0000-0000-0000-00000000000c")
    private val end = Instant.parse("2026-11-21T08:00:00Z")
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun scan(fetched: Boolean = true, read: Set<String> = DriveLogEvents.NAMES.toSet(), partial: Set<String> = emptySet()) = DriveSharingScanRecord(
        fetched = fetched, unavailableReason = null, windowStart = end.minusSeconds(30 * 86_400L), windowEnd = end,
        read = read - partial, partial = partial, unread = emptySet(), notReadable = emptySet(), eventsSeen = 1, outsideOwnerEvents = 0,
        coverage = emptyMap(), news = DriveNews.NONE, boundaryKeys = emptyList(), boundaryComplete = true,
    )

    private fun row(
        kind: DriveOwnerKind, seat: UUID?, public: Int = 0, link: Int = 0, published: Int = 0, outside: Int = 0, restricted: Int = 0,
        open: Int = public + link + published - restricted, viaFolder: Int = 0, folders: Int = 0, members: Int = 0,
        first: String = "2026-11-02T23:30:00Z", last: String = "2026-11-18T10:00:00Z", openViaFolder: Int = viaFolder, openFolders: Int = folders,
    ) = DriveOwnerRow(
        kind, seat, public, link, published, outside, viaFolder, folders, restricted, members, emptyList(), 0, emptyList(), 0, Instant.parse(first), Instant.parse(last), open,
        openViaFolder, openFolders,
    )

    private fun inputs(drive: DriveSharingScanRecord?, rows: List<DriveOwnerRow>) = FindingInputs(
        currency = Currency.EUR, verdicts = emptyList(), savingsLines = emptyList(), activePricedLines = emptyList(), neverUsedSeatSkus = emptyMap(),
        atRiskBeforeRenewalSeatIds = emptySet(), unusedAiAddons = emptyList(), hygiene = emptyList(), hygieneFetched = false, forwardingBySeat = emptyMap(),
        sharedMailboxSeats = emptyList(), editionOversized = null, unassigned = null, currentSeatIds = emptySet(), previousSeatIds = null,
        releasedLicenceValueBySeat = emptyMap(), previousAdminSeatIds = null, previousForwardingSeatIds = null, unavailableKinds = emptySet(),
        zone = berlin, drive = drive, driveOwners = rows,
    )

    private fun drive(i: FindingInputs) = FindingProducers.produce(i).filter { it.kind == FindingKind.DRIVE_FILES_PUBLIC }

    @Test
    fun `one finding per seat that owns an open file, or changed an open shared drive item, with its counts and tenant-zone dates`() {
        val found = drive(inputs(scan(), listOf(
            row(DriveOwnerKind.SEAT, alice, public = 1, link = 2, viaFolder = 1, folders = 1),
            row(DriveOwnerKind.SHARED_DRIVE, bob, link = 1, members = 1),
            row(DriveOwnerKind.SHARED_DRIVE, null, link = 4),
            row(DriveOwnerKind.UNMATCHED, null, public = 3),
        )))
        assertThat(found.map { it.subjectId }).containsExactly(alice, bob)
        val a = found.first()
        assertThat(a.key).isEqualTo("DRIVE_FILES_PUBLIC|$alice|")
        assertThat(a.subjectType).isEqualTo(SubjectType.SEAT)
        assertThat(a.monthlyMinor).describedAs("no figure").isNull()
        assertThat(a.confidence).isEqualTo(Confidence.HIGH)
        assertThat(a.details).containsEntry("open", 3).containsEntry("public", 1).containsEntry("link", 2).containsEntry("published", 0)
            .containsEntry("viaFolder", 1).containsEntry("folders", 1).containsEntry("sharedDrive", false).containsEntry("ownFiles", true)
            .containsEntry("atLeast", false)
            // 23:30 UTC on 2 November is 3 November in Berlin.
            .containsEntry("firstOn", "2026-11-03").containsEntry("lastOn", "2026-11-18")
        assertThat(found[1].details).containsEntry("sharedDrive", true).containsEntry("ownFiles", false)
        assertThat(DriveFindingDetails.of(a.let { finding(it) })).isNotNull()
    }

    @Test
    fun `files restricted again, outside sharing alone and outside members alone raise nothing (ruling 700)`() {
        val found = drive(inputs(scan(), listOf(
            // Made public, then link-shared, then restricted: two kinds, one restricted file, nothing open.
            row(DriveOwnerKind.SEAT, alice, public = 1, link = 1, restricted = 1, open = 0),
            row(DriveOwnerKind.SEAT, bob, outside = 3),
            row(DriveOwnerKind.SHARED_DRIVE, carol, members = 2),
        )))
        assertThat(found).isEmpty()
    }

    @Test
    fun `a seat's own and shared drive rows make one finding together, and folders count the open files only (ruling 722)`() {
        val found = drive(inputs(scan(), listOf(
            row(DriveOwnerKind.SEAT, alice, public = 1, outside = 2, viaFolder = 2, folders = 1, openViaFolder = 1, openFolders = 0, first = "2026-11-05T10:00:00Z"),
            row(DriveOwnerKind.SHARED_DRIVE, alice, link = 2, first = "2026-11-06T10:00:00Z", last = "2026-11-19T10:00:00Z"),
        ))).single()
        assertThat(found.details).containsEntry("open", 3).containsEntry("sharedDrive", true).containsEntry("ownFiles", true)
            .containsEntry("firstOn", "2026-11-05").containsEntry("lastOn", "2026-11-19")
        assertThat(found.details).containsEntry("viaFolder", 1).containsEntry("folders", 0)
    }

    @Test
    fun `the finding and its review are dated by the open-to-anyone changes, not by outside shares on the same row (final review 2)`() {
        // Alice shared a file outside on 3 November and made one shareable with anyone who has the link on 18 November.
        fun ev(key: String, at: String, vararg params: Pair<String, String>) = com.licencereclaim.google.DriveEvent(
            key, DriveLogEvents.USER_ACCESS.takeIf { "target_user" in params.toMap() } ?: DriveLogEvents.VISIBILITY, Instant.parse(at),
            "alice@x.test", "USER", key, "document", "alice@x.test", false, params.toMap(),
        )
        val rows = com.licencereclaim.drive.DriveAggregator.owners(listOf(
            ev("f1", "2026-11-03T09:00:00Z", "new_value" to "can_view", "target_user" to "client@partner.example"),
            ev("f2", "2026-11-18T09:00:00Z", "new_value" to "people_with_link"),
        ), mapOf("alice@x.test" to alice), setOf("x.test")).rows
        assertThat(rows.single().firstAt).describedAs("the row keeps every change, for Security").isEqualTo(Instant.parse("2026-11-03T09:00:00Z"))
        val found = drive(inputs(scan(), rows)).single()
        assertThat(found.details).containsEntry("firstOn", "2026-11-18").containsEntry("lastOn", "2026-11-18")
        val text = ProposalText.drivePublic(DriveFindingDetails.of(finding(found))!!, "alice@x.test", sharedDrive = false, settingsOpen = false)
        assertThat(text).startsWith("Google's Drive log showed that on 18 November 2026 this account made 1 file shareable with anyone who has the link.")
            .contains("filter by owner alice@x.test from 18 November 2026 to 18 November 2026").doesNotContain("3 November")
        // Details stored before the open dates existed still read their row dates.
        val old = drive(inputs(scan(), listOf(row(DriveOwnerKind.SEAT, alice, link = 1)))).single()
        assertThat(old.details).containsEntry("firstOn", "2026-11-03").containsEntry("lastOn", "2026-11-18")
    }

    @Test
    fun `a partial read with the finding's names complete resolves as a full one, and one without them raises at least and keeps every one open`() {
        val othersPartial = scan(partial = setOf(DriveLogEvents.USER_ACCESS, DriveLogEvents.MEMBERSHIP))
        assertThat(FindingProducers.driveUnavailable(othersPartial)).isFalse()
        assertThat(drive(inputs(othersPartial, listOf(row(DriveOwnerKind.SEAT, alice, link = 1)))).single().details).containsEntry("atLeast", false)

        for (name in DriveLogEvents.FINDING_NAMES) {
            val cut = scan(partial = setOf(name))
            assertThat(FindingProducers.driveUnavailable(cut)).describedAs(name).isTrue()
            assertThat(drive(inputs(cut, listOf(row(DriveOwnerKind.SEAT, alice, link = 1)))).single().details).describedAs(name).containsEntry("atLeast", true)
        }
        assertThat(FindingProducers.driveUnavailable(scan(read = DriveLogEvents.NAMES.toSet() - DriveLogEvents.VISIBILITY_HR))).isTrue()
    }

    @Test
    fun `a refused or unread read, or none at all, raises nothing and resolves nothing`() {
        val rows = listOf(row(DriveOwnerKind.SEAT, alice, public = 1))
        assertThat(drive(inputs(scan(fetched = false), rows))).isEmpty()
        assertThat(drive(inputs(null, rows))).isEmpty()
        assertThat(FindingProducers.driveUnavailable(scan(fetched = false))).isTrue()
        assertThat(FindingProducers.driveUnavailable(null)).isTrue()
    }

    @Test
    fun `a seat is covered by its own counted file or by LOGGED and NO_SIGNAL licences only, and SILENT, UNREAD, unnamed or none is unknown`() {
        val d = UUID.randomUUID()
        val e = UUID.randomUUID()
        val f = UUID.randomUUID()
        val g = UUID.randomUUID()
        val coverage = mapOf("logged" to SkuCoverage.LOGGED, "quiet" to SkuCoverage.NO_SIGNAL, "silent" to SkuCoverage.SILENT, "unread" to SkuCoverage.UNREAD)
        val skus = mapOf(
            alice to listOf("silent"), bob to listOf("logged"), carol to listOf("quiet", "logged"), d to listOf("unread"),
            e to listOf("logged", "silent"), f to listOf("unknown-sku"),
        )
        val unknown = FindingProducers.driveUnknownSeats(setOf(alice, bob, carol, d, e, f, g), coverage, skus, listOf(row(DriveOwnerKind.SEAT, alice, public = 1)))
        assertThat(unknown).describedAs("alice owns a counted file: positive evidence").containsExactlyInAnyOrder(d, e, f, g)
    }

    private fun finding(c: FindingCandidate, state: AdminState = AdminState.OPEN) = Finding(
        id = UUID.nameUUIDFromBytes(c.key.toByteArray()), tenantId = UUID.randomUUID(), kind = c.kind, subjectType = c.subjectType, subjectId = c.subjectId,
        skuId = c.skuId, key = c.key, monthlyMinor = null, currency = null, provenance = null, confidence = c.confidence, details = c.details,
        firstSeenAt = end, lastSeenAt = end, firstScanJobId = UUID.randomUUID(), lastScanJobId = UUID.randomUUID(), resolvedAt = null,
        resolvedByScanJobId = null, adminState = state, snoozedUntil = null, ignoreReason = null,
    )

    private fun details(
        public: Int = 0, published: Int = 0, link: Int = 0, restricted: Int = 0, viaFolder: Int? = null, sharedDrive: Boolean = false,
        ownFiles: Boolean = true, atLeast: Boolean = false,
    ) = DriveFindingDetails(
        public + published + link - restricted, public, published, link, restricted, viaFolder, null, end, end,
        LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 18), sharedDrive, ownFiles, atLeast,
    )

    private val tail = " Radar never sees file names and changes no sharing."

    @Test
    fun `the review text is the spec's, word for word, for one public file`() {
        assertThat(ProposalText.drivePublic(details(public = 1), "alice@x.test", sharedDrive = false, settingsOpen = false)).isEqualTo(
            "Google's Drive log showed that from 3 November 2026 to 18 November 2026 this account made 1 file public on the web. Anyone with the link, or anyone on " +
                "the web for a public or published file, can open it without signing in, unless its sharing was changed since in a way the log did not show.$tail To find it, open Reporting, then Audit and " +
                "investigation, then Drive log events in the Admin console, and filter by owner alice@x.test from 3 November 2026 to 18 November " +
                "2026. If a file should not be open to anyone, ask its owner to set its sharing to Restricted, or change it yourself from the log's results.",
        )
    }

    @Test
    fun `bits are joined with commas and and, pluralised, through a folder, at least, restricted again and the settings clause`() {
        val text = ProposalText.drivePublic(details(public = 2, published = 1, link = 3, restricted = 1, viaFolder = 2, atLeast = true), "a@x.test", false, settingsOpen = true)
        assertThat(text).startsWith(
            "Google's Drive log showed that from 3 November 2026 to 18 November 2026 this account made at least 2 files public on the web, published at least 1 to " +
                "the web and made at least 3 shareable with anyone who has the link (at least 2 of them through a folder). Anyone with the link, " +
                "or anyone on the web for a public or published file, can open them without signing in, unless their sharing was changed since in a way the log did not show. 1 was restricted again since.$tail To find them,",
        )
        assertThat(text).endsWith(
            "from the log's results. Your Drive settings allow sharing with anyone who has the link in some organisational units (Security, Settings).",
        )
        assertThat(ProposalText.drivePublic(details(link = 2, restricted = 2), "a@x.test", false, false)).contains("2 were restricted again since.")
        // Ruling 706: the noun goes on the first bit, whichever it is.
        assertThat(ProposalText.drivePublic(details(published = 1, link = 1), "a@x.test", false, false))
            .contains("this account published 1 file to the web and made 1 shareable with anyone who has the link.")
        assertThat(ProposalText.drivePublic(details(link = 2), "a@x.test", false, false)).contains("this account made 2 files shareable with anyone who has the link.")
    }

    @Test
    fun `it or them follows the files still open, one day reads on, and a finding not seen again says so (Batch B review 1, 3)`() {
        // Public, then link-shared: two kinds, one file still open.
        val one = DriveFindingDetails(1, 1, 0, 1, 0, null, null, end, end, LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 3), false, true, false)
        val text = ProposalText.drivePublic(one, "a@x.test", false, false)
        assertThat(text).startsWith("Google's Drive log showed that on 3 November 2026 this account made 1 file public on the web and made 1 shareable")
            .contains("can open it without signing in, unless its sharing").contains("To find it,").doesNotContain("last 30 days")
        assertThat(text).doesNotContain("This scan could not check")
        // Final review 3: one file still open is "it".
        assertThat(ProposalText.drivePublic(one, "a@x.test", false, false, notSeenAgain = true))
            .contains("the log did not show. This scan could not check this account's files again, so Radar cannot say whether it is still open. Radar never sees")
        assertThat(ProposalText.drivePublic(details(link = 2), "a@x.test", false, false, notSeenAgain = true))
            .contains("the log did not show. This scan could not check this account's files again, so Radar cannot say whether they are still open. Radar never sees")
        assertThat(ProposalText.driveNotSeenAgain(1)).isEqualTo("This scan could not check this account's files again, so Radar cannot say whether it is still open.")
    }

    @Test
    fun `shared drive items are filtered by actor, and an account that is both says both (ruling 707)`() {
        val shared = ProposalText.drivePublic(details(link = 1, sharedDrive = true, ownFiles = false), "bob@x.test", sharedDrive = true, settingsOpen = false)
        assertThat(shared).contains("this account, in shared drives, made 1 file shareable").contains("and filter by actor bob@x.test from")
        val both = ProposalText.drivePublic(details(public = 1, link = 1, sharedDrive = true), "bob@x.test", sharedDrive = true, settingsOpen = false)
        assertThat(both).contains("this account, in its own files and in shared drives, made").contains("filter by owner, then by actor, bob@x.test from")
    }

    private fun ctx(findings: List<Finding>, raised: Map<String, Set<UUID>> = emptyMap(), drive: Boolean = true, securityReads: Boolean = false, emails: Map<UUID, String> = mapOf(alice to "alice@x.test"), thisScan: UUID = UUID.randomUUID()) =
        ProposalContext(
            findings, PlanType.FLEXIBLE, null, emptySet(), null, emptySet(), emptySet(), emptySet(), emptySet(), emptySet(), emptySet(), emptySet(),
            emptyMap(), thisScan, LocalDate.of(2026, 11, 21), suspensionsEnabled = false, raisedReviews = raised,
            securityReads = securityReads, driveSharing = drive, seatEmails = emails,
        )

    private val open = drive(inputs(scan(), listOf(row(DriveOwnerKind.SEAT, alice, public = 1)))).single().let { finding(it) }

    @Test
    fun `one review per open finding, with no figure and no action, linking the console, raised once per finding`() {
        val cand = ProposalRules.propose(ctx(listOf(open))).single()
        assertThat(cand.kind).isEqualTo(ProposalKind.REVIEW)
        assertThat(cand.key).isEqualTo(ProposalKey.of(ProposalKind.REVIEW, alice, null, FindingKind.DRIVE_FILES_PUBLIC))
        assertThat(cand.monthlyMinor).isNull()
        assertThat(cand.realisable).isEqualTo(Realisable.NONE)
        assertThat(cand.reviewUrl).isEqualTo(ProposalRules.CONSOLE_HOME).isEqualTo("https://admin.google.com/")
        assertThat(cand.explanation).contains("filter by owner alice@x.test")
        assertThat(ProposalKind.REVIEW.approvableByLink).isFalse()
        // Once per finding: marked done or expired, it is not raised again while the same finding stays open; the text still updates.
        assertThat(ProposalRules.propose(ctx(listOf(open), raised = mapOf(cand.key to setOf(open.id))))).isEmpty()
        assertThat(ProposalRules.driveReviews(ctx(listOf(open), raised = mapOf(cand.key to setOf(open.id))))).hasSize(1)
    }

    @Test
    fun `the review says when this scan did not see the finding again (ruling 723)`() {
        val notSeen = ProposalText.driveNotSeenAgain(1)
        assertThat(ProposalRules.driveReviews(ctx(listOf(open), thisScan = open.lastScanJobId)).single().explanation).doesNotContain(notSeen)
        assertThat(ProposalRules.driveReviews(ctx(listOf(open))).single().explanation).contains(notSeen)
        // Final review 5: only when the Drive read itself could not check the seat again, not when the finding is kept open for
        // another reason (a DEGRADED verdict) by a read that covered the seat.
        fun text(recheck: DriveRecheck) = ProposalRules.driveReviews(ctx(listOf(open)).copy(driveRecheck = recheck)).single().explanation
        assertThat(text(DriveRecheck(readUnavailable = false, unknownSeats = emptySet()))).doesNotContain(notSeen)
        assertThat(text(DriveRecheck(readUnavailable = false, unknownSeats = setOf(alice)))).contains(notSeen)
        assertThat(text(DriveRecheck(readUnavailable = true, unknownSeats = emptySet()))).contains(notSeen)
    }

    @Test
    fun `no Drive review with the gate off, without the seat's address, for a finding set aside, or for an ignored kind`() {
        assertThat(ProposalRules.propose(ctx(listOf(open), drive = false))).isEmpty()
        assertThat(ProposalRules.driveReviews(ctx(listOf(open), drive = false))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(open), emails = emptyMap()))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(open.copy(adminState = AdminState.SNOOZED))))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(open)).copy(ignoredKinds = setOf(FindingKind.DRIVE_FILES_PUBLIC)))).isEmpty()
    }

    @Test
    fun `the settings clause only with the security reads on and an open public-links settings finding`() {
        val setting = finding(FindingCandidate(FindingKind.SETTING_DRIVE_PUBLIC_LINKS, SubjectType.DOMAIN, null, null, null, null, null, Confidence.HIGH, emptyMap()))
        val clause = "Your Drive settings allow sharing with anyone who has the link"
        assertThat(ProposalRules.driveReviews(ctx(listOf(open, setting), securityReads = true)).single().explanation).contains(clause)
        assertThat(ProposalRules.driveReviews(ctx(listOf(open, setting), securityReads = false)).single().explanation).doesNotContain(clause)
        assertThat(ProposalRules.driveReviews(ctx(listOf(open), securityReads = true)).single().explanation).doesNotContain(clause)
    }

    @Test
    fun `the review never names a file, a title or an outside domain, its details hold counts and dates only`() {
        assertThat(open.details.keys).containsExactlyInAnyOrder(
            "open", "public", "published", "link", "restrictedAgain", "viaFolder", "folders", "firstAt", "lastAt", "firstOn", "lastOn", "sharedDrive", "ownFiles", "atLeast",
        )
        assertThat(open.details.values.filterIsInstance<String>()).allSatisfy { assertThat(it).doesNotContain("@") }
    }
}
