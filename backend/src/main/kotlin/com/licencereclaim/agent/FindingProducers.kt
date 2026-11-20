package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnTreatment
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.hygiene.SeatHygiene
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.security.RiskyUnit
import com.licencereclaim.security.RoleText
import com.licencereclaim.security.SecurityFacts
import com.licencereclaim.security.SettingsAudit
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/** An AI add-on seat with no Gemini activity in Workspace apps, with its declared cost if any. */
data class UnusedAiAddon(val seatId: UUID, val skuId: String, val monthlyMinor: Long?, val provenance: PriceProvenance)
data class SharedMailboxSeat(val seatId: UUID, val monthlyMinor: Long?, val provenance: PriceProvenance)
data class EditionOversized(val current: String, val target: String, val seats: Int, val monthlyMinor: Long?, val provenance: PriceProvenance?) {
    init { require((monthlyMinor == null) == (provenance == null)) { "a figure needs a provenance, and only a figure" } }
}
data class UnassignedSummary(val seats: Int, val monthlyMinor: Long?, val provenance: PriceProvenance?) {
    init { require((monthlyMinor == null) == (provenance == null)) { "a figure needs a provenance, and only a figure" } }
}

/**
 * A departed seat's licence cost as the previous finished scan priced it. The provenance is that
 * scan's; the currency is the tenant's, because every kept scan is repriced on a currency change.
 */
data class SeatCost(val monthlyMinor: Long?, val provenance: PriceProvenance?) {
    init { require((monthlyMinor == null) == (provenance == null)) { "a figure needs a provenance, and only a figure" } }
}

/**
 * Everything the producers read for one finished scan. All of it is stored scan output
 * ([FindingInputsLoader] loads it); nothing here is read from Google at production time.
 */
data class FindingInputs(
    val currency: Currency,
    val verdicts: List<DormancyVerdict>,
    val savingsLines: List<PricedLicence>,
    /** Licence lines for seats that are ACTIVE and therefore have no savings_line, priced the same way the brief prices them. */
    val activePricedLines: List<PricedLicence>,
    val neverUsedSeatSkus: Map<UUID, Set<String>>,
    val atRiskBeforeRenewalSeatIds: Set<UUID>,
    val unusedAiAddons: List<UnusedAiAddon>,
    val hygiene: List<SeatHygiene>,
    val hygieneFetched: Boolean,
    /** Seat → outside destination domain, for seats that forward mail out of the domain. */
    val forwardingBySeat: Map<UUID, String>,
    val sharedMailboxSeats: List<SharedMailboxSeat>,
    val editionOversized: EditionOversized?,
    val unassigned: UnassignedSummary?,
    val currentSeatIds: Set<UUID>,
    /** Seats the previous finished scan judged; null on a tenant's first finished scan. */
    val previousSeatIds: Set<UUID>?,
    /** For USER_GONE: what the departed seat's licences cost in the previous scan. */
    val releasedLicenceValueBySeat: Map<UUID, SeatCost>,
    /**
     * Seats the previous finished scan saw holding an admin role; null when there is no previous
     * finished scan or it could not read the hygiene report. Null means "new" cannot be claimed.
     */
    val previousAdminSeatIds: Set<UUID>?,
    /** Seats the previous finished scan saw forwarding outside; null as for [previousAdminSeatIds]. */
    val previousForwardingSeatIds: Set<UUID>?,
    /**
     * Kinds this scan could not see because the stage that reads them could not fetch its data:
     * their open findings stay open ([AgentScanHook]), since "not seen" is not "gone".
     */
    val unavailableKinds: Set<FindingKind>,
    /** Seats the Directory lists as archived: still there, with no verdict, so neither gone nor, when they come back, new. */
    val archivedSeatIds: Set<UUID> = emptySet(),
    /** Seats first seen before the previous finished scan started: one with no verdict in it was there and not judged (archived), so it is not new now. */
    val seenBeforePreviousScan: Set<UUID> = emptySet(),
    /** When this scan started: what a sign-in's age is measured from. Null, no age is claimed. */
    val scannedAt: Instant? = null,
    /** What this scan's leaver check read, per seat ([com.licencereclaim.scan.LeaverStage]). A seat not here is unknown, never zero. */
    val leaverStorageMb: Map<UUID, Long> = emptyMap(),
    /** The previous finished scan's start date, in the tenant's time zone: a seat it judged was still there then. Null, no date is claimed. */
    val previousScanStartedOn: LocalDate? = null,
    /** Spec 2026-11-19 (admin log) §2.5: the tenant-zone date of the latest admin-access grant to a seat new on this scan. */
    val adminGrantedOn: Map<UUID, LocalDate> = emptyMap(),
    /** Spec §3.3: the tenant-zone date of the latest `DELETE_USER` of a seat in this scan's view of the log. */
    val deletedOn: Map<UUID, LocalDate> = emptyMap(),
    /** Seats whose [FindingKind.SUPER_ADMIN_NOT_SIGNING_IN] this scan could not judge ([FindingProducers.signInUnknownSeats]): their open findings stay open, as [unavailableKinds] does for a whole kind. */
    val signInUnknownSeats: Set<UUID> = emptySet(),
    /** The tenant's zone: the day a date in a finding is stated in. */
    val zone: ZoneId = ZoneOffset.UTC,
    /** Spec 2026-11-19 §2: what this scan read of each seat's first sign-in ([com.licencereclaim.persistence.ScanResultRepository.signInFacts]). */
    val signInFacts: Map<UUID, com.licencereclaim.persistence.SignInFact> = emptyMap(),
    /** Spec 2026-11-19 §3: this scan's add-on lines; empty when the read did not run (the kind is then in [unavailableKinds]). */
    val addOnLicences: List<com.licencereclaim.persistence.AddOnLicenceRecord> = emptyList(),
    /** Products this scan could not read, or Google said it could not (400/404): their open findings stay open ([AgentScanHook]). */
    val addOnUnreadProducts: Set<String> = emptySet(),
    /**
     * Settings audit spec §1.5, §2: this scan's security reads with the seats they are counted over. Null when the security-reads
     * gate is off for the tenant or the scan stored no row: no settings finding is made, and [unavailableKinds] keeps the open ones.
     */
    val security: com.licencereclaim.security.SecurityFacts? = null,
)

