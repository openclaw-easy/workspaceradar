package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dns.MailDnsGap
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnTreatment
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.money.Currency
import com.licencereclaim.money.MoneyText
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsLabels
import java.time.LocalDate
import java.util.UUID

/**
 * Spec 2026-11-19 (admin log) §4, ruling 225: what the Archived User review needs beyond the findings. Supplied only by the scan
 * hook's context; null, no review is raised. [declaredMinor]: the admin's own price per Archived User SKU in [currency], the only
 * price it ever states (Rule 3). [archivedSeats]: seats on Archived User licences when product 101034 was READ, else null.
 */
data class ArchivedUserFacts(val currency: Currency, val declaredMinor: Map<String, Long>, val holders: Set<UUID>, val archivedSeats: Int?)

/** What [ProposalRules] needs beyond the findings themselves. All of it is stored data. */
data class ProposalContext(
    val findings: List<Finding>,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    /** Seats holding an admin role on this scan: never proposed on (spec §4.2). */
    val adminSeats: Set<UUID>,
    /** The seat of the admin whose credential we hold, if it is on the roster. */
    val connectedAdminSeat: UUID?,
    val ignoredSeats: Set<UUID>,
    val ignoredKinds: Set<FindingKind>,
    /** Keys of proposals already PROPOSED or APPROVED. */
    val openProposalKeys: Set<String>,
    /** Keys declined within [ProposalRules.DECLINE_COOLDOWN_DAYS]. */
    val recentlyDeclinedKeys: Set<String>,
    val suspendedSeats: Set<UUID>,
    /** Seats with any activity inside the window on this scan (an ACTIVE verdict). */
    val activeSeats: Set<UUID>,
    /** Seats judged DEGRADED on this scan: the scan could not see enough, so nothing is proposed on them. */
    val degradedSeats: Set<UUID>,
    val skuNames: Map<String, String>,
    /** The scan the rules run for: a "new since last scan" claim belongs to the scan that made it. */
    val thisScanJobId: UUID,
    val today: LocalDate,
    /** [AgentProperties.suspensionsEnabled]: off, no suspension is proposed by the rules or by the admin. */
    val suspensionsEnabled: Boolean,
    /** What this scan measured of the pooled storage, for the sentence a release adds ([StorageCheck]). Never a reason to withhold one. */
    val domainStorage: DomainStorage? = null,
    /**
     * Every REVIEW key the tenant has had in any state in the last [ProposalRules.REVIEW_MEMORY_DAYS] days, with the findings its
     * rows rested on: a review raised once per finding is not raised again on that finding, and is on a new one (spec §4.1).
     */
    val raisedReviews: Map<String, Set<UUID>> = emptyMap(),
    /** Null (the default, and every context but the scan hook's): no Archived User review is raised. */
    val archivedUser: ArchivedUserFacts? = null,
    /**
     * Ruling 273: the add-on products this scan READ ([com.licencereclaim.persistence.AddOnScanRecord.readProducts]). Only the
     * scan hook's context supplies it; null raises no add-on release, as [archivedUser] null raises no Archived User review.
     */
    val addOnProductsRead: Set<String>? = null,
    /**
     * Ruling 482: this scan's look at the mail DNS, which a mail DNS review is worded from. Only the scan hook's context supplies
     * it; null words the review from the finding alone.
     */
    val mailDnsLook: MailDnsLook? = null,
    /** [com.licencereclaim.config.FeatureGates.securityReads] for the tenant: off, no settings or group-role review is raised (ruling 389). */
    val securityReads: Boolean = false,
    /** [com.licencereclaim.config.FeatureGates.driveSharing] for the tenant: off, no Drive review is raised or rewritten (ruling 676). */
    val driveSharing: Boolean = false,
    /** [com.licencereclaim.config.FeatureGates.mobileDevices] for the tenant: off, no device review is raised or rewritten (ruling 1001). */
    val mobileDevices: Boolean = false,
    /** [com.licencereclaim.config.FeatureGates.groupsAudit] for the tenant: off, no groups review is raised or rewritten (ruling 950). */
    val groupsAudit: Boolean = false,
    /**
     * Fix wave N-7 (ruling 990): the groups kinds this scan could not read at all (refused, failed, not granted). Only the scan hook's
     * context supplies it; their open reviews say so.
     */
    val groupsNotRechecked: Set<FindingKind> = emptySet(),
    /** Seat addresses, for the one review that names its owner's address so the admin can filter the Drive log by it (spec §6.2). */
    val seatEmails: Map<UUID, String> = emptyMap(),
    /**
     * Final review 5 (ruling 751): whether this scan's Drive read checked each seat again. Only the scan hook's context supplies it;
     * null says "not checked again" of every open Drive finding this scan did not see.
     */
    val driveRecheck: DriveRecheck? = null,
)

/** This scan's Drive read: [readUnavailable] when it cannot resolve the finding for anyone; [unknownSeats] it does not cover. */
data class DriveRecheck(val readUnavailable: Boolean, val unknownSeats: Set<UUID>) {
    fun rechecked(seat: UUID): Boolean = !readUnavailable && seat !in unknownSeats
}

/** Pure (spec §4.2). Code decides what is proposed; the model never does. */
object ProposalRules {
    const val EXPIRES_AFTER_DAYS = 14L
    const val DECLINE_COOLDOWN_DAYS = 90L
    /** How far back [ProposalContext.raisedReviews] reaches (spec 2026-11-19 admin log §4.1). */
    const val REVIEW_MEMORY_DAYS = 365L
    const val CONSOLE_2SV = "https://admin.google.com/ac/security/2sv"
    const val CONSOLE_ROLES = "https://admin.google.com/ac/roles"
    const val CONSOLE_USERS = "https://admin.google.com/ac/users"
    /** Mobile devices spec §5 (ruling 1024): the console's mobile device list; live check 4 confirms the path. */
    const val CONSOLE_DEVICES = "https://admin.google.com/ac/devices/list?category=mobile"
    /** Drive sharing spec §6.2 (ruling 674): the console home, until live check 10 confirms the Drive log's own path. */
    const val CONSOLE_HOME = "https://admin.google.com/"
    /** Groups audit spec §4: the Admin console's list of groups, where each group's settings, members and owners are changed. */
    const val CONSOLE_GROUPS = "https://admin.google.com/ac/groups"
    /** Spec 2026-11-20 §3.3 (ruling 422): the fix is at the DNS host, so a mail DNS review links Google's guide for its first gap. */
    const val HELP_SPF = "https://knowledge.workspace.google.com/admin/security/set-up-spf"
    const val HELP_DMARC = "https://knowledge.workspace.google.com/admin/security/set-up-dmarc"
    const val HELP_MX = "https://knowledge.workspace.google.com/admin/domains/set-up-mx-records-for-google-workspace"

    /** Why a seat may not be proposed on ([seatBlocker]). */
    enum class Blocker { ADMIN_SEAT, CONNECTED_ADMIN, ACTIVE, DEGRADED, IGNORED, NOT_IDLE, ALREADY_SUSPENDED, SUSPENSIONS_OFF }

    /**
     * The one eligibility rule for releasing or suspending [seat], shared by the rules and by a
     * proposal the admin makes in the app; null when the seat may be proposed on. Never an admin
     * seat, the connected admin, a seat active or judged DEGRADED on this scan; and only a seat with
     * an open HIGH-confidence idle finding: DORMANT_SEAT for a suspension, DORMANT_SEAT or
     * SUSPENDED_STILL_LICENSED for a release. A suspended seat is not suspended again.
     *
     * [adminCreated] drops what the admin's own request overrides: their ignore lists and a finding
     * they snoozed or ignored. (The decline cool-down is the caller's: the rules check the key.)
     */
    fun seatBlocker(seat: UUID, kind: ProposalKind, c: ProposalContext, adminCreated: Boolean = false): Blocker? {
        require(kind == ProposalKind.RELEASE_LICENCE || kind == ProposalKind.SUSPEND_USER) { "only releases and suspensions are judged per seat" }
        if (kind == ProposalKind.SUSPEND_USER && !c.suspensionsEnabled) return Blocker.SUSPENSIONS_OFF
        writeBlocker(seat, c)?.let { return it }
        if (!adminCreated && seat in c.ignoredSeats) return Blocker.IGNORED
        if (idleFindings(seat, kind, c, adminCreated).isEmpty()) return Blocker.NOT_IDLE
        if (kind == ProposalKind.SUSPEND_USER && seat in c.suspendedSeats) return Blocker.ALREADY_SUSPENDED
        return null
    }

