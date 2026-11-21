package com.licencereclaim.ask

import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalRules
import com.licencereclaim.agent.ProposalText
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.hygiene.SeatHygiene
import com.licencereclaim.persistence.ForwardingRow
import com.licencereclaim.persistence.ForwardingScanRecord
import com.licencereclaim.persistence.HygieneScanRecord
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** [rows]: the scan's `seat_hygiene`, read only when the report was fetched; [findings]: the tenant's open findings. */
data class HygieneInputs(
    val scan: HygieneScanRecord?,
    val rows: List<SeatHygiene>,
    val emails: Map<UUID, String>,
    val findings: List<Finding>,
    val proposals: OpenProposals,
    /** Ruling 349: the agent's hook reconciled the scan's findings. */
    val reconciled: Boolean = true,
    /** Settings audit spec §2 (ruling 510): the scan's admin roles, only when they were read; null, the answer is as without them. */
    val roles: AdminRolesRead? = null,
)

/**
 * A READ roles read for `WHO_ADMINS`: each seat's described roles, the seats one of whose roles is the super admin role, and how
 * many distinct groups hold a role (ruling 540).
 */
data class AdminRolesRead(val bySeat: Map<UUID, List<String>>, val groups: Int, val superRoleSeats: Set<UUID> = emptySet())

/** [rows]: the scan's `mail_forwarding`, read only when fetched; [seatByEmail]: lower-cased address to seat. */
data class ForwardingInputs(val scan: ForwardingScanRecord?, val rows: List<ForwardingRow>, val seatByEmail: Map<String, UUID>, val proposals: OpenProposals)

/**
 * Drive sharing spec §6.5: the scan's Drive read and its owner rows (read only when fetched), seat addresses and SKU names (read only
 * when a row or a not-covered SKU needs them). Null [scan]: none stored for the scan.
 */
data class DriveInputs(
    val scan: com.licencereclaim.persistence.DriveSharingScanRecord?,
    val rows: List<com.licencereclaim.persistence.DriveOwnerRow>,
    val emails: Map<UUID, String>,
    val skuNames: Map<String, String>,
    val proposals: OpenProposals?,
)

/** Spec 2026-11-20 §1.4: facts from the account report and the sign-in log, in plain words (no alarm words). Pure. */
object SecurityAnswers {
    const val HYGIENE_ANCHOR = "/security#account-hygiene"
    const val FORWARDING_ANCHOR = "/security#forwarding"
    private val engine = HygieneEngine()

    private fun superFirst(rows: List<SeatHygiene>, emails: Map<UUID, String>): List<Pair<SeatHygiene, String>> =
        // `seat_hygiene.seat_id` references `seat`, so every row has an address: nothing is dropped here.
        rows.mapNotNull { r -> emails[r.seatId]?.let { r to it } }
            .sortedWith(compareBy<Pair<SeatHygiene, String>> { if (it.first.superAdmin == true) 0 else 1 }.thenBy { it.second })

    /** Ruling 327: accounts Security's Admins filter lists but the tallies leave out (suspended or archived); null when none. */
    private fun inactiveAdmins(rows: List<SeatHygiene>): Int? = rows.count { it.admin == true && (it.suspended || it.archived) }.takeIf { it > 0 }

    /** The forwarding card shows `windowStart.slice(0, 10)` and `turnedOnAt.slice(0, 10)`: UTC days (ruling 328). */
    private fun utcDay(i: Instant): String = AskText.date(i.atZone(ZoneOffset.UTC).toLocalDate())

    const val DRIVE_ANCHOR = "/security#drive-sharing"

    /** Drive sharing spec §7.2: with the gate off nothing is read, and nothing is claimed (the controller answers 404 before this). */
    fun driveOff(s: AskScan): AskAnswer = AskAnswers.answer(AskQuestion.DRIVE_SHARED_OUTSIDE, AskState.UNKNOWN, AskText.driveOff(s.agent))

