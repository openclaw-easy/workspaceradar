package com.licencereclaim.agent

import com.licencereclaim.history.ChangeSet
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

enum class BriefingPart { NUMBER, DONE, SCHEDULED, CHANGES, ADMIN_LOG, FLAGGED, DRIVE_SHARING, ALERT_CENTER, PROPOSE, WATCH }

/** A counted, priced group: how many, what a month, how many unpriced, whether a list price fed it. */
data class BriefingAmount(val count: Int, val monthlyMinor: Long?, val unpricedCount: Int, val estimated: Boolean) {
    val empty: Boolean get() = count == 0
    companion object { val NONE = BriefingAmount(0, null, 0, false) }
}

/** One proposal line. Names nobody: [description] is built from kind, SKU name and days, never from an address. */
data class BriefingProposal(
    val id: UUID,
    val kind: ProposalKind,
    val skuName: String?,
    val monthlyMinor: Long?,
    val realisable: Realisable,
    val daysInactive: Int?,
    val description: String,
    /** The figure's own currency: a row kept across a currency change is never labelled in the new one. Null only in a message queued before this field, or with no figure. */
    val currency: Currency? = null,
    /** An add-on release (ruling 197): its figure takes the add-on's own condition, never the Workspace plan's. False in a message queued before this field. */
    val addOn: Boolean = false,
)

data class BriefingChanges(
    val becameDormant: BriefingAmount,
    val returnedToActivity: Int,
    val released: BriefingAmount,
    val newUsers: Int,
    val usersGone: Int,
    val newAdminRoles: Int,
    val newOutsideForwarding: Int,
    /** Spec 2026-11-19 §1: seats now counted as active because mail-app use is read; not people coming back. */
    val nowCountedActive: Int = 0,
) {
    val empty: Boolean get() = becameDormant.empty && returnedToActivity == 0 && released.empty && newUsers == 0 && usersGone == 0 &&
        newAdminRoles == 0 && newOutsideForwarding == 0 && nowCountedActive == 0
}

data class BriefingWatch(
    val atRiskBeforeRenewal: BriefingAmount,
    val neverUsedInGrace: Int,
    val withoutTwoSv: Int,
    val adminRoles: Int,
    val daysToRenewal: Long?,
    /** Spec 2026-11-19 §2: of the seats with a never-used licence, how many nobody has ever signed in to. Part of [neverUsedInGrace]'s line. */
    val neverUsedNeverSignedIn: Int = 0,
) {
    val empty: Boolean get() = atRiskBeforeRenewal.empty && neverUsedInGrace == 0 && withoutTwoSv == 0 && adminRoles == 0
}

/**
 * Spec 2026-11-19 (admin log) §2.2: what Google's admin log shows as new on this scan, in counts and kinds only (no name,
 * address, app name or setting value: `BriefingPrivacyTest`). The template writes it; the model never sees it ([BriefingFacts.stable]).
 * [since] is the earliest window covered (rulings 209, 246); [unreadWhole]: nothing of the log was read, after a scan that read it.
 */
data class BriefingAdminLog(
    val autoLicensing: Int = 0,
    val emailMonitors: Int = 0,
    val mailboxExports: Int = 0,
    val adminGrants: Int = 0,
    val apiClientsDelegated: Int = 0,
    val twoSvOff: Int = 0,
    val signInSettings: Int = 0,
    val appsInstalled: Int = 0,
    val suspended: Int = 0,
    val deleted: Int = 0,
    val transfers: Int = 0,
    val appSettings: Int = 0,
    val apps: Int = 0,
    val since: LocalDate? = null,
    val firstLook: Boolean = false,
    val incomplete: Boolean = false,
    /** This scan read every `ADMIN_ACCESS` name: CHANGES may leave admin roles to this part (ruling 212). */
    val adminAccessRead: Boolean = false,
    val unreadWhole: Boolean = false,
) {
    val empty: Boolean get() = listOf(
        autoLicensing, emailMonitors, mailboxExports, adminGrants, apiClientsDelegated, twoSvOff, signInSettings, appsInstalled,
        suspended, deleted, transfers, appSettings,
    ).all { it == 0 }

    companion object { val NONE = BriefingAdminLog() }
}