    /**
     * The part of [seatBlocker] no request of the admin overrides, and that a later scan can change: it is judged when a
     * proposal is made, again by every scan (which withdraws what no longer passes) and again at the moment of acting
     * ([ActionExecutor]), so a seat made an admin, or that a scan could not judge, after the approval is never written to.
     */
    fun writeBlocker(seat: UUID, c: ProposalContext): Blocker? = when {
        seat in c.adminSeats -> Blocker.ADMIN_SEAT
        seat == c.connectedAdminSeat -> Blocker.CONNECTED_ADMIN
        seat in c.activeSeats -> Blocker.ACTIVE
        seat in c.degradedSeats -> Blocker.DEGRADED
        else -> null
    }

    /** The seat's open HIGH-confidence findings that make it idle for [kind]. */
    fun idleFindings(seat: UUID, kind: ProposalKind, c: ProposalContext, adminCreated: Boolean = false): List<Finding> {
        val kinds = if (kind == ProposalKind.SUSPEND_USER) setOf(FindingKind.DORMANT_SEAT) else FindingKind.IDLE_KINDS
        return c.findings.filter {
            it.subjectId == seat && it.open && it.kind in kinds && it.confidence == Confidence.HIGH &&
                (adminCreated || (it.adminState == AdminState.OPEN && it.kind !in c.ignoredKinds))
        }
    }