/** Pure. One candidate per situation; the writer matches them to stored findings (spec §2.1). */
object FindingProducers {
    /** A super admin whose last sign-in is older than this is worth a test of the sign-in. */
    const val SUPER_ADMIN_SIGN_IN_DAYS = 90L

    fun produce(i: FindingInputs): List<FindingCandidate> = buildList {
        val linesBySeat = (i.savingsLines + i.activePricedLines).groupBy { it.seatId }
        val verdictBySeat = i.verdicts.associateBy { it.seatId }
        for (v in i.verdicts) {
            if (v.state != DormancyState.DORMANT) continue
            val lines = linesBySeat[v.seatId].orEmpty()
            if (v.suspended && lines.isEmpty()) continue
            val kind = if (v.suspended) FindingKind.SUSPENDED_STILL_LICENSED else FindingKind.DORMANT_SEAT
            val usedMb = i.leaverStorageMb[v.seatId]?.takeIf { v.suspended }?.let { mapOf("usedMb" to it) }.orEmpty()
            val neverSigned = if (kind == FindingKind.DORMANT_SEAT) signIn(v.seatId, i) else emptyMap()
            add(seatMoney(kind, v.seatId, null, lines, i.currency, v.confidence, mapOf("daysInactive" to v.daysInactive, "determiningSignal" to v.determiningSignal) + usedMb + neverSigned))
        }
        for ((seat, skus) in i.neverUsedSeatSkus.toSortedMap()) {
            val conf = verdictBySeat[seat]?.confidence ?: Confidence.DEGRADED
            for (sku in skus.sorted()) {
                add(seatMoney(FindingKind.NEVER_USED_LICENCE, seat, sku, linesBySeat[seat].orEmpty().filter { it.skuId == sku }, i.currency, conf, signIn(seat, i)))
            }
        }
        for (seat in i.atRiskBeforeRenewalSeatIds.sorted()) {
            val conf = verdictBySeat[seat]?.confidence ?: Confidence.DEGRADED
            add(seatMoney(FindingKind.AT_RISK_BEFORE_RENEWAL, seat, null, linesBySeat[seat].orEmpty(), i.currency, conf, mapOf("projection" to true)))
        }
        for (ai in i.unusedAiAddons.sortedWith(compareBy({ it.seatId }, { it.skuId }))) {
            add(FindingCandidate(FindingKind.UNUSED_AI_ADDON, SubjectType.SEAT, ai.seatId, ai.skuId, ai.monthlyMinor, ai.monthlyMinor?.let { i.currency }, ai.monthlyMinor?.let { ai.provenance }, Confidence.HIGH))
        }
        for (m in i.sharedMailboxSeats.sortedBy { it.seatId }) {
            add(FindingCandidate(FindingKind.SHARED_MAILBOX_ON_PAID_SEAT, SubjectType.SEAT, m.seatId, null, m.monthlyMinor, m.monthlyMinor?.let { i.currency }, m.monthlyMinor?.let { m.provenance }, Confidence.HIGH))
        }
        i.editionOversized?.let { e ->
            add(FindingCandidate(FindingKind.EDITION_OVERSIZED, SubjectType.DOMAIN, null, null, e.monthlyMinor, e.monthlyMinor?.let { i.currency }, e.monthlyMinor?.let { e.provenance }, Confidence.HIGH,
                mapOf("current" to e.current, "target" to e.target, "seats" to e.seats)))
        }
        i.unassigned?.takeIf { it.seats > 0 }?.let { u ->
            add(FindingCandidate(FindingKind.UNASSIGNED_SEAT, SubjectType.DOMAIN, null, null, u.monthlyMinor, u.monthlyMinor?.let { i.currency }, u.monthlyMinor?.let { u.provenance }, Confidence.HIGH, mapOf("seats" to u.seats)))
        }
        for ((seat, domain) in i.forwardingBySeat.toSortedMap()) {
            add(FindingCandidate(FindingKind.MAIL_FORWARDED_OUTSIDE, SubjectType.SEAT, seat, null, null, null, null, Confidence.HIGH,
                mapOf("destinationDomain" to domain, "newSinceLastScan" to newSince(seat, i.previousForwardingSeatIds))))
        }
        val roleNames = i.security?.takeIf { it.view.scan.roles == com.licencereclaim.persistence.SecurityReadStatus.READ }?.let { s ->
            RoleText.bySeat(s.view.roles, s.view.orgUnits.associate { it.id to it.path }, i.zone)
        }
        if (i.hygieneFetched) {
            for (h in i.hygiene.sortedBy { it.seatId }) {
                if (h.suspended || h.archived || !h.inReport) continue
                if (h.twoSvEnrolled == false) add(FindingCandidate(FindingKind.NO_2SV, SubjectType.SEAT, h.seatId, null, null, null, null, Confidence.HIGH, mapOf("enforced" to h.twoSvEnforced)))
                if (h.admin == true) {
                    val isNew = newSince(h.seatId, i.previousAdminSeatIds)
                    val granted = i.adminGrantedOn[h.seatId]?.takeIf { isNew }?.let { mapOf("grantedOn" to it.toString()) }.orEmpty()
                    // Ruling 391: the roles read names the roles of a seat the Directory flags; it never makes or unmakes an admin here.
                    val names = roleNames?.get(h.seatId)?.let { mapOf("roleNames" to it) }.orEmpty()
                    add(FindingCandidate(FindingKind.ADMIN_ROLE, SubjectType.SEAT, h.seatId, null, null, null, null, Confidence.HIGH,
                        mapOf("adminRoles" to h.adminRoles, "newSinceLastScan" to isNew) + granted + names))
                }
                if ((h.authorizedApps ?: 0) > 0) add(FindingCandidate(FindingKind.THIRD_PARTY_APP, SubjectType.SEAT, h.seatId, null, null, null, null, Confidence.HIGH, mapOf("authorizedApps" to h.authorizedApps)))
            }
            addAll(superAdminContinuity(i))
        }
        // Spec 2026-11-19 §3: an add-on held by a seat that is suspended, archived or DORMANT on this scan, never an inventory
        // product. Not an idle kind: the headline figure does not move. Archived seats have no verdict; the Directory says so.
        // A suspended seat with an ACTIVE verdict gets one too (ruling 186); whether it is proposed for release is ProposalRules'.
        for (h in i.addOnLicences.sortedWith(compareBy({ it.seatId }, { it.skuId }))) {
            if (AddOnProducts.treatment(h.productId, h.skuId) == AddOnTreatment.INVENTORY) continue
            val v = verdictBySeat[h.seatId]
            val (holder, confidence) = when {
                v == null && h.seatId in i.archivedSeatIds -> "ARCHIVED" to Confidence.HIGH
                v?.suspended == true -> "SUSPENDED" to Confidence.HIGH
                v?.state == DormancyState.DORMANT -> "DORMANT" to v.confidence
                else -> continue
            }
            val details = buildMap<String, Any?> {
                put("productId", h.productId)
                put("skuName", h.skuName)
                put("holder", holder)
                if (holder == "DORMANT") put("daysInactive", v?.daysInactive)
            }
            val minor = h.monthlyAmountMinor
            add(FindingCandidate(FindingKind.ADDON_ON_IDLE_SEAT, SubjectType.SEAT, h.seatId, h.skuId, minor, minor?.let { i.currency }, minor?.let { h.provenance }, confidence, details))
        }
        i.security?.let { addAll(settings(it, i)) }
        i.previousSeatIds?.let { previous ->
            for (seat in (i.currentSeatIds - previous - i.seenBeforePreviousScan).sorted()) {
                add(FindingCandidate(FindingKind.NEW_USER, SubjectType.SEAT, seat, null, null, null, null, Confidence.HIGH))
            }
            for (seat in (previous - i.currentSeatIds - i.archivedSeatIds).sorted()) {
                val cost = i.releasedLicenceValueBySeat[seat]
                add(FindingCandidate(FindingKind.USER_GONE, SubjectType.SEAT, seat, null, cost?.monthlyMinor, cost?.monthlyMinor?.let { i.currency }, cost?.provenance, Confidence.HIGH,
                    i.previousScanStartedOn?.let { mapOf("goneAfter" to it.toString()) }.orEmpty() +
                        // Ruling 268: only a deletion on or after the day the seat was last seen is this departure's.
                        i.deletedOn[seat]?.takeIf { d -> i.previousScanStartedOn?.let { !d.isBefore(it) } ?: true }
                            ?.let { mapOf("deletedOn" to it.toString()) }.orEmpty()))
            }
        }
    }