/**
 * Spec 2026-11-20 §4.2: Google's own account warnings new on this scan, in distinct accounts per bit (an unmatched one once per
 * address), automated callers included: every one is Google's. Counts and a date only (`BriefingPrivacyTest`); template-only,
 * never the model's ([BriefingFacts.stable]). [incomplete]: a `login` name was unread on this scan.
 */
data class BriefingFlagged(
    val passwordLeak: Int = 0,
    val hijacked: Int = 0,
    val spam: Int = 0,
    val otherDisabled: Int = 0,
    val govAttack: Int = 0,
    val suspicious: Int = 0,
    val suspiciousSession: Int = 0,
    val since: LocalDate? = null,
    val firstLook: Boolean = false,
    val incomplete: Boolean = false,
) {
    val empty: Boolean get() = listOf(passwordLeak, hijacked, spam, otherDisabled, govAttack, suspicious, suspiciousSession).all { it == 0 }

    companion object { val NONE = BriefingFlagged() }
}

/**
 * One scheduled approval the SCHEDULED part can name: the proposal's id, its SKU's name, its date, its [kind] (a suspension is
 * named as one, never as "a licence") and whether it is [held] for the admin (`SCHEDULE_MISSED`, `PLAN_CHANGED`, `NOT_PAID`), so
 * its line says it waits for them. Never an address: with names in email on, the address travels beside the facts in the labels
 * by [id], as the PROPOSE lines' do (ruling 648). The two later fields have defaults, so a briefing frozen before them still reads.
 */
data class BriefingScheduledRow(
    val id: UUID,
    val skuName: String?,
    val on: LocalDate,
    val kind: ProposalKind = ProposalKind.RELEASE_LICENCE,
    val held: Boolean = false,
)

/**
 * Scheduled actions spec §5.6: what the weekly says about scheduled approvals, by the template only (never the model's,
 * [BriefingFacts.stable] drops it). [dueThisWeek]: waiting and not held, due within 7 days of the send, the first on
 * [firstDue]. [missed], [planChanged], [notPaid]: held for the admin. [rows]: those, held first then the soonest, for the
 * names-in-email lines. [allReleases]: every one is a release, so the words say "release" (ruling 649).
 */
data class BriefingScheduled(
    val dueThisWeek: Int = 0,
    val firstDue: LocalDate? = null,
    val missed: Int = 0,
    val planChanged: Int = 0,
    val notPaid: Int = 0,
    val allReleases: Boolean = true,
    val rows: List<BriefingScheduledRow> = emptyList(),
) {
    val held: Int get() = missed + planChanged + notPaid
    val empty: Boolean get() = dueThisWeek == 0 && held == 0

    companion object { val NONE = BriefingScheduled() }
}

/**
 * Drive sharing spec (2026-11-21) §6.3: what Google's Drive log shows as new on this scan, tenant-wide, in counts only. **The email
 * names nobody and no outside domain** (ruling 671): no address, no domain, no file; `BriefingPrivacyTest` serialises it. The
 * template writes it; the model never sees it ([BriefingFacts.stable]). [since]: where "new" starts, in the tenant's zone;
 * [incomplete]: a name was not read in full; [silentSkus] and [unreadSkus]: the names of the SKUs not covered (product names, never
 * a person's); [unreadWhole]: the log was not read on this scan, after a scan that read it.
 */
data class BriefingDrive(
    val public: Int = 0,
    val published: Int = 0,
    val link: Int = 0,
    val outside: Int = 0,
    val outsideDomains: Int = 0,
    val members: Int = 0,
    val since: LocalDate? = null,
    val firstLook: Boolean = false,
    val incomplete: Boolean = false,
    val silentSkus: List<String> = emptyList(),
    val unreadSkus: List<String> = emptyList(),
    val unreadWhole: Boolean = false,
) {
    val empty: Boolean get() = listOf(public, published, link, outside, members).all { it == 0 }

    companion object {
        val NONE = BriefingDrive()

        /** From the scan row's `news` (spec §4.4) and coverage; SKU ids become their names, and an unnamed one keeps its id. */
        fun of(
            news: com.licencereclaim.persistence.DriveNews, coverage: Map<String, com.licencereclaim.persistence.SkuCoverage>,
            skuNames: Map<String, String>, zone: ZoneId,
        ): BriefingDrive {
            fun names(state: com.licencereclaim.persistence.SkuCoverage) =
                news.notCovered.filter { coverage[it] == state }.map { skuNames[it] ?: it }.distinct().sorted()
            // A SKU the news names but the coverage map does not is "could not be checked", never "shows nothing".
            val silent = names(com.licencereclaim.persistence.SkuCoverage.SILENT)
            val unread = news.notCovered.filter { coverage[it] != com.licencereclaim.persistence.SkuCoverage.SILENT }.map { skuNames[it] ?: it }.distinct().sorted()
            return BriefingDrive(
                public = news.public, published = news.published, link = news.link, outside = news.outside, outsideDomains = news.outsideDomains,
                members = news.members, since = news.since?.atZone(zone)?.toLocalDate(), firstLook = news.firstLook, incomplete = news.incomplete,
                silentSkus = silent, unreadSkus = unread,
            )
        }
    }
}