    fun propose(c: ProposalContext): List<ProposalCandidate> {
        val out = mutableListOf<ProposalCandidate>()
        val open = c.findings.filter { it.open && it.adminState == AdminState.OPEN && it.kind !in c.ignoredKinds }
        fun fresh(cand: ProposalCandidate) = cand.key !in c.openProposalKeys && cand.key !in c.recentlyDeclinedKeys && out.none { it.key == cand.key }

        val idle = open.filter { it.kind == FindingKind.DORMANT_SEAT || it.kind == FindingKind.SUSPENDED_STILL_LICENSED }.filter { f ->
            val seat = f.subjectId
            seat != null && f in idleFindings(seat, ProposalKind.RELEASE_LICENCE, c) && seatBlocker(seat, ProposalKind.RELEASE_LICENCE, c) == null
        }
        // What the pool is judged against: every release of the edition open or about to be made, each once ([StorageCheck]).
        val candidateKeys = idle.filter { it.currency != null }.flatMap { f -> releasableLines(f).map { ProposalKey.of(ProposalKind.RELEASE_LICENCE, f.subjectId, it.skuId) } }
        val releases = StorageCheck.releasesBySku(c.openProposalKeys + (candidateKeys - c.recentlyDeclinedKeys))

        for (f in idle) {
            val seat = f.subjectId!!
            val currency = f.currency
            if (currency != null) for (line in releasableLines(f)) {
                val cand = ProposalCandidate(
                    ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, line.skuId, listOf(f.id),
                    line.monthlyMinor, currency, line.provenance, realisable(c, line.monthlyMinor),
                    ProposalText.release(f, line.skuId, c.skuNames[line.skuId] ?: line.skuId, line.monthlyMinor, currency, c, releases[line.skuId] ?: 1),
                )
                if (fresh(cand)) out += cand
            }
            if (f.kind == FindingKind.DORMANT_SEAT && seatBlocker(seat, ProposalKind.SUSPEND_USER, c) == null) {
                val cand = ProposalCandidate(ProposalKind.SUSPEND_USER, SubjectType.SEAT, seat, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.suspend(f))
                if (fresh(cand)) out += cand
            }
        }

        val no2sv = open.filter { it.kind == FindingKind.NO_2SV && it.details["enforced"] == false }
        if (no2sv.isNotEmpty()) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.DOMAIN, null, null, no2sv.map { it.id }, null, null, null, Realisable.NONE,
                ProposalText.twoSv(no2sv.size), CONSOLE_2SV, FindingKind.NO_2SV)
            if (fresh(cand)) out += cand
        }
        // Only a role the previous scan could see was not there ([FindingProducers]): never on a first scan, nor after a blind one.
        // And only on the scan that found it: a finding kept open by a later scan keeps its old flag,
        // which must not raise the review again once it was done or expired.
        for (f in open.filter { it.kind == FindingKind.ADMIN_ROLE && it.firstScanJobId == c.thisScanJobId && it.details["newSinceLastScan"] == true }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.newAdmin(ProposalText.detailDate(f, "grantedOn"), ProposalText.roleNames(f)), CONSOLE_ROLES, FindingKind.ADMIN_ROLE)
            if (fresh(cand)) out += cand
        }
        for (f in open.filter { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE,
                ProposalText.forwarding(f.details["destinationDomain"]?.toString() ?: "an outside domain"), CONSOLE_USERS, FindingKind.MAIL_FORWARDED_OUTSIDE)
            if (fresh(cand)) out += cand
        }
        for (f in open.filter { it.kind == FindingKind.USER_GONE }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.userGone(f), CONSOLE_USERS, FindingKind.USER_GONE)
            if (fresh(cand)) out += cand
        }
        // Once per finding, on the scan that found it: a review marked done or expired is not raised again while the same finding stays open.
        for (f in open.filter { it.kind == FindingKind.SOLE_SUPER_ADMIN && it.firstScanJobId == c.thisScanJobId }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.DOMAIN, null, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.soleSuperAdmin(), CONSOLE_ROLES, FindingKind.SOLE_SUPER_ADMIN)
            if (fresh(cand)) out += cand
        }
        for (f in open.filter { it.kind == FindingKind.SUPER_ADMIN_NOT_SIGNING_IN && it.firstScanJobId == c.thisScanJobId }) {
            val since = (f.details["lastSignInOn"] as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: continue
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE, ProposalText.superAdminNotSigningIn(since), CONSOLE_ROLES, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)
            if (fresh(cand)) out += cand
        }
        // Spec 2026-11-19 §3 (rulings 178 to 180): an add-on on an idle, suspended or archived seat. A releasable one is
        // released like a licence, only when it has a figure; one that may hold data or a number is a review, raised once,
        // on the scan that found it. Inventory products are never proposed on. Never on a seat [writeBlocker] rules out
        // (an admin, the connected admin, active or judged DEGRADED on this scan: ruling 186).
        for (f in open.filter { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }) {
            val seat = f.subjectId ?: continue
            val sku = f.skuId ?: continue
            val productId = f.details["productId"] as? String ?: continue
            if (f.confidence != Confidence.HIGH || seat in c.ignoredSeats || writeBlocker(seat, c) != null) continue
            val skuName = c.skuNames[sku] ?: (f.details["skuName"] as? String) ?: sku
            when (AddOnProducts.treatment(productId, sku)) {
                AddOnTreatment.RELEASABLE -> {
                    // Ruling 273: a release rests on a licence this scan saw; an unread or not readable product saw nothing.
                    if (productId !in c.addOnProductsRead.orEmpty()) continue
                    val minor = f.monthlyMinor ?: continue
                    val currency = f.currency ?: continue
                    // Ruling 194: an add-on is its own subscription, whose plan the app does not know; never the Workspace plan's.
                    val cand = ProposalCandidate(
                        ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, sku, listOf(f.id), minor, currency, f.provenance, addOnRealisable(minor),
                        ProposalText.addOnRelease(f.details["holder"] as? String, f.details["daysInactive"]?.toString(), skuName, minor, currency),
                    )
                    if (fresh(cand)) out += cand
                }
                AddOnTreatment.REVIEW -> if (f.firstScanJobId == c.thisScanJobId) {
                    val cand = ProposalCandidate(
                        ProposalKind.REVIEW, SubjectType.SEAT, seat, sku, listOf(f.id), null, null, null, Realisable.NONE,
                        ProposalText.addOnReview(productId, skuName), CONSOLE_USERS, FindingKind.ADDON_ON_IDLE_SEAT,
                    )
                    if (fresh(cand)) out += cand
                }
                AddOnTreatment.INVENTORY -> Unit
            }
        }
        // Spec 2026-11-20 §1.3, §2.2, §3.3: reviews, once per finding. On an admin seat too: the account's owner acts, Radar writes nothing.
        for (f in open.filter { it.kind == FindingKind.ADMIN_NO_PASSKEY && it.subjectId != null }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE,
                ProposalText.adminNoPasskey(ProposalText.detailDate(f, "phoneCodeOn")), CONSOLE_USERS, FindingKind.ADMIN_NO_PASSKEY)
            if (!raised(cand, c) && fresh(cand)) out += cand
        }
        for (f in open.filter { it.kind == FindingKind.SUPER_ADMIN_NO_RECOVERY && it.subjectId != null }) {
            val cand = ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, f.subjectId, null, listOf(f.id), null, null, null, Realisable.NONE,
                ProposalText.superAdminNoRecovery(), CONSOLE_USERS, FindingKind.SUPER_ADMIN_NO_RECOVERY)
            if (!raised(cand, c) && fresh(cand)) out += cand
        }
        val openIds = open.map { it.id }.toSet()
        for (cand in mailDnsReviews(c)) if (cand.findingIds.single() in openIds && !raised(cand, c) && fresh(cand)) out += cand
        // Spec 2026-11-19 (admin log) §4.1: Archived User as the alternative to releasing a suspended seat's licence, once per finding (ruling 227).
        for (cand in archiveReviews(c)) if (!raised(cand, c) && fresh(cand)) out += cand
        // Settings audit spec §1.5, §2: one review per settings finding, once per finding (as the Archived User review).
        for (cand in settingsReviews(c)) if (!raised(cand, c) && fresh(cand)) out += cand
        // Drive sharing spec §6.2 (ruling 672): once per finding; a later public file while it is open updates the text only.
        for (cand in driveReviews(c)) if (!raised(cand, c) && fresh(cand)) out += cand
        // Mobile devices spec §5 (ruling 1015): once per finding; a later scan rewrites the text only.
        for (cand in deviceReviews(c)) if (!raised(cand, c) && fresh(cand)) out += cand
        for (cand in groupsReviews(c)) if (!raised(cand, c) && fresh(cand)) out += cand
        return out
    }

    /**
     * Mobile devices spec §5 (rulings 1012, 1013, 1015): a SEAT REVIEW for each open, OPEN device finding, no figure, no action
     * (Radar never wipes, blocks or approves a device), linking [CONSOLE_DEVICES]. Only with the device read on for the tenant and
     * for a seat whose address is known (the text names it so the admin can find the device). Ignores
     * [ProposalContext.raisedReviews]: the scan hook also rewrites the open ones' text from this list.
     */
    fun deviceReviews(c: ProposalContext): List<ProposalCandidate> {
        if (!c.mobileDevices) return emptyList()
        return c.findings.filter { it.open && it.adminState == AdminState.OPEN && it.kind in FindingKind.DEVICE_KINDS && it.kind !in c.ignoredKinds }
            .sortedWith(compareBy({ it.kind }, { it.subjectId }))
            .mapNotNull { f ->
                val seat = f.subjectId ?: return@mapNotNull null
                val d = DeviceFindingDetails.of(f) ?: return@mapNotNull null
                val address = c.seatEmails[seat] ?: return@mapNotNull null
                val text = if (f.kind == FindingKind.DEVICE_ON_LEAVER) ProposalText.deviceOnLeaver(d, address) else ProposalText.deviceCompromised(d, address)
                ProposalCandidate(
                    ProposalKind.REVIEW, SubjectType.SEAT, seat, null, listOf(f.id), null, null, null, Realisable.NONE,
                    text, CONSOLE_DEVICES, f.kind,
                )
            }
    }

    /**
     * Drive sharing spec §6.2: a SEAT REVIEW for each open, OPEN `DRIVE_FILES_PUBLIC` finding, no figure, no action (Radar never
     * changes sharing), linking [CONSOLE_HOME]. Only with Drive sharing on for the tenant, and only for a seat whose address is
     * known (the text tells the admin to filter the log by it). Ignores [ProposalContext.raisedReviews]: the scan hook also
     * rewrites the open ones' text from this list, so the counts and dates are this scan's.
     */
    fun driveReviews(c: ProposalContext): List<ProposalCandidate> {
        if (!c.driveSharing) return emptyList()
        val settingsOpen = c.securityReads && c.findings.any { it.open && it.kind == FindingKind.SETTING_DRIVE_PUBLIC_LINKS }
        return c.findings.filter { it.open && it.adminState == AdminState.OPEN && it.kind == FindingKind.DRIVE_FILES_PUBLIC && it.kind !in c.ignoredKinds }
            .sortedBy { it.subjectId }
            .mapNotNull { f ->
                val seat = f.subjectId ?: return@mapNotNull null
                val d = DriveFindingDetails.of(f) ?: return@mapNotNull null
                val address = c.seatEmails[seat] ?: return@mapNotNull null
                ProposalCandidate(
                    ProposalKind.REVIEW, SubjectType.SEAT, seat, null, listOf(f.id), null, null, null, Realisable.NONE,
                    // Batch B review 1 (ruling 723): a finding this scan did not see again says so, when the Drive read itself could
                    // not check the seat again (final review 5, ruling 751); without [ProposalContext.driveRecheck], whenever not seen.
                    ProposalText.drivePublic(d, address, d.sharedDrive, settingsOpen,
                        notSeenAgain = f.lastScanJobId != c.thisScanJobId && c.driveRecheck?.rechecked(seat) != true),
                    CONSOLE_HOME, FindingKind.DRIVE_FILES_PUBLIC,
                )
            }
    }

    /**
     * Groups audit spec §4 (ruling 965): a DOMAIN REVIEW for each open, OPEN groups finding, no figure, no action (Radar never
     * changes a group), linking the Admin console's Groups page. Only with the groups audit on for the tenant. The scan hook also
     * rewrites the open ones' text from this list, so the groups named are this scan's.
     */
    fun groupsReviews(c: ProposalContext): List<ProposalCandidate> {
        if (!c.groupsAudit) return emptyList()
        return c.findings.filter { it.open && it.adminState == AdminState.OPEN && it.kind in FindingKind.GROUPS_KINDS && it.kind !in c.ignoredKinds }
            .sortedBy { it.kind }
            .map { f ->
                val text = ProposalText.groups(f, unchecked = f.kind in c.groupsNotRechecked)
                ProposalCandidate(ProposalKind.REVIEW, SubjectType.DOMAIN, null, null, listOf(f.id), null, null, null, Realisable.NONE, text, CONSOLE_GROUPS, f.kind)
            }
    }

    /**
     * Settings audit spec §1.5, §2 (rulings 387, 393): a DOMAIN REVIEW for each open, OPEN settings finding, no figure, with its
     * Admin console link. Only with the security reads on for the tenant. Ignores [ProposalContext.raisedReviews]: the scan hook
     * also rewrites the open ones' text from this list, so the units named are this scan's.
     */
    fun settingsReviews(c: ProposalContext): List<ProposalCandidate> {
        if (!c.securityReads) return emptyList()
        return c.findings.filter { it.open && it.adminState == AdminState.OPEN && it.kind in FindingKind.SETTINGS_KINDS && it.kind !in c.ignoredKinds }
            .sortedBy { it.kind }
            .mapNotNull { f ->
                val text = ProposalText.settings(f) ?: return@mapNotNull null
                val url = FindingKind.SETTING_CHECKS[f.kind]?.let { PolicySettings.check(it).consoleUrl } ?: CONSOLE_ROLES
                ProposalCandidate(ProposalKind.REVIEW, SubjectType.DOMAIN, null, null, listOf(f.id), null, null, null, Realisable.NONE, text, url, f.kind)
            }
    }

    /**
     * Spec §4.1: for each open, HIGH, OPEN `SUSPENDED_STILL_LICENSED` finding on a seat [writeBlocker] allows, not ignored and not
     * already on an Archived User licence, holding an edition Google has an Archived User SKU for. Ignores [ProposalContext.raisedReviews]:
     * the scan hook also rewrites the open ones' text from this list (ruling 226), so a price entered later shows up.
     */
    fun archiveReviews(c: ProposalContext): List<ProposalCandidate> {
        val au = c.archivedUser ?: return emptyList()
        return c.findings.filter {
            it.open && it.adminState == AdminState.OPEN && it.kind == FindingKind.SUSPENDED_STILL_LICENSED && it.kind !in c.ignoredKinds && it.confidence == Confidence.HIGH
        }.mapNotNull { f ->
            val seat = f.subjectId ?: return@mapNotNull null
            if (seat in c.ignoredSeats || writeBlocker(seat, c) != null || seat in au.holders) return@mapNotNull null
            val line = allLines(f).filter { it.skuId in AddOnProducts.ARCHIVED_USER_SKU_FOR }.minByOrNull { it.skuId } ?: return@mapNotNull null
            val auSku = AddOnProducts.ARCHIVED_USER_SKU_FOR.getValue(line.skuId)
            // A seat figure in another currency than the admin's Archived User price is no figure to compare with.
            val seatMinor = line.monthlyMinor?.takeIf { f.currency == null || f.currency == au.currency }
            ProposalCandidate(
                ProposalKind.REVIEW, SubjectType.SEAT, seat, null, listOf(f.id), null, null, null, Realisable.NONE,
                ProposalText.archiveInstead(
                    c.skuNames[line.skuId] ?: line.skuId, AddOnProducts.ARCHIVED_USER_SKU_NAMES[auSku] ?: auSku, seatMinor,
                    line.provenance == PriceProvenance.LIST_PRICE_ESTIMATE, au.declaredMinor[auSku], au.currency, au.archivedSeats,
                ),
                CONSOLE_USERS, FindingKind.SUSPENDED_STILL_LICENSED,
            )
        }
    }

    /**
     * Ruling 482: the review of every open `MAIL_DNS_GAP` finding, worded from the finding and this scan's look
     * ([ProposalContext.mailDnsLook], [MailDnsReview.text]). Ignores [ProposalContext.raisedReviews] and the admin's state: the scan
     * hook also rewrites the open ones' words and link from this list (the ruling-226 pattern), so an open review never keeps
     * stating a gap the latest look did not see.
     */
    fun mailDnsReviews(c: ProposalContext): List<ProposalCandidate> =
        c.findings.filter { it.open && it.kind == FindingKind.MAIL_DNS_GAP }.mapNotNull { f ->
            val (text, url) = MailDnsReview.text(f, c.mailDnsLook, c.today) ?: return@mapNotNull null
            ProposalCandidate(ProposalKind.REVIEW, SubjectType.DOMAIN, null, null, listOf(f.id), null, null, null, Realisable.NONE, text, url, FindingKind.MAIL_DNS_GAP)
        }

    /** Google's guide for the record a gap is in (spec §3.3). */
    fun helpUrl(gap: MailDnsGap): String = when (gap) {
        MailDnsGap.MX_NONE -> HELP_MX
        MailDnsGap.SPF_NONE, MailDnsGap.SPF_MULTIPLE, MailDnsGap.SPF_PASS_ALL -> HELP_SPF
        MailDnsGap.DMARC_NONE, MailDnsGap.DMARC_MULTIPLE, MailDnsGap.DMARC_INVALID -> HELP_DMARC
    }

    /** The one key of a seat's Archived User review (ruling 227). */
    fun archiveReviewKey(seat: UUID): String = ProposalKey.of(ProposalKind.REVIEW, seat, null, FindingKind.SUSPENDED_STILL_LICENSED)

    /** Spec §4.1: raised once per finding: an earlier row of the same key rested on one of the candidate's findings. */
    private fun raised(cand: ProposalCandidate, c: ProposalContext): Boolean =
        c.raisedReviews[cand.key]?.let { earlier -> cand.findingIds.any { it in earlier } } ?: false

    private class Line(val skuId: String, val monthlyMinor: Long?, val provenance: PriceProvenance?)

    /** Every licence line of the finding, priced or not: the one reader of `details["lines"]`. */
    private fun allLines(f: Finding): List<Line> =
        (f.details["lines"] as? List<*>).orEmpty().mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            val sku = m["skuId"] as? String ?: return@mapNotNull null
            val prov = (m["provenance"] as? String)?.let { name -> PriceProvenance.entries.firstOrNull { it.name == name } }
            Line(sku, (m["monthlyMinor"] as? Number)?.toLong(), prov)
        }

    private class PricedLine(val skuId: String, val monthlyMinor: Long, val provenance: PriceProvenance?)

    /** The seat's licence lines that carry a figure; a line without one is listed, never proposed. */
    private fun releasableLines(f: Finding): List<PricedLine> =
        allLines(f).mapNotNull { l -> l.monthlyMinor?.let { PricedLine(l.skuId, it, l.provenance) } }

    private fun realisable(c: ProposalContext, minor: Long?): Realisable = realisable(c.planType, minor)

    /**
     * When releasing an add-on worth [minor] a month saves it (ruling 194): an add-on is billed as its own subscription,
     * with its own plan and renewal, which no API tells us and the admin declared only for Workspace. Unknown, whatever
     * the tenant's plan.
     */
    fun addOnRealisable(minor: Long?): Realisable = if (minor == null) Realisable.NONE else Realisable.UNKNOWN_PLAN

    /** When a release of a licence worth [minor] a month saves it, on [planType]. */
    fun realisable(planType: PlanType, minor: Long?): Realisable = when {
        minor == null -> Realisable.NONE
        planType == PlanType.FLEXIBLE -> Realisable.NOW
        planType == PlanType.ANNUAL_COMMITMENT -> Realisable.AT_RENEWAL
        else -> Realisable.UNKNOWN_PLAN
    }
}

