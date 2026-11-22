package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dns.DmarcStatus
import com.licencereclaim.dns.MailDnsGap
import com.licencereclaim.dns.MxStatus
import com.licencereclaim.dns.SpfStatus
import com.licencereclaim.google.RecoveryState
import com.licencereclaim.google.SignInState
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
    /** Spec 2026-11-20 §1.1: Google accepted the strength keys on this scan's hygiene report; false, no passkey claim either way. */
    val strengthRead: Boolean = false,
    /** Seats whose [FindingKind.ADMIN_NO_PASSKEY] this scan could not judge ([FindingProducers.strengthUnknownSeats]): their open findings stay open. */
    val strengthUnknownSeats: Set<UUID> = emptySet(),
    /** Spec §1.2, §2.2: what this scan asked about each admin seat; a seat not here was not asked. */
    val adminFacts: Map<UUID, com.licencereclaim.persistence.AdminAccountFact> = emptyMap(),
    /** The admin-account stage ran ([com.licencereclaim.persistence.AdminAccountScanRecord.fetched]); false, no recovery claim. */
    val adminAccountFetched: Boolean = false,
    /** Seats whose [FindingKind.SUPER_ADMIN_NO_RECOVERY] this scan could not judge ([FindingProducers.recoveryUnknownSeats]). */
    val recoveryUnknownSeats: Set<UUID> = emptySet(),
    /** Spec §3.3: this scan's look at the primary domain's mail DNS; null, the stage recorded nothing. */
    val mailDns: com.licencereclaim.persistence.MailDnsRecord? = null,
    /** Ruling 482: the `MAIL_DNS_GAP` finding open before this scan, whose gaps a look that cannot answer their record carries. */
    val openMailDnsGap: Finding? = null,
    /**
     * Settings audit spec §1.5, §2: this scan's security reads with the seats they are counted over. Null when the security-reads
     * gate is off for the tenant or the scan stored no row: no settings finding is made, and [unavailableKinds] keeps the open ones.
     */
    val security: com.licencereclaim.security.SecurityFacts? = null,
    /**
     * Drive sharing spec (2026-11-21) §6.1: this scan's Drive log read. Null when the gate is off for the tenant or the scan stored
     * no row: no `DRIVE_FILES_PUBLIC` is made, and [unavailableKinds] keeps the open ones.
     */
    val drive: com.licencereclaim.persistence.DriveSharingScanRecord? = null,
    /** The scan's per-owner rows, read only when [drive] was fetched. */
    val driveOwners: List<com.licencereclaim.persistence.DriveOwnerRow> = emptyList(),
    /** Seats whose `DRIVE_FILES_PUBLIC` this scan cannot resolve: not covered by the log (a SILENT or UNREAD SKU, or none known). */
    val driveUnknownSeats: Set<UUID> = emptySet(),
    /**
     * Mobile devices spec (2026-11-21) §5: this scan's device read. Null when the gate is off for the tenant or the scan stored no
     * row: no device finding is made, and [unavailableKinds] keeps the open ones.
     */
    val devices: com.licencereclaim.persistence.MobileDeviceScanRecord? = null,
    /** The scan's device rows, read only when [devices] was READ or PARTIAL. */
    val deviceRows: List<com.licencereclaim.persistence.MobileDeviceRow> = emptyList(),
    /** Ruling 1030: per device kind, seats whose finding this scan cannot resolve ([FindingProducers.deviceUnknownSeats]). */
    val deviceUnknownSeats: Map<FindingKind, Set<UUID>> = emptyMap(),
    /**
     * Groups audit spec (2026-11-21) §4: this scan's groups read. Null when the gate is off for the tenant or the scan stored no row:
     * no groups finding is made, and [unavailableKinds] keeps the open ones.
     */
    val groups: com.licencereclaim.groups.GroupsFacts? = null,
    /** Fix wave I-2 (ruling 978): the groups findings open before this scan, so a group this scan read as fixed is dropped from them. */
    val openGroupFindings: Map<FindingKind, Finding> = emptyMap(),
)

/**
 * Mobile devices spec §5: what a device finding records. [devices]: the devices the finding counts; [models]: up to three of
 * their models; [lastSyncOn]: the latest sync among them in the tenant's zone, null when none has one; [state]: the seat's
 * account state (SUSPENDED, ARCHIVED, ACTIVE); [atLeast]: the read stopped early, so "at least".
 */