/**
 * Alert center spec (2026-11-21) §5.2: Google's alerts new on this scan, in counts only. **Names nobody**: no address, no alert id,
 * no type (`BriefingPrivacyTest` serialises it). [alerts]: new alerts Google raised, leaving out the types another part already
 * says (account warnings, an admin's own change; ruling 910); [types]: how many alert types they are; [high]: of high severity;
 * [since]: where "new" starts, in the tenant's zone (null: a first look, the 30 days before the scan); [partial]: the read was cut
 * short, so "at least"; [unreadWhole]: the alerts were not read on this scan, after a scan that read them.
 */
data class BriefingAlerts(
    val alerts: Int = 0,
    val types: Int = 0,
    val high: Int = 0,
    val since: LocalDate? = null,
    val firstLook: Boolean = false,
    val partial: Boolean = false,
    val unreadWhole: Boolean = false,
) {
    val empty: Boolean get() = alerts == 0

    companion object { val NONE = BriefingAlerts() }
}

/**
 * What one briefing says (spec §3.1), frozen when queued. Counts, figures, kinds and dates only.
 * No field may ever hold an email, a Google id, an org unit or a seat id: `BriefingPrivacyTest`
 * serialises it and looks. Seat labels for the names-in-email mode travel beside it, never in it.
 */