/** The template sentences (spec §2.2: never the model's). Pronoun-free; names no person. */
object ProposalText {
    /** Google's own name for the option under Billing, so in Google's spelling: an annual plan only shrinks through it. */
    const val REDUCE_AT_RENEWAL = "\"Auto-renew my contract with fewer licenses\""

    /** Spec 2026-11-19 §2, verbatim. Built from a finding's flags (ruling 173). */
    const val NEVER_SIGNED_IN = "Nobody has ever signed in to this account (Google: first sign-in never completed)."
    const val NEVER_SIGNED_IN_NO_PASSWORD = "Nobody has ever signed in to this account (Google: first sign-in never completed), and its first password was never set."

    /** The never-signed-in sentence for a release resting on [idle], or null when none of them carries the fact. */
    fun neverSignedIn(idle: List<Finding>): String? {
        val f = idle.firstOrNull { it.details["neverSignedIn"] == true } ?: return null
        return if (f.details["firstPasswordNeverSet"] == true) NEVER_SIGNED_IN_NO_PASSWORD else NEVER_SIGNED_IN
    }

    /** How long Google lets an admin restore a deleted user. */
    internal const val RESTORE_DAYS = 20L

    fun release(f: Finding, skuId: String, skuName: String, minor: Long, currency: Currency, c: ProposalContext, releases: Int = 1): String =
        release(f.kind == FindingKind.SUSPENDED_STILL_LICENSED, f.details["daysInactive"]?.toString(), skuName, minor, currency, c.planType, c.renewalDate, StorageCheck.afterRelease(c.domainStorage, skuId, releases), heldMb(listOf(f)), neverSignedIn(listOf(f)))