    /**
     * Drive sharing spec §6.5, the same rows as Security's section (§5) in its order. ANSWERED only for a read of every name with every
     * SKU covered; PARTIAL ("at least", and §3.5's sentence) when a name was cut short or a SKU is not covered, since then no absence
     * is complete; UNKNOWN when the log was refused or not read. A count of people with a row that names nobody (shared drive items
     * changed by no seat, or owners Radar has no record of) is "at least" (ruling 718).
     */
    fun driveSharedOutside(s: AskScan, i: DriveInputs): AskAnswer {
        val q = AskQuestion.DRIVE_SHARED_OUTSIDE
        val step = AskStep(AskStepKind.SECURITY, AskText.SEE_DRIVE, DRIVE_ANCHOR)
        val state = com.licencereclaim.drive.DriveSharingView.state(i.scan, finished = true, enabled = true)
        when (state) {
            com.licencereclaim.drive.DriveSharingState.REFUSED ->
                return AskAnswers.answer(q, AskState.UNKNOWN, AskText.driveRefused(com.licencereclaim.drive.DriveSharingView.refusedReason(i.scan), s.agent), next = listOf(step))
            com.licencereclaim.drive.DriveSharingState.READ, com.licencereclaim.drive.DriveSharingState.PARTIAL -> Unit
            else -> return AskAnswers.answer(q, AskState.UNKNOWN, AskText.DRIVE_UNREAD, next = listOf(step))
        }
        val scan = i.scan!!
        val cut = state == com.licencereclaim.drive.DriveSharingState.PARTIAL
        val silent = com.licencereclaim.drive.DriveSharingView.notCovered(scan, i.skuNames)
        val unchecked = com.licencereclaim.drive.DriveSharingView.unchecked(scan, i.skuNames)
        val noSignal = com.licencereclaim.drive.DriveSharingView.noSignal(scan, i.skuNames)
        val uncovered = com.licencereclaim.drive.DriveSharingView.uncovered(scan)
        val partial = cut || silent.isNotEmpty() || unchecked.isNotEmpty() || uncovered > 0
        val least = if (cut) "at least " else ""
        val rows = com.licencereclaim.drive.DriveSharingView.ordered(i.rows, i.emails)
        val seats = rows.mapNotNull { it.seatId }.toSet()
        val nameless = rows.count { it.seatId == null }
        val people = seats.size + nameless
        val sentence = when {
            // Batch B review 2: any PARTIAL, a SKU not covered included, is a lower bound.
            people > 0 -> AskText.driveSharers(people, atLeast = partial || nameless > 0)
            partial -> AskText.driveNoneSeen(s.agent)
            else -> AskText.NO_DRIVE_SHARING
        }
        fun skus(names: List<String>) = if (names.size <= 1) names.joinToString("") else names.dropLast(1).joinToString(", ") + " and " + names.last()
        val notes = listOfNotNull(
            if (cut) AskText.drivePartial(s.agent, com.licencereclaim.drive.DriveSharingView.partialKinds(scan)) else null,
            silent.takeIf { it.isNotEmpty() }?.let { AskText.driveNotCovered(skus(it), s.agent) },
            unchecked.takeIf { it.isNotEmpty() }?.let { AskText.driveUnchecked(skus(it), s.agent) },
            uncovered.takeIf { it > 0 }?.let { AskText.driveUncoveredAccounts(it, s.agent) },
            noSignal.takeIf { it.isNotEmpty() }?.let { AskText.driveNoSignal(skus(it)) },
            AskText.driveHistory(scan.windowStart.atZone(s.zone).toLocalDate()),
        )
        val items = rows.map { r ->
            val email = r.seatId?.let(i.emails::get)
            val label = when (r.kind) {
                com.licencereclaim.persistence.DriveOwnerKind.SEAT -> email ?: AskText.driveUnmatched(s.agent)
                com.licencereclaim.persistence.DriveOwnerKind.SHARED_DRIVE -> email?.let(AskText::driveSharedBy) ?: AskText.DRIVE_SHARED_BY_NOBODY_NAMED
                com.licencereclaim.persistence.DriveOwnerKind.UNMATCHED -> AskText.driveUnmatched(s.agent)
            }
            val review = r.seatId?.let { i.proposals?.review(it, FindingKind.DRIVE_FILES_PUBLIC) }
            AskItem(
                label,
                AskText.driveRow(
                    r.publicFiles, r.publishedFiles, r.linkFiles, r.outsideFiles, r.outsideFileDomains, r.moreFileDomains, r.outsideMembers,
                    r.memberDomains, r.moreMemberDomains, r.restrictedAgain, least,
                ),
                r.seatId, proposalId = review?.id, proposalLabel = review?.let { AskText.REVIEW },
            )
        }
        return AskAnswers.answer(
            q, if (partial) AskState.PARTIAL else AskState.ANSWERED, sentence, notes,
            listOf(AskAnswers.count(people, "person", "people", AskText.source(AskText.DRIVE_SOURCE, s.scanOn))),
            items, DRIVE_ANCHOR, AskText.SEE_DRIVE, listOf(step),
        )
    }