data class BriefingFacts(
    val primaryDomain: String,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val scanOn: LocalDate,
    val previousScanOn: LocalDate?,
    val thresholdDays: Int,
    /** The dashboard's idle figure, read from the savings summary so the two can never disagree. */
    val idle: BriefingAmount,
    /** Idle findings the admin snoozed or ignored: part of [idle] (the dashboard counts them), not of what we nag about. */
    val idleIgnored: Int,
    val realisableNowMinor: Long?,
    val realisableAtRenewalMinor: Long?,
    val figureEstimated: Boolean,
    val changes: BriefingChanges,
    /** The biggest [BriefingFactsBuilder.MAX_PROPOSALS] open proposals: the lines the email lists. */
    val proposals: List<BriefingProposal>,
    /** Every open proposal, of which [proposals] are the first: what the headline and the lead count. */
    val openProposalCount: Int,
    val watch: BriefingWatch,
    val sample: Boolean,
    /** Seats the scan could not judge (the dashboard's "could not judge"): in no figure. */
    val unknownSeats: Int = 0,
    /** Seats judged, but on incomplete evidence. Never one of [unknownSeats], so the two add up. */
    val degradedSeats: Int = 0,
    /** Of [idle], the seats that are suspended: idle because of that, whether or not anyone used them lately. */
    val idleSuspended: Int = 0,
    /** A fixed notice quoting no scan ([withoutFigures]): its body is never rendered as a briefing, not even again. */
    val fixedNotice: Boolean = false,
    /** The weekly came on with the first paid subscription and this is its first briefing: the email says so. */
    val cameOnWithSubscription: Boolean = false,
    /** What Radar did since the last weekly briefing; none on Home and in old frozen facts. */
    val done: BriefingDone = BriefingDone.NONE,
    /** Nothing new since the previous weekly briefing: a one-line email, in the template's words only. */
    val quiet: Boolean = false,
    /** The day the previous weekly briefing went out; what a quiet week says nothing has changed since. */
    val quietSince: LocalDate? = null,
    /** Every open proposal's monthly figure summed, when each is priced in [currency]; null otherwise. Said by the quiet email. */
    val openProposalsMonthlyMinor: Long? = null,
    /** The email carries signed confirm links, so the PROPOSE lead does not send the admin to the app. Not a figure; reset by [stable]. */
    val approveFromEmail: Boolean = false,
    /** Spec 2026-11-19 (admin log) §2.2; none in a message queued before this field. */
    val adminLog: BriefingAdminLog = BriefingAdminLog.NONE,
    /** Spec 2026-11-20 §4.2; none in a message queued before this field. */
    val flagged: BriefingFlagged = BriefingFlagged.NONE,
    /** Scheduled actions spec §5.6; none in a message queued before this field, on Home and in the sample. */
    val scheduled: BriefingScheduled = BriefingScheduled.NONE,
    /** Drive sharing spec §6.3; none in a message queued before this field. */
    val drive: BriefingDrive = BriefingDrive.NONE,
    /** Alert center spec §5.2; none in a message queued before this field. */
    val alerts: BriefingAlerts = BriefingAlerts.NONE,
) {
    val realisableAtRenewalOnly: Boolean get() = planType != PlanType.FLEXIBLE

    /** The scan left seats unjudged or judged on incomplete evidence: nothing may be called clear. */
    val partlyJudged: Boolean get() = unknownSeats > 0 || degradedSeats > 0

    /**
     * What the model writes from, and what its cached words are keyed on: everything but the
     * proposal list, the open proposal count and the ignored count, which move with every decision the admin makes, the
     * days to renewal, which move every day, and whether this is the sample. Keying the model's text on them would call the
     * model again for each click and each morning. The PROPOSE lead, the ignored clause and the renewal
     * countdown are the template's, added by code ([BriefingTemplate.complete]).
     */
    fun stable(): BriefingFacts = copy(proposals = emptyList(), openProposalCount = 0, idleIgnored = 0, watch = watch.copy(daysToRenewal = null), sample = false, cameOnWithSubscription = false, done = BriefingDone.NONE, quiet = false, quietSince = null, openProposalsMonthlyMinor = null, approveFromEmail = false, adminLog = BriefingAdminLog.NONE, flagged = BriefingFlagged.NONE, scheduled = BriefingScheduled.NONE, drive = BriefingDrive.NONE, alerts = BriefingAlerts.NONE)

    fun parts(): List<BriefingPart> = buildList {
        if (!idle.empty) add(BriefingPart.NUMBER)
        if (!done.empty) add(BriefingPart.DONE)
        if (!scheduled.empty) add(BriefingPart.SCHEDULED)
        if (!changes.empty) add(BriefingPart.CHANGES)
        if (!adminLog.empty) add(BriefingPart.ADMIN_LOG)
        if (!flagged.empty) add(BriefingPart.FLAGGED)
        if (!drive.empty) add(BriefingPart.DRIVE_SHARING)
        if (!alerts.empty) add(BriefingPart.ALERT_CENTER)
        if (proposals.isNotEmpty()) add(BriefingPart.PROPOSE)
        if (!watch.empty) add(BriefingPart.WATCH)
    }

    companion object {
        /** The record behind a message that quotes no scan: dates only, so not even a re-render could state a figure. */
        fun withoutFigures(
            primaryDomain: String, currency: Currency, planType: PlanType, renewalDate: LocalDate?, scanOn: LocalDate, thresholdDays: Int, daysToRenewal: Long?,
        ) = BriefingFacts(
            primaryDomain, currency, planType, renewalDate, scanOn, previousScanOn = null, thresholdDays,
            idle = BriefingAmount.NONE, idleIgnored = 0, realisableNowMinor = null, realisableAtRenewalMinor = null, figureEstimated = false,
            changes = BriefingChanges(BriefingAmount.NONE, 0, BriefingAmount.NONE, 0, 0, 0, 0),
            proposals = emptyList(), openProposalCount = 0, watch = BriefingWatch(BriefingAmount.NONE, 0, 0, 0, daysToRenewal), sample = false,
            fixedNotice = true,
        )
    }
}