    /**
     * The release sentence from its facts alone; [minor] null when the licence has no price, [tight] null when no storage
     * claim can be made, [heldMb] null when what the account holds is unknown. What it holds comes before the
     * pool, so that "It holds" follows the account and cannot read as the pool.
     */
    fun release(
        suspended: Boolean, days: String?, skuName: String, minor: Long?, currency: Currency, planType: PlanType, renewalDate: LocalDate?,
        tight: StorageCheck.Tight? = null, heldMb: Long? = null, signIn: String? = null,
    ): String {
        val why = when {
            suspended -> "This account is suspended and still holds ${article(skuName)} $skuName licence."
            days != null -> "No activity for ${plural(days)}. This seat holds ${article(skuName)} $skuName licence."
            else -> "No recorded activity. This seat holds ${article(skuName)} $skuName licence."
        }
        val effect = effect(minor, currency, planType, renewalDate)
        return listOfNotNull(why, signIn, effect, heldMb?.let(::held), tight?.let(StorageCheck::sentence)).joinToString(" ")
    }

    /** What releasing a licence worth [minor] a month does, on [planType]: one wording for every release. */
    private fun effect(minor: Long?, currency: Currency, planType: PlanType, renewalDate: LocalDate?): String = when {
        minor == null -> "No price is known for this licence, so no saving is shown. Enter what you pay in Settings to see one."
        planType == PlanType.FLEXIBLE -> "Releasing it saves ${MoneyText.grouped(minor)} $currency a month from the next billing cycle."
        planType == PlanType.ANNUAL_COMMITMENT -> {
            val when_ = renewalDate?.let { " on ${it.format(SavingsLabels.longDate)}" } ?: ""
            "Releasing it frees the seat for the next hire now. It lowers the bill only at renewal$when_, by up to ${MoneyText.grouped(minor)} $currency a month, " +
                "and only if you choose $REDUCE_AT_RENEWAL under Billing. Google renews for the user accounts you have that day, " +
                "so a released account that still exists may still count: check before renewal."
        }
        else -> "Releasing it saves ${MoneyText.grouped(minor)} $currency a month: from the next cycle if you're on the Flexible plan, at renewal on an annual plan${SavingsLabels.IF_FEWER}."
    }

    /** Spec 2026-11-19 (admin log) §4.3, verbatim: five sentences; the price is only ever the admin's own (§4.2). */
    fun archiveInstead(
        skuName: String, archivedSkuName: String, seatMinor: Long?, seatListPrice: Boolean, archivedMinor: Long?, currency: Currency, archivedSeats: Int?,
    ): String {
        fun m(minor: Long) = "${MoneyText.grouped(minor)} $currency"
        val keep = "If you need to keep this person's mail and files, archiving the account keeps them without ${article(skuName)} $skuName licence: " +
            "Google bills ${article(archivedSkuName)} $archivedSkuName licence instead, and frees the $skuName licence for reassignment within 24 hours."
        val price = when {
            archivedMinor != null && seatMinor != null && archivedMinor < seatMinor ->
                "With the price you entered, that is ${m(archivedMinor)} a month instead of ${m(seatMinor)}${if (seatListPrice) " (list price)" else ""}."
            archivedMinor != null && seatMinor != null ->
                "With the price you entered, ${m(archivedMinor)} a month, archiving does not cost less than this licence (${m(seatMinor)})."
            archivedMinor != null -> "You entered ${m(archivedMinor)} a month for it; no price is known for this licence to compare with."
            else -> "Google publishes no Archived User price. Enter what you pay for $archivedSkuName in Settings to compare."
        }
        // A listing with no assignment never proves there is no subscription, so this never says there is none.
        val subscription = if (archivedSeats != null && archivedSeats > 0) {
            "Your domain already has $archivedSeats ${if (archivedSeats == 1) "account" else "accounts"} on Archived User licences; check that one is free before archiving."
        } else {
            "You may need to buy an Archived User subscription first; the Admin console offers it when you archive."
        }
        val after = "An archived account cannot sign in, and add-on licences such as Vault or Voice stay on it until you remove them. " +
            "To bring it back later you need a free $skuName licence; without one, unarchiving fails."
        return listOf(keep, price, subscription, after, "What freeing the licence saves depends on your plan, as for a release.").joinToString(" ")
    }

    /** Spec 2026-11-19 §3, verbatim. */
    const val VAULT_REASON = "Vault may be what keeps this person's data under a retention rule or hold; check before removing it."
    /** Spec 2026-11-19 §3, verbatim. */
    const val VOICE_REASON = "Removing Voice releases the phone number; move the number first if it is still needed."
    /** Ruling 182: the spec gives Assured Controls no sentence. */
    const val ASSURED_CONTROLS_REASON = "Assured Controls may be part of a data-location or compliance commitment; check before removing it."

    /**
     * Spec 2026-11-19 §3: an add-on release. Why the account is idle, then the effect. The effect is conditional whatever
     * the Workspace plan (ruling 194): the add-on is its own subscription, on a plan and a renewal date the app does not know.
     */
    fun addOnRelease(holder: String?, days: String?, skuName: String, minor: Long?, currency: Currency): String {
        val why = when (holder) {
            "SUSPENDED" -> "This account is suspended and still holds ${article(skuName)} $skuName licence."
            "ARCHIVED" -> "This account is archived and still holds ${article(skuName)} $skuName licence."
            else -> (days?.let { "No activity for ${plural(it)}. " } ?: "No recorded activity. ") + "This seat holds ${article(skuName)} $skuName licence."
        }
        val effect = if (minor == null) effect(null, currency, PlanType.UNKNOWN, null)
        else "Releasing it saves ${MoneyText.grouped(minor)} $currency a month: from the next cycle if this add-on is billed flexibly, " +
            "at its own renewal on an annual term${SavingsLabels.IF_FEWER}."
        return "$why $effect"
    }

    /** Spec 2026-11-19 §3: a review of an add-on that may hold data or a number. Names nobody. */
    fun addOnReview(productId: String, skuName: String): String {
        val reason = when (productId) {
            AddOnProducts.VAULT -> VAULT_REASON
            AddOnProducts.VOICE -> VOICE_REASON
            AddOnProducts.ASSURED_CONTROLS -> ASSURED_CONTROLS_REASON
            else -> "Check whether it is still needed."
        }
        return "This account is not in use and still holds ${article(skuName)} $skuName licence. $reason"
    }

    /** What the suspended account behind a release holds: a known figure from its own finding, else null. A figure that cannot be one is unknown. */
    fun heldMb(idle: List<Finding>): Long? =
        (idle.firstOrNull { it.kind == FindingKind.SUSPENDED_STILL_LICENSED }?.details?.get("usedMb") as? Number)?.toLong()?.takeIf { it >= 0 }

    /** Under 1 GB there is no "about S GB" worth saying, and "about 0 GB" would read as empty: it says less than 1 GB, a known zero included. */
    private fun held(usedMb: Long): String {
        val size = if (usedMb < StorageCheck.MB_PER_GB) "less than 1 GB" else "about ${StorageCheck.wholeGb(usedMb)} GB"
        return "It holds $size. Before deleting the account, transfer its Drive files: Google lets you restore a deleted user for $RESTORE_DAYS days."
    }

    private fun plural(days: String) = if (days == "1") "1 day" else "$days days"

    /**
     * The indefinite article before a licence name (E2E D2): "an" before a name that starts with a vowel letter, so "an AppSheet
     * Enterprise Standard licence" and "a Business Standard licence". By the letter, not the sound: every SKU name Google
     * publishes today reads right by it (none starts with a "u" or "o" sounded otherwise).
     */
    fun article(name: String): String = if (name.trimStart().firstOrNull()?.lowercaseChar() in VOWELS) "an" else "a"

    private val VOWELS = setOf('a', 'e', 'i', 'o', 'u')

    fun suspend(f: Finding): String = suspend(f.details["daysInactive"]?.toString())

    fun suspend(days: String?): String {
        return (days?.let { "No activity for ${plural(it)}. " } ?: "No recorded activity. ") +
            "Suspending the account is the safe first step: nothing is deleted, sign-in is blocked, and the licence stays until you release it."
    }

    fun twoSv(count: Int) =
        "$count ${if (count == 1) "account has" else "accounts have"} no 2-step verification, and it is not enforced for the domain. Enforcement is set in the Admin console."