    fun adminsNo2sv(s: AskScan, i: HygieneInputs): AskAnswer {
        val q = AskQuestion.ADMINS_NO_2SV
        val hygiene = AskStep(AskStepKind.SECURITY, AskText.SEE_HYGIENE, HYGIENE_ANCHOR)
        val console = AskStep(AskStepKind.CONSOLE, AskText.OPEN_2SV_CONSOLE, ProposalRules.CONSOLE_2SV)
        val scan = i.scan
        if (scan == null || !scan.fetched) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.hygieneUnread(s.agent, AskText.USES_2SV), next = listOf(hygiene, console))
        // Ruling 353: Google's report date only; with none, no date is named rather than the scan's under Google's name.
        val date = scan.reportDate?.let(AskText::date)
        // Ruling 289: Security's own tallies, over its own population.
        val summary = engine.summarise(i.rows)
        val admins = summary.admins.yes
        val without = summary.adminsTwoSvEnrolled.no
        val unreported = summary.adminsTwoSvEnrolled.unknown
        val roleUnknown = summary.admins.unknown
        // Ruling 337: with every admin unreported, nothing is known about their 2-step verification.
        val noneReported = admins > 0 && without == 0 && unreported == admins
        val sentence = when {
            admins == 0 -> AskText.noAdminShown(date)
            without > 0 -> AskText.adminsWithout2sv(without, admins, date)
            noneReported -> AskText.adminsAllUnreported(admins, date)
            unreported == 0 && roleUnknown == 0 -> AskText.allAdmins2sv(admins, date)
            else -> AskText.reportedAdmins2sv(admins - unreported, date)
        }
        val active = HygieneEngine.active(i.rows)
        val notEnforced = active.count { it.twoSvEnrolled == false && it.twoSvEnforced == false }
        val notes = listOfNotNull(
            if (unreported > 0 && !noneReported) AskText.adminsUnreported(unreported) else null,
            if (roleUnknown > 0) AskText.roleUnreported(roleUnknown) else null,
            AskText.domainWide2sv(summary.seatCount, summary.twoSvEnrolled.no, summary.twoSvEnrolled.unknown, date),
            if (notEnforced > 0) AskText.notEnforced(notEnforced) else null,
            // Ruling 343: the linked list (Security's Admins filter) shows these too.
            inactiveAdmins(i.rows)?.let(AskText::inactiveAdmins),
        )
        val items = superFirst(active.filter { it.admin == true && it.twoSvEnrolled == false }, i.emails).map { (r, email) ->
            AskItem(email, if (r.superAdmin == true) AskText.SUPER_ADMIN_ITEM else AskText.ADMIN_ROLE_ITEM, r.seatId)
        }
        val review = i.proposals.review(null, FindingKind.NO_2SV)
        return AskAnswers.answer(
            q, when {
                noneReported -> AskState.UNKNOWN
                unreported > 0 || roleUnknown > 0 -> AskState.PARTIAL
                else -> AskState.ANSWERED
            }, sentence, notes,
            listOfNotNull(
                // Rulings 329, 340: each count is the complement, within what Google reported, of the Security card it names.
                // Ruling 356: with every admin unreported there is no count of admins without it to state.
                if (noneReported) null else AskAnswers.count(without, "admin without it", "admins without it", AskText.source(AskText.ADMINS_2SV_COMPLEMENT, s.scanOn)),
                AskAnswers.count(summary.twoSvEnrolled.no, "active account without it", "active accounts without it", AskText.source(AskText.ENROLLED_2SV_COMPLEMENT, s.scanOn)),
            ),
            items, HYGIENE_ANCHOR, AskText.SEE_HYGIENE,
            listOf(review?.let { AskStep(AskStepKind.PROPOSAL, AskText.REVIEW, proposalIds = listOf(it.id)) }, hygiene, console),
        )
    }

    fun whoAdmins(s: AskScan, i: HygieneInputs): AskAnswer {
        val q = AskQuestion.WHO_ADMINS
        val console = AskStep(AskStepKind.CONSOLE, AskText.OPEN_ROLES_CONSOLE, ProposalRules.CONSOLE_ROLES)
        val scan = i.scan
        if (scan == null || !scan.fetched) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.hygieneUnread(s.agent, AskText.HOLDS_ADMIN_ROLE), next = listOf(console))
        val date = scan.reportDate?.let(AskText::date)
        val summary = engine.summarise(i.rows)
        val active = HygieneEngine.active(i.rows)
        val admins = active.filter { it.admin == true }
        // "{s} of them": super admins among the admins counted, so the part is never larger than the whole.
        val supers = admins.count { it.superAdmin == true }
        val roleUnknown = summary.admins.unknown
        // Ruling 330: only what this scan saw; a finding kept open from an older scan says nothing about S.
        val current = i.findings.filter { it.lastScanJobId == s.jobId }
        val sole = current.any { it.kind == FindingKind.SOLE_SUPER_ADMIN }
        val notes = listOfNotNull(
            if (sole) AskText.SOLE_SUPER_ADMIN else null,
            // Ruling 349: before the hook reconciled S, no sole-super-admin note or "new" mark is a judgement.
            if (!i.reconciled) AskText.adminFindingsPending(s.agent) else null,
            if (roleUnknown > 0) AskText.roleUnreported(roleUnknown) else null,
            inactiveAdmins(i.rows)?.let(AskText::inactiveAdmins),
            // Ruling 510: a role held through a group, whose members Radar cannot see.
            i.roles?.groups?.takeIf { it > 0 }?.let { AskText.groupAdmins(s.agent, it) },
        )
        val items = superFirst(admins, i.emails).map { (r, email) ->
            // Ruling 391: the role names only add to an account the Directory flags; none read, the label is as before.
            val named = i.roles?.bySeat?.get(r.seatId)?.takeIf { it.isNotEmpty() }?.joinToString("; ")
            val parts = if (r.superAdmin == true) {
                // Never "never": a date only when Google gave one.
                // Review fix 4: the Directory says super admin; the label stays unless a role read names the super admin role.
                val label = if (named != null && r.seatId in i.roles!!.superRoleSeats) named else listOfNotNull(AskText.SUPER_ADMIN_ITEM, named).joinToString(" · ")
                listOfNotNull(label, r.lastSignInAt?.let { AskText.lastSignedIn(it.atZone(s.zone).toLocalDate()) })
            } else {
                val role = current.firstOrNull { it.kind == FindingKind.ADMIN_ROLE && it.subjectId == r.seatId }
                listOfNotNull(named ?: AskText.ADMIN_ROLE_ITEM, role?.takeIf { it.details["newSinceLastScan"] == true }?.let { AskText.newAdmin(ProposalText.detailDate(it, "grantedOn")) })
            }
            val review = i.proposals.review(r.seatId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN) ?: i.proposals.review(r.seatId, FindingKind.ADMIN_ROLE)
            AskItem(email, parts.joinToString(" · "), r.seatId, proposalId = review?.id, proposalLabel = review?.let { AskText.REVIEW })
        }
        val soleReview = i.proposals.review(null, FindingKind.SOLE_SUPER_ADMIN)
        val groupReview = i.roles?.let { i.proposals.review(null, FindingKind.ADMIN_ROLE_VIA_GROUP) }
        return AskAnswers.answer(
            q, if (roleUnknown > 0 || !i.reconciled) AskState.PARTIAL else AskState.ANSWERED,
            if (admins.isEmpty()) AskText.noAdminShown(date) else AskText.admins(admins.size, supers, date), notes,
            listOf(AskAnswers.count(admins.size, "admin account", "admin accounts", AskText.source("Security, account hygiene", s.scanOn))),
            items, HYGIENE_ANCHOR, AskText.SEE_HYGIENE,
            listOfNotNull(soleReview, groupReview).map { AskStep(AskStepKind.PROPOSAL, AskText.REVIEW, proposalIds = listOf(it.id)) } + console,
        )
    }

    fun forwardingOutside(s: AskScan, i: ForwardingInputs): AskAnswer {
        val q = AskQuestion.FORWARDING_OUTSIDE
        val step = AskStep(AskStepKind.SECURITY, AskText.SEE_FORWARDING, FORWARDING_ANCHOR)
        val scan = i.scan
        if (scan == null || !scan.fetched) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.forwardingUnread(s.agent), next = listOf(step))
        val since = utcDay(scan.windowStart)
        // Ruling 303: people, by address; one item per (person, outside domain).
        val people = i.rows.map { it.actorEmail.lowercase() }.distinct().size
        val items = i.rows.sortedWith(compareByDescending<ForwardingRow> { it.turnedOnAt }.thenBy { it.actorEmail }).map { r ->
            val seat = i.seatByEmail[r.actorEmail.lowercase()]
            val review = seat?.let { i.proposals.review(it, FindingKind.MAIL_FORWARDED_OUTSIDE) }
            AskItem(r.actorEmail, AskText.forwardingItem(r.destinationDomain, utcDay(r.turnedOnAt)), seat, proposalId = review?.id, proposalLabel = review?.let { AskText.REVIEW })
        }
        return AskAnswers.answer(
            q, AskState.ANSWERED, if (people > 0) AskText.forwarding(people, since) else AskText.noForwarding(since), listOf(AskText.FORWARDING_ROUTING),
            listOf(AskAnswers.count(people, "person", "people", AskText.source("Security, Mail forwarded outside your domain", s.scanOn))),
            items, FORWARDING_ANCHOR, AskText.SEE_FORWARDING, listOf(step),
        )
    }
}