data class BriefingInputs(
    val primaryDomain: String,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val summary: SavingsSummary,
    val scanStartedAt: Instant,
    val thresholdDays: Int,
    val zone: ZoneId,
    val openFindings: List<Finding>,
    val openProposals: List<Proposal>,
    val skuNames: Map<String, String>,
    /** Findings this scan created, for the changes part. */
    val createdThisScan: List<Finding>,
    val latestChange: ChangeSet?,
    val today: LocalDate,
    val sample: Boolean,
    /** Seats judged on incomplete evidence; a seat the scan could not judge at all is in the summary's unknown count, not here. */
    val degradedSeats: Int = 0,
    /** Seats the admin said to leave alone, directly or by org unit ([ProposalContexts.ignoredSeats]). */
    val ignoredSeats: Set<UUID> = emptySet(),
    val ignoredKinds: Set<FindingKind> = emptySet(),
    val cameOnWithSubscription: Boolean = false,
    /** Finished actions since [actionsWindowStart], for the DONE part. */
    val actionsSince: List<ActionRecord> = emptyList(),
    /** Null: no DONE part (Home, the sample, every routine but the weekly briefing). */
    val actionsWindowStart: Instant? = null,
    val now: Instant = Instant.EPOCH,
    /** The proposal behind each of [actionsSince], by id: its figure, currency and provenance price the DONE part. */
    val doneProposals: Map<UUID, Proposal> = emptyMap(),
    /**
     * Actions that finished between [latestChange]'s two scans, whatever briefing reported them: Radar's releases among them
     * are not counted again as released outside Radar. Not [actionsSince]: rescans do not follow the briefing's week.
     */
    val radarReleasesInChange: List<ActionRecord> = emptyList(),
    /** When the previous weekly briefing was queued (composed); null for the first one, which is never quiet. */
    val previousBriefingAt: Instant? = null,
    /** Ruling 197: which of [openProposals] and [doneProposals] are add-on releases ([AddOnRelease]). */
    val addOnReleaseIds: Set<UUID> = emptySet(),
    /** Spec 2026-11-19 (admin log) §2.2: what the admin log shows as new on this scan ([com.licencereclaim.adminlog.AdminLogReader.briefing]). */
    val adminLog: BriefingAdminLog = BriefingAdminLog.NONE,
    /** Spec 2026-11-20 §4.2: Google's account warnings new on this scan ([com.licencereclaim.adminlog.AdminLogReader.flagged]). */
    val flagged: BriefingFlagged = BriefingFlagged.NONE,
    /** Scheduled actions spec §5.6: the scheduled approvals only waiting ([com.licencereclaim.persistence.ProposalRepository.scheduledWaiting]); the weekly's only. */
    val scheduled: List<Proposal> = emptyList(),
    /** Drive sharing spec §6.3: what the Drive log shows as new on this scan ([DriveBriefingReader]). */
    val drive: BriefingDrive = BriefingDrive.NONE,
    /** Alert center spec §5.2: Google's alerts new on this scan ([AlertCenterBriefingReader]). */
    val alerts: BriefingAlerts = BriefingAlerts.NONE,
)

/** Pure. Builds the facts from stored findings, proposals and the scan's savings summary. */
object BriefingFactsBuilder {
    const val MAX_PROPOSALS = 5

    /**
     * The dashboard's idle figure from the savings summary (ruling 9, ruling 283): "paying for" counts only the seats that hold a
     * licence, the money is the dashboard's whatever the count. One rule for Home, the email and Ask Radar.
     */
    fun idleAmount(summary: SavingsSummary): BriefingAmount = BriefingAmount(
        count = summary.licensedDormantSeatCount,
        monthlyMinor = (summary.realisableNow ?: summary.realisableAtRenewal)?.minorUnits?.takeIf { summary.licensedDormantSeatCount > 0 },
        unpricedCount = summary.unpricedDormantSeatCount,
        estimated = (summary.byProvenance[PriceProvenance.LIST_PRICE_ESTIMATE]?.minorUnits ?: 0) > 0,
    )

    /** Idle findings holding a licence that the admin snoozed or ignored, or left alone by kind or seat: in the figure, not nagged about. */
    fun idleIgnored(openFindings: List<Finding>, ignoredSeats: Set<UUID>, ignoredKinds: Set<FindingKind>): Int =
        openFindings.count { it.kind in FindingKind.IDLE_KINDS && it.holdsLicence && setAside(it, ignoredSeats, ignoredKinds) }