data class DeviceFindingDetails(val devices: Int, val models: List<String>, val lastSyncOn: LocalDate?, val state: String, val atLeast: Boolean) {
    fun toMap(): Map<String, Any?> = buildMap {
        put("devices", devices)
        put("models", models)
        lastSyncOn?.let { put("lastSyncOn", it.toString()) }
        put("state", state)
        put("atLeast", atLeast)
    }

    companion object {
        fun of(f: Finding): DeviceFindingDetails? {
            val d = f.details
            return DeviceFindingDetails(
                devices = (d["devices"] as? Number)?.toInt()?.takeIf { it > 0 } ?: return null,
                models = (d["models"] as? List<*>)?.mapNotNull { it as? String }.orEmpty(),
                lastSyncOn = (d["lastSyncOn"] as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                state = d["state"] as? String ?: return null,
                atLeast = d["atLeast"] == true,
            )
        }
    }
}

/**
 * Drive sharing spec §6.1: what a `DRIVE_FILES_PUBLIC` finding records, counts and dates only (no file, no domain, no address).
 * [public], [published], [link]: files per kind (a file public and link-shared is in both); [open]: the distinct files still open
 * to anyone as far as Radar saw (`open_files`, ruling 700). [viaFolder], [folders]: of the files open to anyone (`open_via_folder`,
 * `open_folders`, ruling 722); null only in details stored before they existed. [ownFiles]: the seat owns some of the open files;
 * [sharedDrive]: it changed the sharing of open shared drive items.
 */
data class DriveFindingDetails(
    val open: Int,
    val public: Int,
    val published: Int,
    val link: Int,
    val restrictedAgain: Int,
    val viaFolder: Int?,
    val folders: Int?,
    val firstAt: Instant,
    val lastAt: Instant,
    val firstOn: LocalDate,
    val lastOn: LocalDate,
    val sharedDrive: Boolean,
    val ownFiles: Boolean,
    val atLeast: Boolean,
) {
    fun toMap(): Map<String, Any?> = buildMap {
        put("open", open)
        put("public", public)
        put("published", published)
        put("link", link)
        put("restrictedAgain", restrictedAgain)
        viaFolder?.let { put("viaFolder", it) }
        folders?.let { put("folders", it) }
        put("firstAt", firstAt.toString())
        put("lastAt", lastAt.toString())
        put("firstOn", firstOn.toString())
        put("lastOn", lastOn.toString())
        put("sharedDrive", sharedDrive)
        put("ownFiles", ownFiles)
        put("atLeast", atLeast)
    }

    companion object {
        /** The details a finding stored, or null when they cannot be read back (no review is then worded from them). */
        fun of(f: Finding): DriveFindingDetails? {
            val d = f.details
            fun int(k: String) = (d[k] as? Number)?.toInt()
            fun instant(k: String) = (d[k] as? String)?.let { runCatching { Instant.parse(it) }.getOrNull() }
            fun date(k: String) = (d[k] as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            return DriveFindingDetails(
                open = int("open") ?: return null,
                public = int("public") ?: return null, published = int("published") ?: return null, link = int("link") ?: return null,
                restrictedAgain = int("restrictedAgain") ?: 0, viaFolder = int("viaFolder"), folders = int("folders"),
                firstAt = instant("firstAt") ?: return null, lastAt = instant("lastAt") ?: return null,
                firstOn = date("firstOn") ?: return null, lastOn = date("lastOn") ?: return null,
                sharedDrive = d["sharedDrive"] == true, ownFiles = d["ownFiles"] != false, atLeast = d["atLeast"] == true,
            )
        }
    }
}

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
            if (i.strengthRead) addAll(adminNoPasskey(i))
        }
        if (i.adminAccountFetched) addAll(superAdminNoRecovery(i))
        mailDnsGap(i.mailDns, i.openMailDnsGap, (i.mailDns?.checkedAt ?: i.scannedAt)?.atZone(i.zone)?.toLocalDate(), i.zone)?.let(::add)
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
        addAll(drivePublic(i))
        addAll(devices(i))
        i.groups?.let { addAll(groups(it, i.openGroupFindings)) }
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
     * Groups audit spec §4 (rulings 952, 959, 961, 963): one DOMAIN finding per kind, no figure, from what this scan read, with
     * "at least" when the read did not see every group (its open finding is then kept open, and updated, by [FindingInputs.unavailableKinds]).
     * Open to the internet: anyone can join or see the conversations. Outside members: a group with a member outside the domain.
     * Owned by leavers: every owner is a suspended or archived seat. Anyone-can-post and no-owner groups raise nothing.
     */
    fun groups(g: com.licencereclaim.groups.GroupsFacts, open: Map<FindingKind, Finding> = emptyMap()): List<FindingCandidate> =
        com.licencereclaim.groups.GroupsFindings.evaluate(g, open).candidates