    /** Spec §2.5: dated when the log shows the grant; settings audit spec §2: with its role names when the roles were read. */
    fun newAdmin(grantedOn: LocalDate? = null, roleNames: List<String> = emptyList()): String {
        val given = if (grantedOn == null) "This account was given an admin role since the last scan."
        else "This account was given an admin role on ${grantedOn.format(SavingsLabels.longDate)} (Google's admin log)."
        val roles = if (roleNames.isEmpty()) "" else " ${if (roleNames.size == 1) "Its admin role" else "Its admin roles"}: ${roleNames.joinToString("; ")}."
        return "$given$roles Check that it is intended."
    }

    /** The role names an ADMIN_ROLE finding recorded (settings audit spec §2); none when the roles were not read. */
    fun roleNames(f: Finding): List<String> = (f.details["roleNames"] as? List<*>).orEmpty().filterIsInstance<String>()

    /** One unit a settings finding names, as stored in its details. */
    class Unit(val path: String, val activeUsers: Int, val viaException: Boolean)

    fun units(f: Finding): List<Unit> = (f.details["orgUnits"] as? List<*>).orEmpty().mapNotNull { raw ->
        val m = raw as? Map<*, *> ?: return@mapNotNull null
        val path = m["path"] as? String ?: return@mapNotNull null
        Unit(path, (m["activeUsers"] as? Number)?.toInt() ?: 0, m["viaException"] == true)
    }

    /** Spec §1.5: the clause after a unit risky only through an exception. */
    const val VIA_EXCEPTION = " (for some people there, through a group or licence rule)"

    /** Ruling 531: the root unit's path "/" reads as a place. */
    const val ROOT_UNIT = "the top-level organisational unit"

    /** Spec §1.5: `{ous}`, up to three paths, then "and {k} more" (k counting every unit not named, those past the stored 20 too). */
    fun ous(units: List<Unit>, more: Int = 0): String {
        val named = units.take(3).map { u -> (if (u.path == "/") ROOT_UNIT else u.path) + if (u.viaException) VIA_EXCEPTION else "" }
        val rest = units.size - named.size + more
        return when {
            rest > 0 -> named.joinToString(", ") + " and $rest more"
            named.size <= 1 -> named.joinToString("")
            else -> named.dropLast(1).joinToString(", ") + " and " + named.last()
        }
    }

    /** The REVIEW text of a settings finding (spec §1.5, §2, verbatim but for rulings 529, 532); null when its details name nothing. */
    fun settings(f: Finding): String? {
        if (f.kind == FindingKind.ADMIN_ROLE_VIA_GROUP) {
            val n = (f.details["groups"] as? Number)?.toInt()?.takeIf { it > 0 } ?: return null
            return adminRoleViaGroup(n, roleNames(f))
        }
        val units = units(f).ifEmpty { return null }
        val more = (f.details["moreUnits"] as? Number)?.toInt() ?: 0
        return when (f.kind) {
            FindingKind.SETTING_2SV_NOT_ENFORCED ->
                settings2Sv((f.details["people"] as? Number)?.toInt() ?: 0, (f.details["notEnrolled"] as? Number)?.toInt(), ous(units, more))
            FindingKind.SETTING_FORWARDING_OUTSIDE -> settingsForwarding(ous(units, more))
            FindingKind.SETTING_MAIL_APPS_UNUSED -> {
                val protocols = (f.details["orgUnits"] as? List<*>).orEmpty().mapNotNull { raw ->
                    val m = raw as? Map<*, *> ?: return@mapNotNull null
                    (m["path"] as? String)?.let { it to (m["protocols"] as? List<*>).orEmpty().filterIsInstance<String>() }
                }.toMap()
                val byProtocol = listOf("IMAP", "POP").associateWith { p -> units.filter { p in protocols[it.path].orEmpty() } }.filterValues { it.isNotEmpty() }
                settingsMailApps(byProtocol.mapValues { ous(it.value) }, (f.details["days"] as? Number)?.toInt() ?: return null, more)
            }
            FindingKind.SETTING_DRIVE_PUBLIC_LINKS -> settingsDrive(ous(units, more))
            FindingKind.SETTING_MARKETPLACE_ANY_APP -> settingsMarketplace(ous(units, more))
            else -> null
        }
    }

    /**
     * Spec §1.5 verbatim. Ruling 529: [people] counts the active seats of the units that do not enforce it themselves; when
     * every unit is named only through an exception, "some people". The account report's sentence only when it was read and
     * names someone.
     */
    fun settings2Sv(people: Int, notEnrolled: Int?, ous: String): String {
        val who = if (people == 0) "some people" else "$people ${if (people == 1) "person" else "people"}"
        val report = notEnrolled?.takeIf { it > 0 && people > 0 }?.let { " $it of them have not turned it on (Google's account report)." } ?: ""
        return "2-step verification is not enforced for $who in $ous.$report Enforcing it makes every account there use a second step to sign in."
    }

    fun settingsForwarding(ous: String) =
        "People in $ous can forward their mail automatically to any address outside your domain. " +
            "Limiting forwarding to your own domain keeps a leaver's or a hijacked account's mail from flowing out unseen."

    /** Spec §1.5, one sentence per protocol (ruling 532), then the closing sentence once. [more]: units past the stored 20. */
    fun settingsMailApps(ousByProtocol: Map<String, String>, days: Int, more: Int = 0): String {
        val each = ousByProtocol.map { (protocol, ous) -> "$protocol is on in $ous, but nobody there used a mail app with it in the last $days days." }
        val beyond = if (more > 0) " The same holds in $more more ${if (more == 1) "unit" else "units"}." else ""
        val close = if (ousByProtocol.size > 1) "Turning each off removes a way to reach those mailboxes that nobody uses."
        else "Turning it off removes a way to reach those mailboxes that nobody uses."
        return each.joinToString(" ") + beyond + " " + close
    }

    fun settingsDrive(ous: String) =
        "Files in $ous can be shared with anyone who has the link, including people outside your domain. " +
            "If that is not intended, limit sharing in the Admin console."

    fun settingsMarketplace(ous: String) =
        "People in $ous can install any Google Workspace Marketplace app. Allowing only the apps you list keeps unknown apps from reaching your domain's data."

    /** Groups audit spec §4.2: a groups review's text, from the finding's names and counts. Plain, short, no jargon. */
    /** [unchecked]: this scan could not read the kind's part at all (ruling 990); the details' own "not checked again" is then the last scan's, so it is left out. */
    fun groups(f: Finding, unchecked: Boolean = false): String {
        val named = (f.details["groups"] as? List<*>).orEmpty().filterIsInstance<String>()
        val count = (f.details["count"] as? Number)?.toInt() ?: named.size
        val more = (f.details["moreGroups"] as? Number)?.toInt() ?: (count - named.size).coerceAtLeast(0)
        val atLeast = f.details["atLeast"] == true
        val list = groupList(named, more)
        val n = (if (atLeast) "At least " else "") + (if (count == 1) "1 group" else "$count groups")
        fun verb(one: String, many: String) = if (count == 1) one else many
        return when (f.kind) {
            FindingKind.GROUP_OPEN_TO_INTERNET ->
                "$n ${verb("lets", "let")} anyone on the internet join or read the conversations: $list. Check each group's settings."
            FindingKind.GROUP_OUTSIDE_MEMBERS -> {
                val people = (f.details["outsideMembers"] as? Number)?.toInt() ?: 0
                val domains = (f.details["domains"] as? List<*>).orEmpty().filterIsInstance<String>()
                val from = if (domains.isEmpty()) "" else " (from ${domains.joinToString(", ")})"
                // Ruling 978: a finding that only carries groups this scan did not read again has no count of its own; none is said.
                // Re-review R-3 (ruling 996): with groups carried, the count is of the groups read this scan, and says so.
                val mixed = ((f.details["notRechecked"] as? Number)?.toInt() ?: 0) > 0
                val scope = if (mixed) "in the groups Radar read this scan" else "in all"
                val counted = when {
                    people <= 0 -> ""
                    people == 1 -> "1 outside member $scope$from. "
                    else -> "$people outside members $scope$from. "
                }
                "$n ${verb("has", "have")} members outside your domain: $list. ${counted}Check that each still needs to be there."
            }
            FindingKind.GROUP_OWNED_BY_LEAVERS ->
                "$n ${verb("is", "are")} owned only by suspended or archived accounts: $list. Give each group an owner whose account is active."
            else -> "Check these groups: $list."
        } + if (unchecked) GROUPS_NOT_RECHECKED else notRechecked((f.details["notRechecked"] as? Number)?.toInt() ?: 0) +
            dropped((f.details["droppedAbsent"] as? Number)?.toInt() ?: 0, (f.details["droppedStale"] as? Number)?.toInt() ?: 0)
    }