    private fun setAside(f: Finding, ignoredSeats: Set<UUID>, ignoredKinds: Set<FindingKind>): Boolean =
        f.adminState != AdminState.OPEN || f.kind in ignoredKinds || (f.kind in LICENCE_KINDS && f.subjectId in ignoredSeats)

    fun build(i: BriefingInputs): BriefingFacts {
        // A seat rule covers what the seat's licence costs, as it covers releases and suspensions: a seat left alone can
        // still lose its 2-step verification or gain an admin role, and the domain's counts of those stay true (ruling 57).
        fun ignored(f: Finding) = setAside(f, i.ignoredSeats, i.ignoredKinds)
        val open = i.openFindings.filterNot(::ignored)
        // Only what the figure counts: a dormant seat holding no licence is a finding too, and costs nothing.
        val idleIgnored = idleIgnored(i.openFindings, i.ignoredSeats, i.ignoredKinds)
        val created = i.createdThisScan.filterNot(::ignored)
        val listPrice = i.summary.byProvenance[PriceProvenance.LIST_PRICE_ESTIMATE]
        val change = i.latestChange
        // A licence Radar released is in a DONE part, this one or an earlier one; the scans' release list would count it again.
        val byRadar = BriefingDoneBuilder.releasedSeatSkus(i.radarReleasesInChange)
        val otherReleases = change?.released?.filter { (it.seatId to it.skuId) !in byRadar }.orEmpty()
        // A changed threshold makes the two scans' verdicts incomparable: no dormancy transitions. Releases still stand.
        val transitions = change?.takeIf { !it.thresholdChanged && FindingKind.DORMANT_SEAT !in i.ignoredKinds }
        val dormantSeats = transitions?.becameDormant?.toSet().orEmpty() - i.ignoredSeats
        val dormantLines = transitions?.to?.costBySeatSku.orEmpty().filterKeys { (seat, _) -> seat in dormantSeats }
        val unpricedDormantSeats = dormantLines.filterValues { it.monthlyMinor == null }.keys.map { it.first }.toSet().size
        val ranked = i.openProposals
            .sortedWith(compareByDescending<Proposal> { it.monthlyMinor ?: -1L }.thenBy { it.createdAt })
        val proposals = ranked.take(MAX_PROPOSALS)
            .map { p ->
                val days = (i.openFindings.firstOrNull { it.id in p.findingIds }?.details?.get("daysInactive") as? Number)?.toInt()
                val sku = p.skuId?.let { i.skuNames[it] }
                BriefingProposal(p.id, p.kind, sku, p.monthlyMinor, p.realisable, days, describe(p.kind, sku, days), p.currency, addOn = p.id in i.addOnReleaseIds)
            }
        val facts = BriefingFacts(
            primaryDomain = i.primaryDomain,
            currency = i.summary.currency,
            planType = i.planType,
            renewalDate = i.renewalDate,
            scanOn = i.scanStartedAt.atZone(i.zone).toLocalDate(),
            previousScanOn = change?.from?.startedAt?.atZone(i.zone)?.toLocalDate(),
            thresholdDays = i.thresholdDays,
            idle = idleAmount(i.summary),
            idleIgnored = idleIgnored,
            realisableNowMinor = i.summary.realisableNow?.minorUnits,
            realisableAtRenewalMinor = i.summary.realisableAtRenewal?.minorUnits,
            figureEstimated = listPrice != null && listPrice.minorUnits > 0,
            changes = BriefingChanges(
                becameDormant = BriefingAmount(
                    dormantSeats.size,
                    dormantLines.values.mapNotNull { it.monthlyMinor }.takeIf { it.isNotEmpty() }?.sum(),
                    unpricedDormantSeats,
                    dormantLines.values.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
                ),
                returnedToActivity = transitions?.returnedToActivity?.count { it !in i.ignoredSeats } ?: 0,
                released = BriefingAmount(
                    otherReleases.size,
                    otherReleases.mapNotNull { it.monthlyMinor }.takeIf { it.isNotEmpty() }?.sum(),
                    otherReleases.filter { it.monthlyMinor == null }.map { it.seatId }.toSet().size,
                    otherReleases.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
                ),
                newUsers = created.count { it.kind == FindingKind.NEW_USER },
                usersGone = created.count { it.kind == FindingKind.USER_GONE },
                // "New" only where the previous scan could see the situation and did not ([FindingProducers]):
                // a finding row created now may only mean the first scan, or a first one that could read it.
                // Ruling 212: said once. The log states the grants when it read every admin-access name and accounts for them.
                newAdminRoles = newAdminRoles(created.count { it.kind == FindingKind.ADMIN_ROLE && it.newSinceLastScan }, i.adminLog),
                newOutsideForwarding = created.count { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE && it.newSinceLastScan },
                nowCountedActive = transitions?.nowCountedActive?.count { it !in i.ignoredSeats } ?: 0,
            ),
            proposals = proposals,
            openProposalCount = ranked.size,
            watch = BriefingWatch(
                atRiskBeforeRenewal = amount(open.filter { it.kind == FindingKind.AT_RISK_BEFORE_RENEWAL }, i.summary.currency),
                neverUsedInGrace = open.count { it.kind == FindingKind.NEVER_USED_LICENCE },
                neverUsedNeverSignedIn = open.filter { it.kind == FindingKind.NEVER_USED_LICENCE && it.details["neverSignedIn"] == true }
                    .mapNotNull { it.subjectId }.toSet().size,
                withoutTwoSv = open.count { it.kind == FindingKind.NO_2SV },
                adminRoles = open.count { it.kind == FindingKind.ADMIN_ROLE },
                daysToRenewal = i.renewalDate?.let { java.time.temporal.ChronoUnit.DAYS.between(i.today, it) }?.takeIf { it >= 0 },
            ),
            sample = i.sample,
            unknownSeats = i.summary.unknownSeatCount,
            degradedSeats = i.degradedSeats,
            idleSuspended = i.summary.licensedSuspendedSeatCount,
            cameOnWithSubscription = i.cameOnWithSubscription,
            done = i.actionsWindowStart?.let {
                BriefingDoneBuilder.build(i.actionsSince, it, i.zone, i.now, isAddOn = { a -> a.proposalId in i.addOnReleaseIds }) { a ->
                    doneFigure(i.doneProposals[a.proposalId], i.summary.currency)
                }
            }
                ?: BriefingDone.NONE,
            openProposalsMonthlyMinor = ranked.takeIf { r -> r.all { it.monthlyMinor != null && (it.currency == null || it.currency == i.summary.currency) } }
                ?.takeIf { it.isNotEmpty() }?.sumOf { it.monthlyMinor!! },
            adminLog = i.adminLog,
            flagged = i.flagged,
            // Spec §5.6: the sample never has it.
            scheduled = if (i.sample) BriefingScheduled.NONE else scheduled(i.scheduled, i.now, i.skuNames),
            drive = i.drive,
            alerts = i.alerts,
        )
        // Quiet: a weekly (not the first, not the sample) with nothing the reader has not already been told. CHANGES compares
        // only the last two scans, so it must reach back to the previous briefing: after a scan in between, an empty change
        // set says nothing about what moved before that scan. A week with an ADMIN_LOG, FLAGGED or DRIVE_SHARING part is never quiet (spec 2026-11-19 §2.2, 2026-11-20 §4.2, 2026-11-21 §6.3).
        val previous = i.previousBriefingAt
        val reachesBack = previous != null && (change == null || !change.from.startedAt.isAfter(previous))
        // Nor one with a SCHEDULED part (scheduled actions spec §5.6).
        val quiet = !i.sample && reachesBack && facts.changes.empty && facts.done.empty && facts.adminLog.empty && facts.flagged.empty && facts.scheduled.empty && facts.drive.empty && facts.alerts.empty &&
            ranked.none { it.createdAt.isAfter(previous) } && !(facts.watch.daysToRenewal != null && facts.watch.daysToRenewal <= 30)
        return if (quiet) facts.copy(quiet = true, quietSince = previous!!.atZone(i.zone).toLocalDate()) else facts
    }