    /**
     * Drive sharing spec §6.1 (ruling 672): one SEAT finding per seat with a file open to anyone in the scan's 30 days, as the
     * owner (its SEAT row) or as the one who changed a shared drive item's sharing (its SHARED_DRIVE row). The test is
     * `open_files > 0` over the seat's rows together (ruling 700). Only from a fetched read; a read that left
     * one of the finding's names unfinished still raises from what it read, with "at least" (its open findings are kept open by
     * [FindingInputs.unavailableKinds]). Outside sharing and outside members raise nothing: Security and the briefing show them.
     */
    fun drivePublic(i: FindingInputs): List<FindingCandidate> {
        val scan = i.drive?.takeIf { it.fetched } ?: return emptyList()
        val atLeast = !driveFindingNamesRead(scan)
        val counted = setOf(com.licencereclaim.persistence.DriveOwnerKind.SEAT, com.licencereclaim.persistence.DriveOwnerKind.SHARED_DRIVE)
        return i.driveOwners.filter { it.kind in counted && it.seatId != null }.groupBy { it.seatId!! }.toSortedMap().mapNotNull { (seat, rows) ->
            val open = rows.sumOf { it.openFiles }
            if (open <= 0) return@mapNotNull null
            val exposed = rows.filter { it.openFiles > 0 }
            // Final review 2: dated by the open-to-anyone changes the finding counts, not by outside shares or restrictions on
            // the same rows; a row without open dates (none stored) falls back to its own.
            val firstAt = rows.mapNotNull { it.openFirstAt }.minOrNull() ?: rows.minOf { it.firstAt }
            val lastAt = rows.mapNotNull { it.openLastAt }.maxOrNull() ?: rows.maxOf { it.lastAt }
            val d = DriveFindingDetails(
                open = open,
                public = rows.sumOf { it.publicFiles }, published = rows.sumOf { it.publishedFiles }, link = rows.sumOf { it.linkFiles },
                restrictedAgain = rows.sumOf { it.restrictedAgain },
                viaFolder = rows.sumOf { it.openViaFolder }, folders = rows.sumOf { it.openFolders },
                firstAt = firstAt, lastAt = lastAt, firstOn = firstAt.atZone(i.zone).toLocalDate(), lastOn = lastAt.atZone(i.zone).toLocalDate(),
                sharedDrive = exposed.any { it.kind == com.licencereclaim.persistence.DriveOwnerKind.SHARED_DRIVE },
                ownFiles = exposed.any { it.kind == com.licencereclaim.persistence.DriveOwnerKind.SEAT },
                atLeast = atLeast,
            )
            FindingCandidate(FindingKind.DRIVE_FILES_PUBLIC, SubjectType.SEAT, seat, null, null, null, null, Confidence.HIGH, d.toMap())
        }
    }

    /**
     * Mobile devices spec §5 (rulings 1012, 1013): per seat, from a READ or PARTIAL read. `DEVICE_ON_LEAVER` for a SUSPENDED or
     * ARCHIVED seat with a device of known status not wiped or being wiped; `DEVICE_COMPROMISED` for an ACTIVE seat with a device
     * Google calls compromised and not wiped. An UNKNOWN status or flag never raises (ruling 1009).
     */
    fun devices(i: FindingInputs): List<FindingCandidate> {
        val scan = i.devices?.takeIf { it.shown } ?: return emptyList()
        val atLeast = scan.status == com.licencereclaim.persistence.MobileDeviceScanStatus.PARTIAL
        val gone = setOf(com.licencereclaim.google.DeviceStatus.WIPING, com.licencereclaim.google.DeviceStatus.WIPED, com.licencereclaim.google.DeviceStatus.UNKNOWN)
        fun details(rows: List<com.licencereclaim.persistence.MobileDeviceRow>, state: String) = DeviceFindingDetails(
            devices = rows.size,
            models = rows.mapNotNull { it.model }.distinct().take(MAX_DEVICE_MODELS),
            lastSyncOn = rows.mapNotNull { it.lastSyncAt }.maxOrNull()?.atZone(i.zone)?.toLocalDate(),
            state = state, atLeast = atLeast,
        ).toMap()
        return i.deviceRows.groupBy { it.seatId }.toSortedMap().flatMap { (seat, rows) ->
            val live = rows.filter { it.status !in gone }
            val state = rows.first().accountState
            buildList {
                if (state != com.licencereclaim.persistence.DeviceAccountState.ACTIVE && live.isNotEmpty()) {
                    add(FindingCandidate(FindingKind.DEVICE_ON_LEAVER, SubjectType.SEAT, seat, null, null, null, null, Confidence.HIGH, details(live, state.name)))
                }
                val compromised = live.filter { it.compromised == com.licencereclaim.google.DeviceCompromised.COMPROMISED }
                if (state == com.licencereclaim.persistence.DeviceAccountState.ACTIVE && compromised.isNotEmpty()) {
                    add(FindingCandidate(FindingKind.DEVICE_COMPROMISED, SubjectType.SEAT, seat, null, null, null, null, Confidence.HIGH, details(compromised, state.name)))
                }
            }
        }
    }