    /**
     * Settings audit spec §1.5, §2 (rulings 380, 381, 383, 393): one DOMAIN finding per kind, no figure, from a check this scan
     * read fully. Raised for the units the check calls risky that hold an active seat, listed up to [SettingsAudit.MAX_UNITS]
     * with a count of the rest; a check not read fully makes no candidate (its open finding is kept by [FindingInputs.unavailableKinds]).
     * UNKNOWN never raises. Mail apps: a protocol on by an explicit policy that nobody in the unit used in the usage window,
     * only on a scan that read the mail-app keys. A role held by a group: one finding, members unknown.
     */
    private fun settings(s: SecurityFacts, i: FindingInputs): List<FindingCandidate> = buildList {
        fun units(list: List<RiskyUnit>, extra: (RiskyUnit) -> Map<String, Any?> = { emptyMap() }) = mapOf(
            "orgUnits" to list.take(SettingsAudit.MAX_UNITS).map { mapOf("path" to it.path, "activeUsers" to it.activeUsers, "viaException" to it.viaException) + extra(it) },
            "moreUnits" to (list.size - SettingsAudit.MAX_UNITS).coerceAtLeast(0),
        )
        fun add(kind: FindingKind, details: Map<String, Any?>) =
            add(FindingCandidate(kind, SubjectType.DOMAIN, null, null, null, null, null, Confidence.HIGH, details))

        for ((kind, check) in FindingKind.SETTING_CHECKS) {
            if (kind == FindingKind.SETTING_MAIL_APPS_UNUSED) continue
            val risky = SettingsAudit.riskyUnits(s, check)
            if (risky.isEmpty()) continue
            val details = units(risky).toMutableMap()
            if (kind == FindingKind.SETTING_2SV_NOT_ENFORCED) {
                // Ruling 529: the people counted are those of units not enforcing it themselves; a group or licence rule covers an unknown part.
                val whole = risky.filter { !it.viaException }.flatMap { it.seats }.toSet()
                details["people"] = whole.size
                if (i.hygieneFetched) details["notEnrolled"] = i.hygiene.count { it.seatId in whole && it.twoSvEnrolled == false }
            }
            add(kind, details)
        }
        val mail = SettingsAudit.unusedMailApps(s)
        if (mail.isNotEmpty()) {
            val protocols = mail.associate { (u, p) -> u.path to p }
            add(FindingKind.SETTING_MAIL_APPS_UNUSED, units(mail.map { it.first }) { mapOf("protocols" to protocols[it.path]) } + mapOf("days" to s.usageWindowDays))
        }
        if (s.view.scan.roles == com.licencereclaim.persistence.SecurityReadStatus.READ) {
            val groups = RoleText.groupAssignments(s.view.roles)
            if (groups.isNotEmpty()) {
                add(FindingKind.ADMIN_ROLE_VIA_GROUP, mapOf("roleNames" to groups.map { it.roleName }.distinct().sorted(), "assignments" to groups.size, "groups" to RoleText.groupCount(s.view.roles)))
            }
        }
    }