    /** Spec §5.6: the holds a scheduled row waits on the admin for. */
    private val HELD_FOR_ADMIN = setOf(HoldReason.SCHEDULE_MISSED, HoldReason.PLAN_CHANGED, HoldReason.NOT_PAID)

    /**
     * Scheduled actions spec §5.6: of [rows] (scheduled approvals only waiting), those held for the admin by hold, and those not
     * held that are due from [now] to 7 days after it; the rows named, held first, then by due time. Anything without a schedule
     * or no longer approved is not one.
     */
    fun scheduled(rows: List<Proposal>, now: Instant, skuNames: Map<String, String>): BriefingScheduled {
        val waiting = rows.filter { it.state == ProposalState.APPROVED && it.schedule != null }
        val held = waiting.filter { it.holdReason in HELD_FOR_ADMIN }.sortedWith(compareBy({ it.schedule!!.dueAt }, { it.id }))
        val week = now.plus(java.time.Duration.ofDays(7))
        val due = waiting.filter { it.holdReason !in HELD_FOR_ADMIN && !it.schedule!!.dueAt.isBefore(now) && it.schedule.dueAt.isBefore(week) }
            .sortedWith(compareBy({ it.schedule!!.dueAt }, { it.id }))
        val named = held + due
        return BriefingScheduled(
            dueThisWeek = due.size,
            firstDue = due.firstOrNull()?.schedule?.scheduledFor,
            missed = held.count { it.holdReason == HoldReason.SCHEDULE_MISSED },
            planChanged = held.count { it.holdReason == HoldReason.PLAN_CHANGED },
            notPaid = held.count { it.holdReason == HoldReason.NOT_PAID },
            allReleases = named.all { it.kind == ProposalKind.RELEASE_LICENCE },
            rows = named.map {
                BriefingScheduledRow(it.id, it.skuId?.let(skuNames::get), it.schedule!!.scheduledFor, it.kind, it.holdReason in HELD_FOR_ADMIN)
            },
        )
    }