    /**
     * Ruling 1016: a scan whose device read is not READ (none, not granted, partial, refused, failed) cannot resolve a device kind.
     * Nor can a READ that listed no device at all (ruling 1008): Google lists nothing while mobile management is off, so an empty
     * list is not proof that a leaver's phone was wiped.
     */
    fun devicesUnavailable(scan: com.licencereclaim.persistence.MobileDeviceScanRecord?): Boolean =
        scan?.status != com.licencereclaim.persistence.MobileDeviceScanStatus.READ || scan.devicesSeen == 0 ||
            // Review I-1 (ruling 1029): Google listed devices but none matched a seat (no `email`, or only outside addresses).
            // Radar saw nobody's devices, so it cannot say any were wiped.
            scan.unmatchedDevices >= scan.devicesSeen

    /**
     * Review M-1 (ruling 1030): the seats whose `DEVICE_ON_LEAVER` this scan cannot resolve though the read was full, because one of
     * their devices has an UNKNOWN status: a spelling Radar stops recognising is never "wiped" (ruling 1009). The compromised kind is
     * judged per finding ([compromisedMayStillBe], ruling 1038).
     */
    fun deviceUnknownSeats(rows: List<com.licencereclaim.persistence.MobileDeviceRow>): Map<FindingKind, Set<UUID>> {
        val active = com.licencereclaim.persistence.DeviceAccountState.ACTIVE
        return mapOf(
            FindingKind.DEVICE_ON_LEAVER to rows.filter { it.accountState != active && it.status == com.licencereclaim.google.DeviceStatus.UNKNOWN }
                .map { it.seatId }.toSet(),
        )
    }

    /**
     * Re-review R-1 (ruling 1038): whether open `DEVICE_COMPROMISED` [f] cannot be resolved on this full read because one of its
     * seat's devices is not known either way (compromised flag or status UNKNOWN) and could be a device the finding counted. Radar
     * keeps no device id (ruling 1004), so the key is the model: an unknown device could be it when its model is among the models
     * the finding stored, when it reports no model, or when the finding stored no models or as many as it keeps (so it may have
     * counted more). A second phone of another model that merely reads "Undetected" no longer holds the finding open.
     */
    fun compromisedMayStillBe(f: Finding, rows: List<com.licencereclaim.persistence.MobileDeviceRow>): Boolean {
        val seat = f.subjectId ?: return false
        val unknown = rows.filter {
            it.seatId == seat && it.accountState == com.licencereclaim.persistence.DeviceAccountState.ACTIVE &&
                (it.status == com.licencereclaim.google.DeviceStatus.UNKNOWN || it.compromised == com.licencereclaim.google.DeviceCompromised.UNKNOWN)
        }
        if (unknown.isEmpty()) return false
        val models = DeviceFindingDetails.of(f)?.models.orEmpty()
        if (models.isEmpty() || models.size >= MAX_DEVICE_MODELS) return true
        return unknown.any { it.model == null || it.model in models }
    }

    const val MAX_DEVICE_MODELS = 3

    /** Spec §3.2: the finding's kinds are complete only when names 1, 3, 4, 6 and 7 were all read in full. */
    fun driveFindingNamesRead(scan: com.licencereclaim.persistence.DriveSharingScanRecord): Boolean =
        scan.fetched && scan.read.containsAll(com.licencereclaim.google.DriveLogEvents.FINDING_NAMES)