    /**
     * Whether the domain can still be administered if an account is lost. The Directory's flags, so a seat the usage
     * report left out counts; suspended and archived accounts cannot sign in, so they do not. An unknown flag on any
     * active seat could be a second super admin, so it means no claim. A sign-in Google has no date for is no claim either.
     */
    private fun superAdminContinuity(i: FindingInputs): List<FindingCandidate> = buildList {
        val active = i.hygiene.filter { !it.suspended && !it.archived }.sortedBy { it.seatId }
        val supers = active.filter { it.superAdmin == true }
        if (supers.size == 1 && active.all { it.superAdmin != null }) {
            add(FindingCandidate(FindingKind.SOLE_SUPER_ADMIN, SubjectType.DOMAIN, null, null, null, null, null, Confidence.HIGH))
        }
        val scannedAt = i.scannedAt ?: return@buildList
        for (h in supers) {
            val signedIn = h.lastSignInAt ?: continue
            if (Duration.between(signedIn, scannedAt).toDays() > SUPER_ADMIN_SIGN_IN_DAYS) {
                add(FindingCandidate(FindingKind.SUPER_ADMIN_NOT_SIGNING_IN, SubjectType.SEAT, h.seatId, null, null, null, null, Confidence.HIGH, mapOf("lastSignInOn" to signedIn.atZone(i.zone).toLocalDate().toString())))
            }
        }
    }