    /** CHANGES' "new admin roles", unless the admin log says them (ruling 212). */
    fun newAdminRoles(newRoles: Int, log: BriefingAdminLog): Int = if (log.adminAccessRead && log.adminGrants >= newRoles) 0 else newRoles

    /** A release's figure only in the facts' [currency]: nothing is ever converted, so any other is unpriced here. */
    private fun doneFigure(p: Proposal?, currency: Currency): DoneFigure? =
        p?.monthlyMinor?.takeIf { p.currency == currency }?.let { DoneFigure(it, p.provenance == PriceProvenance.LIST_PRICE_ESTIMATE) }

    /** What a seat rule covers beside the idle pair: the watch list's licence lines. */
    private val LICENCE_KINDS = FindingKind.IDLE_KINDS + setOf(FindingKind.NEVER_USED_LICENCE, FindingKind.AT_RISK_BEFORE_RENEWAL)

    /** False only when the finding says it lists no licence. */
    private val Finding.holdsLicence: Boolean get() = (details["skuIds"] as? List<*>)?.isNotEmpty() ?: true

    private val Finding.newSinceLastScan: Boolean get() = details["newSinceLastScan"] == true

    /** A finding keeps its scan's figure until the next scan, so one in another [currency] (declared since) is counted as unpriced, never summed. */
    private fun amount(fs: List<Finding>, currency: Currency): BriefingAmount {
        val priced = fs.filter { it.monthlyMinor != null && it.currency == currency }
        return BriefingAmount(
            count = fs.size,
            monthlyMinor = priced.takeIf { it.isNotEmpty() }?.sumOf { it.monthlyMinor!! },
            unpricedCount = fs.size - priced.size,
            estimated = priced.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
        )
    }

    /** "1 Business Standard seat, no activity for 94 days": never an address. */
    fun describe(kind: ProposalKind, skuName: String?, days: Int?): String = when (kind) {
        ProposalKind.RELEASE_LICENCE -> "Release ${aLicence(skuName)}" + (days?.let { " on a seat with no activity for $it days" } ?: "")
        ProposalKind.SUSPEND_USER -> "Suspend an account" + (days?.let { " with no activity for $it days" } ?: "")
        ProposalKind.UNSUSPEND_USER -> "Unsuspend an account"
        ProposalKind.REASSIGN_LICENCE -> "Re-assign ${aLicence(skuName)}"
        ProposalKind.REVIEW -> "Review in the Admin console"
        ProposalKind.TRANSFER_DATA -> "Transfer a leaver's files"
    }

    /** "a Business Standard licence", "an AppSheet Enterprise Standard licence", "a licence" (E2E D2). */
    private fun aLicence(skuName: String?) = skuName?.let { "${ProposalText.article(it)} $it licence" } ?: "a licence"
}