    /** Re-review R-1 (ruling 994): groups that dropped out of the finding on this scan, said plainly. */
    private fun dropped(absent: Int, stale: Int): String = buildString {
        if (absent == 1) append(" 1 group named before no longer exists in Google and is left out.")
        if (absent > 1) append(" $absent groups named before no longer exist in Google and are left out.")
        if (stale == 1) append(" 1 group Radar could not check for several scans in a row is left out.")
        if (stale > 1) append(" $stale groups Radar could not check for several scans in a row are left out.")
    }

    /** Fix wave I-2 (ruling 978): groups a finding still names because this scan could not read them again. */
    private fun notRechecked(n: Int): String = when {
        n <= 0 -> ""
        n == 1 -> " Radar could not check 1 of them again on this scan."
        else -> " Radar could not check $n of them again on this scan."
    }

    /** Fix wave N-7 (ruling 990): said of a groups review whose part this scan could not read at all. */
    const val GROUPS_NOT_RECHECKED = " This scan could not check these groups again."

    private fun groupList(named: List<String>, more: Int): String =
        named.joinToString(", ") + if (more > 0) " and $more more" else ""

    /** Spec §2 (ruling 393) verbatim; [groups] counts the distinct groups of the scan (ruling 540). */
    fun adminRoleViaGroup(groups: Int, roleNames: List<String>): String {
        val held = "$groups ${if (groups == 1) "group holds" else "groups hold"} admin roles"
        val names = if (roleNames.isEmpty()) "" else " (${roleNames.joinToString(", ")})"
        val group = if (groups == 1) "that group" else "those groups"
        return "$held$names. Anyone added to $group becomes an admin without an admin role appearing on their account. " +
            "Open the role in the Admin console to see which group."
    }

    fun forwarding(domain: String) = "Mail from this account is forwarded to $domain, outside your domain. Check whether that is intended."

    /** Spec §3.3: the deletion's date when the log shows it, else the `goneAfter` sentence. Never "days left", so it stays true when stored. */
    fun userGone(f: Finding) = detailDate(f, "deletedOn")?.let(::userDeleted) ?: userGone(goneAfter(f))

    fun userDeleted(on: LocalDate): String =
        "This account was deleted on ${on.format(SavingsLabels.longDate)} (Google's admin log). If its Drive files were not transferred, " +
            "Google lets you restore it for $RESTORE_DAYS days, so act by ${on.plusDays(RESTORE_DAYS - 1).format(SavingsLabels.longDate)} at the latest; " +
            "after that the window may have closed. Check its mail too."