    /**
     * Whether the sole super admin finding cannot be judged: an active seat's flag is unknown, and it could be the one
     * that changes the answer. Two known active super admins settle it whatever the rest are, so a finding then resolves.
     */
    fun superAdminFlagUnknown(hygiene: List<SeatHygiene>): Boolean {
        val active = hygiene.filter { !it.suspended && !it.archived }
        return active.any { it.superAdmin == null } && active.count { it.superAdmin == true } < 2
    }

    /**
     * Active seats whose sign-in finding cannot be judged: the flag is unknown, or a super admin has no date Google gave or
     * no scan start to measure from. An ordinary account, or one that cannot sign in, is known not to be this finding.
     */
    fun signInUnknownSeats(hygiene: List<SeatHygiene>, scannedAt: Instant?): Set<UUID> =
        hygiene.filter { !it.suspended && !it.archived }
            .filter { it.superAdmin == null || (it.superAdmin == true && (it.lastSignInAt == null || scannedAt == null)) }
            .map { it.seatId }.toSet()

    /** True only when a previous scan could see the situation and did not: never claimed on a first scan or after a blind one. */
    private fun newSince(seat: UUID, previous: Set<UUID>?): Boolean = previous != null && seat !in previous

    /** Sums the priced lines; the provenance is LIST_PRICE_ESTIMATE if any line is, else ADMIN_DECLARED. */
    /** Spec 2026-11-19 §2: the never-signed-in facts for [seat], only when they hold; a supporting fact, never a verdict or a price. */
    private fun signIn(seat: UUID, i: FindingInputs): Map<String, Any?> {
        val fact = i.signInFacts[seat]?.takeIf { it.neverSignedIn } ?: return emptyMap()
        return if (fact.firstPasswordNeverSet) mapOf("neverSignedIn" to true, "firstPasswordNeverSet" to true) else mapOf("neverSignedIn" to true)
    }

    private fun seatMoney(
        kind: FindingKind, seat: UUID, sku: String?, lines: List<PricedLicence>, currency: Currency, confidence: Confidence,
        extra: Map<String, Any?> = emptyMap(),
    ): FindingCandidate {
        val priced = lines.filter { it.monthlyAmount != null }
        val total = priced.sumOf { it.monthlyAmount!!.minorUnits }.takeIf { priced.isNotEmpty() }
        val provenance = when {
            total == null -> null
            priced.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE } -> PriceProvenance.LIST_PRICE_ESTIMATE
            else -> PriceProvenance.ADMIN_DECLARED
        }
        return FindingCandidate(
            kind, SubjectType.SEAT, seat, sku, total, total?.let { currency }, provenance, confidence,
            extra + mapOf("skuIds" to lines.map { it.skuId }.sorted(),
                "lines" to lines.sortedBy { it.skuId }.map { l ->
                    mapOf("skuId" to l.skuId, "monthlyMinor" to l.monthlyAmount?.minorUnits, "provenance" to l.monthlyAmount?.let { l.provenance.name })
                },
                "unpricedSkuCount" to lines.count { it.monthlyAmount == null }),
        )
    }
}