    /**
     * Ruling 673: whether this scan can neither find nor resolve `DRIVE_FILES_PUBLIC` for any seat: no row (the gate off, or none
     * stored), a read not fetched (refused, unread, the stage threw), or one of the finding's names not read in full.
     */
    fun driveUnavailable(scan: com.licencereclaim.persistence.DriveSharingScanRecord?): Boolean = scan == null || !driveFindingNamesRead(scan)

    /**
     * Spec §3.4, §6.1: the seats of [all] whose finding this scan cannot resolve. A seat is covered when it owns a file the read
     * counted (positive evidence: its SEAT row), or when every licence it holds is on a LOGGED or NO_SIGNAL SKU. A seat on a
     * SILENT or UNREAD SKU, on a SKU the coverage does not name, or with no licence at all is not covered: its absence is never
     * "none" (ruling 710).
     */
    fun driveUnknownSeats(
        all: Set<UUID>, coverage: Map<String, com.licencereclaim.persistence.SkuCoverage>, seatSkus: Map<UUID, List<String>>,
        owners: List<com.licencereclaim.persistence.DriveOwnerRow>,
    ): Set<UUID> {
        val known = setOf(com.licencereclaim.persistence.SkuCoverage.LOGGED, com.licencereclaim.persistence.SkuCoverage.NO_SIGNAL)
        val owning = owners.filter { it.kind == com.licencereclaim.persistence.DriveOwnerKind.SEAT }.mapNotNull { it.seatId }.toSet()
        return all.filterNot { seat ->
            seat in owning || seatSkus[seat].orEmpty().let { skus -> skus.isNotEmpty() && skus.all { coverage[it] in known } }
        }.toSet()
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

    /**
     * Spec 2026-11-20 §1.3 (ruling 404): an active admin whose passkey and security key counts are both known to be zero, and
     * whose 2SV is not known to be off (that admin already has [FindingKind.NO_2SV]: one card for one account), nor known not to
     * protect it (ruling 474: Security already says "Not protected by 2-step verification" for that admin). The phone-code
     * date only from a sign-in log read for that admin (READ or PARTIAL: a method seen is positive evidence).
     */
    private fun adminNoPasskey(i: FindingInputs): List<FindingCandidate> =
        i.hygiene.filter { !it.suspended && !it.archived && it.admin == true && it.twoSvEnrolled != false && it.twoSvProtected != false && it.passkeysEnrolled == 0 && it.securityKeys == 0 }
            .sortedBy { it.seatId }
            .map { h ->
                val fact = i.adminFacts[h.seatId]?.takeIf { it.signInState == SignInState.READ || it.signInState == SignInState.PARTIAL }
                val phoneOn = fact?.phoneCodeAt?.atZone(i.zone)?.toLocalDate()
                FindingCandidate(FindingKind.ADMIN_NO_PASSKEY, SubjectType.SEAT, h.seatId, null, null, null, null, Confidence.HIGH,
                    buildMap {
                        put("superAdmin", h.superAdmin)
                        put("twoSvProtected", h.twoSvProtected)
                        if (phoneOn != null) put("phoneCodeOn", phoneOn.toString())
                    })
            }

    /**
     * Active admin seats whose [FindingKind.ADMIN_NO_PASSKEY] cannot be judged: the admin flag is unknown, or neither count is
     * known above zero while one of them is unknown. A key known enrolled, both counts zero, 2SV known off or known not to
     * protect the account (ruling 474), an ordinary account or one that cannot sign in is known either way.
     */
    fun strengthUnknownSeats(hygiene: List<SeatHygiene>): Set<UUID> =
        hygiene.filter { !it.suspended && !it.archived }
            .filter { h ->
                if (h.admin == false || h.twoSvEnrolled == false || h.twoSvProtected == false) return@filter false
                val keyKnown = (h.passkeysEnrolled ?: 0) > 0 || (h.securityKeys ?: 0) > 0
                val bothZero = h.passkeysEnrolled == 0 && h.securityKeys == 0
                h.admin == null || (!keyKnown && !bothZero)
            }
            .map { it.seatId }.toSet()

    /** Spec §2.2 (ruling 412): a super admin the stage asked about, with a read answer that neither a recovery email nor a phone is set. */
    private fun superAdminNoRecovery(i: FindingInputs): List<FindingCandidate> =
        i.adminFacts.values.filter { it.recoveryState == RecoveryState.READ && it.recoveryEmailSet == false && it.recoveryPhoneSet == false }
            .sortedBy { it.seatId }
            .map { FindingCandidate(FindingKind.SUPER_ADMIN_NO_RECOVERY, SubjectType.SEAT, it.seatId, null, null, null, null, Confidence.HIGH) }

    /**
     * Active seats whose [FindingKind.SUPER_ADMIN_NO_RECOVERY] cannot be judged: a super admin (or a seat whose flag is unknown)
     * without a read recovery answer, because the read failed or the seat was past the cap. An ordinary account or one that
     * cannot sign in is known not to be this finding.
     */
    fun recoveryUnknownSeats(hygiene: List<SeatHygiene>, facts: Map<UUID, com.licencereclaim.persistence.AdminAccountFact>): Set<UUID> =
        hygiene.filter { !it.suspended && !it.archived && it.superAdmin != false }
            .filter { facts[it.seatId]?.recoveryState != RecoveryState.READ }
            .map { it.seatId }.toSet()

    /** Spec §3.3 (ruling 417): the definite failures of one look at the mail DNS, in the order the review states them. */
    fun mailDnsGaps(r: com.licencereclaim.persistence.MailDnsRecord): List<MailDnsGap> = listOfNotNull(
        MailDnsGap.MX_NONE.takeIf { r.mx == MxStatus.NONE },
        MailDnsGap.SPF_NONE.takeIf { r.spf == SpfStatus.NONE },
        MailDnsGap.SPF_MULTIPLE.takeIf { r.spf == SpfStatus.MULTIPLE },
        MailDnsGap.SPF_PASS_ALL.takeIf { r.spf == SpfStatus.PASS_ALL },
        MailDnsGap.DMARC_NONE.takeIf { r.dmarc == DmarcStatus.NONE },
        MailDnsGap.DMARC_MULTIPLE.takeIf { r.dmarc == DmarcStatus.MULTIPLE },
        MailDnsGap.DMARC_INVALID.takeIf { r.dmarc == DmarcStatus.INVALID },
    )

    /**
     * One domain finding when the look found at least one definite failure; never from an unknown answer. Ruling 482: a gap the
     * [open] finding recorded whose record this look could not answer is carried in `gapsUnknown` with the day it was last seen;
     * one whose record was answered without it is gone. Each gap this look found is dated [seenOn].
     */
    private fun mailDnsGap(r: com.licencereclaim.persistence.MailDnsRecord?, open: Finding?, seenOn: LocalDate?, zone: ZoneId): FindingCandidate? {
        if (r == null || !r.fetched) return null
        val gaps = mailDnsGaps(r).takeIf { it.isNotEmpty() } ?: return null
        val carried = open?.let(MailDnsReview::recorded).orEmpty().filter { it !in gaps && !MailDnsReview.answered(MailDnsReview.record(it), r) }
        val seen = gaps.mapNotNull { g -> seenOn?.let { g.name to it.toString() } } + carried.map { g -> g.name to MailDnsReview.seenOn(open!!, g, zone).toString() }
        return FindingCandidate(FindingKind.MAIL_DNS_GAP, SubjectType.DOMAIN, null, null, null, null, null, Confidence.HIGH,
            buildMap {
                put("domain", r.domain)
                put("mx", r.mx?.name)
                put("spf", r.spf?.name)
                put("dmarc", r.dmarc?.name)
                put("dkim", r.dkim?.name)
                put("dmarcPolicy", r.dmarcPolicy)
                put("dmarcFoundAt", r.dmarcFoundAt)
                put(MailDnsReview.GAPS, gaps.map { it.name })
                if (carried.isNotEmpty()) put(MailDnsReview.GAPS_UNKNOWN, carried.map { it.name })
                if (seen.isNotEmpty()) put(MailDnsReview.GAPS_SEEN_ON, seen.toMap())
                (r.details["spfCount"] as? Number)?.let { put("spfCount", it.toInt()) }
            })
    }

    /**
     * Ruling 419: whether this scan can neither find nor resolve [FindingKind.MAIL_DNS_GAP]: no look recorded, a look that did
     * not run, or one with no gap while MX, SPF or DMARC went unanswered. A look with a gap produces its finding, so it is seen.
     */
    fun mailDnsUnavailable(r: com.licencereclaim.persistence.MailDnsRecord?): Boolean {
        if (r == null || !r.fetched) return true
        if (mailDnsGaps(r).isNotEmpty()) return false
        return r.mx == null || r.mx == MxStatus.UNKNOWN || r.spf == null || r.spf == SpfStatus.UNKNOWN || r.dmarc == null || r.dmarc == DmarcStatus.UNKNOWN
    }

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