    /** A date a finding recorded under [key]; one that cannot be read is no date. */
    fun detailDate(f: Finding, key: String): LocalDate? = (f.details[key] as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /**
     * No log is read here, so whether the account was deleted, or its files transferred, is not known: the sentence never
     * says data was lost or a transfer missed. A user deleted just after the scan on that date can be restored until the
     * same hour twenty days on, so the last whole day safe to name is the day before. The sentence does not depend on today,
     * so it stays true however long it is stored, and nothing has to come back to change it. Without a date it claims none.
     */
    fun userGone(goneAfter: LocalDate?): String {
        if (goneAfter == null) return "This account is no longer in the directory. Check that its Drive files were transferred and its mail is handled."
        val lastDay = goneAfter.plusDays(RESTORE_DAYS - 1)
        return "This account is no longer in the directory; it went after ${goneAfter.format(SavingsLabels.longDate)}. " +
            "If it was deleted and its Drive files were not transferred, Google lets you restore it for $RESTORE_DAYS days, " +
            "so act by ${lastDay.format(SavingsLabels.longDate)} at the latest; after that the window may have closed. Check its mail too."
    }

    /** The date a USER_GONE finding recorded; one that cannot be read is no date. */
    fun goneAfter(f: Finding): LocalDate? = (f.details["goneAfter"] as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun soleSuperAdmin() =
        "Only one account can administer this domain. If it is locked out, Google support is the only way back: add a second super admin and keep its recovery details current."

    /** Asks for a test and never for the account to go: the connected admin's own OAuth sign-ins may not move Google's date. A date, so it never goes stale. */
    fun superAdminNotSigningIn(since: LocalDate) =
        "This super admin has not signed in since ${since.format(SavingsLabels.longDate)}. Test that the sign-in and 2-step verification still work, so the account is there when you need it."

    /** Spec 2026-11-20 §1.3, verbatim. Enrolled keys, never "signs in with" (ruling 405); the phone sentence only with a date. */
    fun adminNoPasskey(phoneCodeOn: LocalDate?): String = listOfNotNull(
        "This admin account has no passkey or security key, so its second sign-in step can be phished.",
        phoneCodeOn?.let { "It signed in with a code sent to a phone on ${it.format(SavingsLabels.longDate)}." },
        "Ask its owner to add a passkey under their Google Account's security settings, and consider requiring security keys for admin accounts.",
    ).joinToString(" ")

    /** Spec 2026-11-20 §2.2, verbatim. */
    fun superAdminNoRecovery() =
        "Google shows no recovery email or recovery phone on this super admin account. If its password or second step is lost, " +
            "getting back in needs another super admin or Google support. Add both, and keep them current."

    /**
     * Spec 2026-11-20 §3.3, verbatim: one sentence per gap, in [MailDnsGap]'s order, then the closing one. [spfCount] is the SPF
     * record count the look kept; without it the sentence says "more than one", never a number it did not see.
     */
    fun mailDnsGap(domain: String, gaps: List<MailDnsGap>, spfCount: Int? = null): String =
        mailDnsClosing(gaps.distinct().sortedBy { it.ordinal }.map { mailDnsGapSentence(domain, it, spfCount) })

    fun mailDnsGapSentence(domain: String, g: MailDnsGap, spfCount: Int? = null): String = when (g) {
        // RFC 5321 §5.1: with no MX a sender falls back to the domain's A/AAAA record, so "nowhere to go" would overstate it.
        MailDnsGap.MX_NONE -> "$domain has no MX record, so mail for it is not routed to Google."
        MailDnsGap.SPF_NONE -> "$domain publishes no SPF record, so receivers cannot tell which servers may send its mail."
        MailDnsGap.SPF_MULTIPLE -> "$domain publishes ${spfCount?.takeIf { it > 1 }?.let { "$it SPF records" } ?: "more than one SPF record"}; " +
            "receivers must treat that as an error, so none of them counts."
        // Ruling 465: a bare "all" is "+all" (RFC 7208 §4.6.2), so the sentence names both.
        MailDnsGap.SPF_PASS_ALL -> "$domain's SPF record ends in \"+all\" or a bare \"all\", which lets any server send as it."
        MailDnsGap.DMARC_NONE -> "$domain publishes no DMARC policy."
        MailDnsGap.DMARC_MULTIPLE -> "$domain publishes more than one DMARC record; receivers ignore them all."
        MailDnsGap.DMARC_INVALID -> "$domain's DMARC record has no valid policy (p=)."
    }

    fun mailDnsClosing(sentences: List<String>): String =
        (sentences + "These are public DNS records, set where your domain's DNS is hosted, not in the Admin console.").joinToString(" ")

    /** Ruling 482: a gap whose record this scan could not look up, never stated as current; [seenOn] is the day it was last seen. */
    fun mailDnsGapUnknown(domain: String, g: MailDnsGap, scanOn: LocalDate, seenOn: LocalDate): String {
        val (what, state) = when (g) {
            MailDnsGap.MX_NONE -> "MX record" to "missing"
            MailDnsGap.SPF_NONE -> "SPF record" to "missing"
            MailDnsGap.SPF_MULTIPLE -> "SPF record" to "as more than one record"
            MailDnsGap.SPF_PASS_ALL -> "SPF record" to "ending in \"+all\" or a bare \"all\""
            MailDnsGap.DMARC_NONE -> "DMARC policy" to "missing"
            MailDnsGap.DMARC_MULTIPLE -> "DMARC record" to "as more than one record"
            MailDnsGap.DMARC_INVALID -> "DMARC record" to "with no valid policy (p=)"
        }
        return "$domain's $what could not be looked up on the scan of ${scanOn.format(SavingsLabels.longDate)}; " +
            "it was last seen $state on ${seenOn.format(SavingsLabels.longDate)}."
    }

    /** Ruling 482: every gap the review named is gone, but [records] could not be looked up, so the finding is held open (ruling 419). */
    fun mailDnsGapsNotFound(domain: String, records: List<String>, scanOn: LocalDate): String {
        val named = if (records.size <= 1) records.joinToString() else records.dropLast(1).joinToString(", ") + " and " + records.last()
        return mailDnsClosing(listOf(
            "The gaps this review named were not found on the scan of ${scanOn.format(SavingsLabels.longDate)}, but $domain's $named " +
                "could not be looked up then, so Radar keeps it open until it can check.",
        ))
    }

    /** Ruling 723: said of an open finding whose owner this scan could not check again (its details are an earlier scan's). */
    const val DRIVE_NOT_SEEN_AGAIN = "This scan could not check this account's files again, so Radar cannot say whether they are still open."

    /** [DRIVE_NOT_SEEN_AGAIN], "it" for one file still open (final review 3). */
    fun driveNotSeenAgain(open: Int): String =
        if (open == 1) "This scan could not check this account's files again, so Radar cannot say whether it is still open." else DRIVE_NOT_SEEN_AGAIN

    /**
     * Spec §6.2, verbatim but for rulings 706, 707 and 723. [address] is the owner's (or, for shared drive items, the actor's): the
     * admin filters the console's Drive log by it, where the file names are. Counts are files; [DriveFindingDetails.atLeast] puts
     * "at least" before each. The text is dated by the changes it counts, never "the last 30 days", since an open review is
     * kept for weeks; [notSeenAgain] adds [DRIVE_NOT_SEEN_AGAIN].
     */
    fun drivePublic(d: DriveFindingDetails, address: String, sharedDrive: Boolean, settingsOpen: Boolean, notSeenAgain: Boolean = false): String {
        val least = if (d.atLeast) "at least " else ""
        fun files(n: Int) = if (n == 1) "file" else "files"
        // Ruling 706: the first bit carries the noun, whichever it is; the bits after it share it, as the spec's do.
        var noun = true
        fun n(k: Int): String = (least + k) + if (noun) " ${files(k)}".also { noun = false } else ""
        val bits = listOfNotNull(
            d.public.takeIf { it > 0 }?.let { "made ${n(it)} public on the web" },
            d.published.takeIf { it > 0 }?.let { "published ${n(it)} to the web" },
            d.link.takeIf { it > 0 }?.let { "made ${n(it)} shareable with anyone who has the link" },
        )
        val joined = if (bits.size <= 1) bits.joinToString("") else bits.dropLast(1).joinToString(", ") + " and " + bits.last()
        val folder = d.viaFolder?.takeIf { it > 0 }?.let { " ($least$it of them through a folder)" } ?: ""
        // Ruling 707: an account that owns some of the files and changed shared drive items too is named as both.
        val who = when {
            sharedDrive && d.ownFiles -> "this account, in its own files and in shared drives,"
            sharedDrive -> "this account, in shared drives,"
            else -> "this account"
        }
        // Batch B review 3: what can still be opened, and what to find, are the files still open (open_files).
        val them = if (d.open == 1) "it" else "them"
        val their = if (d.open == 1) "its" else "their"
        val restricted = d.restrictedAgain.takeIf { it > 0 }?.let { r -> " $r ${if (r == 1) "was" else "were"} restricted again since." } ?: ""
        val filter = when {
            sharedDrive && d.ownFiles -> "filter by owner, then by actor, $address"
            sharedDrive -> "filter by actor $address"
            else -> "filter by owner $address"
        }
        val settings = if (settingsOpen) " Your Drive settings allow sharing with anyone who has the link in some organisational units (Security, Settings)." else ""
        val stale = if (notSeenAgain) " ${driveNotSeenAgain(d.open)}" else ""
        val first = d.firstOn.format(SavingsLabels.longDate)
        val last = d.lastOn.format(SavingsLabels.longDate)
        val span = if (d.firstOn == d.lastOn) "on $first" else "from $first to $last"
        return "Google's Drive log showed that $span $who $joined$folder. Anyone with the link, or anyone on the web for a public " +
            "or published file, can open $them without signing in, unless $their sharing was changed since in a way the log did not show." +
            "$restricted$stale Radar never sees file names and changes no sharing. To find $them, " +
            "open Reporting, then Audit and investigation, then Drive log events in the Admin console, and $filter from " +
            "$first to $last. If a file should not be open to anyone, " +
            "ask its owner to set its sharing to Restricted, or change it yourself from the log's results.$settings"
    }

    /**
     * Mobile devices spec §5 (ruling 1012). [address]: the seat's, so the admin can find its devices. Never offers a wipe from Radar:
     * the console does it.
     */
    fun deviceOnLeaver(d: DeviceFindingDetails, address: String): String {
        val least = if (d.atLeast) "at least " else ""
        val one = d.devices == 1 && !d.atLeast
        val what = "$least${d.devices} " + if (d.devices == 1) "phone or tablet" else "phones or tablets"
        val state = if (d.state == "ARCHIVED") "an archived account" else "a suspended account"
        val models = d.models.takeIf { it.isNotEmpty() }?.let { " (${it.joinToString(", ")})" } ?: ""
        val sync = d.lastSyncOn?.let { " ${if (one) "It" else "The latest"} last synced on ${it.format(SavingsLabels.longDate)}." } ?: ""
        val it = if (one) "it" else "them"
        return "Google still lists $what$models for $address, $state, and the account was not wiped from $it.$sync " +
            "The account no longer syncs, but what the device already holds, such as mail and files, stays on it until the account is wiped. " +
            "In the Admin console, open Devices, then Mobile devices, find the device and choose Wipe account if it should not keep work data. " +
            "Radar never wipes or blocks a device."
    }

    /** Mobile devices spec §5 (ruling 1013). */
    fun deviceCompromised(d: DeviceFindingDetails, address: String): String {
        val least = if (d.atLeast) "at least " else ""
        val one = d.devices == 1 && !d.atLeast
        val what = "$least${d.devices} " + if (d.devices == 1) "device" else "devices"
        val models = d.models.takeIf { it.isNotEmpty() }?.let { " (${it.joinToString(", ")})" } ?: ""
        val sync = d.lastSyncOn?.let { " ${if (one) "It" else "The latest"} last synced on ${it.format(SavingsLabels.longDate)}." } ?: ""
        return "Google reports $what$models of $address as compromised: rooted or jailbroken, so the phone's own protections may be off.$sync " +
            "In the Admin console, open Devices, then Mobile devices, and check the device with its owner; you can block it or wipe the account there. " +
            "Radar never wipes or blocks a device."
    }

    fun reassign(skuName: String) = "Undo of a release you approved: the $skuName licence goes back on this account."

    fun unsuspend() = "Undo of a suspension you approved: sign-in is allowed again. Nothing else changes."

    /**
     * Data transfer spec §7.1: what a transfer approval says, without an address (the recipient is shown from its own row). The
     * words match the dialog's: what moves, what does not, and that it cannot be undone.
     */
    fun transfer(includeCalendar: Boolean) =
        "Approved by you. Google moves every file this person owns in My Drive, private and shared, to the colleague you chose" +
            (if (includeCalendar) ", and their future calendar events that have a guest or a room; their private events are cancelled" else "") +
            ". It cannot be undone."
}
