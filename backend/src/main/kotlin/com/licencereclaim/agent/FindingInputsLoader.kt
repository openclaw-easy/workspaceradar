package com.licencereclaim.agent

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.insight.AtRiskProjector
import com.licencereclaim.insight.InsightPricing
import com.licencereclaim.persistence.AiScanRecord
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.ForwardingRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.LeaverStorageRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.EditionFit
import com.licencereclaim.savings.EditionFitState
import com.licencereclaim.scan.DomainLicenceService
import com.licencereclaim.scan.EditionFitService
import com.licencereclaim.scan.SharedMailboxService
import org.springframework.stereotype.Component

/**
 * Loads everything [FindingProducers] reads for one finished scan, from that scan's stored
 * results only (no Google call). At-risk ids are computed exactly as the brief's loader does.
 */
@Component
class FindingInputsLoader(
    private val results: ScanResultRepository,
    private val jobs: ScanJobRepository,
    private val seats: SeatRepository,
    private val aiSeats: AiSeatRepository,
    private val hygiene: HygieneRepository,
    private val leaverStorage: LeaverStorageRepository,
    private val forwarding: ForwardingRepository,
    private val sharedMailboxes: SharedMailboxService,
    private val editionFit: EditionFitService,
    private val domainLicences: DomainLicenceService,
    private val calendar: BusinessCalendar,
    private val pricing: InsightPricing,
    private val addOns: com.licencereclaim.persistence.AddOnRepository,
    private val adminLogs: com.licencereclaim.adminlog.AdminLogReader,
    private val adminAccounts: com.licencereclaim.persistence.AdminAccountRepository,
    private val mailDns: com.licencereclaim.persistence.MailDnsRepository,
    private val findings: com.licencereclaim.persistence.FindingRepository,
    private val securityReads: com.licencereclaim.persistence.SecurityReadRepository,
    private val gates: com.licencereclaim.config.FeatureGates,
    private val driveSharing: com.licencereclaim.persistence.DriveSharingRepository,
    /** Mobile devices spec §5; null: not wired (a test), no device finding. */
    private val mobileDevices: com.licencereclaim.persistence.MobileDeviceRepository? = null,
    /** Groups audit spec §4. Null: not wired (a test), read as the gate off. */
    private val groupsAudit: com.licencereclaim.persistence.GroupsAuditRepository? = null,
) {
    fun load(tenant: Tenant, job: ScanJob): FindingInputs {
        val verdicts = results.verdicts(tenant.id, job.id)
        val lines = results.savingsLines(tenant.id, job.id)
        val today = calendar.today()
        val atRisk = verdicts.filter {
            AtRiskProjector.project(it.state, it.confidence, it.lastActivityAt, it.thresholdDays, job.usageSnapshotDate, tenant.renewalDate, today)
                ?.beforeRenewal == true
        }.map { it.seatId }.toSet()

        val neverUsed = results.neverUsedSeatSkus(tenant.id, job.id)
        val activePriced = pricing.licences(tenant, job.id, atRisk + neverUsed.keys).values.flatten()

        val hygieneScan = hygiene.scan(tenant.id, job.id)
        val hygieneFetched = hygieneScan?.fetched == true
        // Spec 2026-11-20 §1.3: the strength keys are behind a probe; only a report that asked them can claim a passkey is missing.
        val strengthRead = hygieneFetched && hygieneScan?.strengthRead == true
        val hygieneSeats = if (hygieneFetched) hygiene.seats(tenant.id, job.id) else emptyList()

        val emailToSeat = seats.emails(tenant.id).entries.associate { it.value.lowercase() to it.key }
        val forwardingFetched = forwarding.scan(tenant.id, job.id)?.fetched == true
        val forwardingBySeat = if (forwardingFetched) forwardingSeats(tenant, job.id, emailToSeat) else emptyMap()

        val aiScan = aiSeats.scan(tenant.id, job.id)
        val edition = editionFit.assess(tenant, job.id)
        val oversized = edition?.second
            ?.takeIf { it.state == EditionFitState.RECOMMENDED && it.current != null && it.target != null }
            ?.let { e ->
                val priced = e.monthlySavingMinor != null && e.provenance != null && e.provenance != PriceProvenance.UNPRICED
                EditionOversized(e.current!!.name, e.target!!.name, e.keptSeats, e.monthlySavingMinor.takeIf { priced }, e.provenance.takeIf { priced })
            }

        val unassigned = domainLicences.unassigned(tenant).let { u ->
            val figure = u.monthlyMinor
            UnassignedSummary(
                u.unassignedSeats, figure,
                figure?.let {
                    if (u.lines.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE }) PriceProvenance.LIST_PRICE_ESTIMATE
                    else PriceProvenance.ADMIN_DECLARED
                },
            )
        }

        val previous = jobs.finishedOldestFirst(tenant.id).filter { it.id != job.id }.lastOrNull()
        // "New since the last scan" is judged against what the previous scan saw, and only when it could see it.
        val previousAdminSeatIds = previous?.takeIf { hygiene.scan(tenant.id, it.id)?.fetched == true }
            ?.let { p -> hygiene.seats(tenant.id, p.id).filter { it.admin == true }.map { it.seatId }.toSet() }
        val previousForwardingSeatIds = previous?.takeIf { forwarding.scan(tenant.id, it.id)?.fetched == true }
            ?.let { p -> forwardingSeats(tenant, p.id, emailToSeat).keys }
        val previousVerdicts = previous?.let { results.verdicts(tenant.id, it.id) }
        val currentSeatIds = verdicts.map { it.seatId }.toSet()
        val previousSeatIds = previousVerdicts?.map { it.seatId }?.toSet()
        // An archived user keeps its Directory entry and gets no verdict: not seen in the verdicts is not gone (ruling 59).
        val archivedSeatIds = seats.archivedIds(tenant.id)
        val departed = previousSeatIds.orEmpty() - currentSeatIds - archivedSeatIds
        val released = if (previous == null || departed.isEmpty()) emptyMap() else {
            results.savingsLines(tenant.id, previous.id).filter { it.seatId in departed }.groupBy { it.seatId }.mapValues { (_, ls) ->
                val priced = ls.filter { it.monthlyAmount != null }
                if (priced.isEmpty()) SeatCost(null, null)
                else SeatCost(
                    priced.sumOf { it.monthlyAmount!!.minorUnits },
                    if (priced.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE }) PriceProvenance.LIST_PRICE_ESTIMATE else PriceProvenance.ADMIN_DECLARED,
                )
            }
        }

        val signInFacts = results.signInFacts(tenant.id, job.id)
        signInFacts.filterValues { it.contradiction }.keys.takeIf { it.isNotEmpty() }?.let { seats ->
            log.info("scan {} tenant {}: Google says {} seat(s) never completed a first sign-in, yet they show use; activity wins: {}", job.id, tenant.id, seats.size, seats.sorted())
        }
        val adminAccountFetched = adminAccounts.scan(tenant.id, job.id)?.fetched == true
        val adminFacts = if (adminAccountFetched) adminAccounts.facts(tenant.id, job.id) else emptyMap()
        val dns = mailDns.find(tenant.id, job.id)
        val addOnScan = addOns.scan(tenant.id, job.id)
        val addOnLicences = if (addOnScan?.fetched == true) addOns.licences(tenant.id, job.id) else emptyList()
        // Ruling 271: the admin log is optional to the agent hook; a failure reading it gives no dates, never a failed hook.
        val logDates = try {
            adminLogs.findingDates(tenant.id, job.id, tenant.timeZone)
        } catch (e: Exception) {
            log.warn("Admin log dates could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
            com.licencereclaim.adminlog.AdminLogFindingDates(emptyMap(), emptyMap())
        }
        // Review fix 5, as the admin log (ruling 271): the security reads are optional to the hook; a failure reading them is "not read".
        val security = try {
            securityFacts(tenant, job, verdicts)
        } catch (e: Exception) {
            log.warn("Security reads could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
            null
        }
        // Drive sharing spec §6.1, §7.2: only with the gate on; optional to the hook as the security reads are (review fix 5). Any
        // failure reading it is "not read": no row, the kind unavailable, never a failed hook (Batch B review 4).
        val (drive, driveOwners, driveUnknown) = try {
            val scan = if (gates.driveSharing(tenant)) driveSharing.scan(tenant.id, job.id) else null
            if (scan?.fetched == true) {
                val owners = driveSharing.owners(tenant.id, job.id)
                Triple(scan, owners, FindingProducers.driveUnknownSeats(emailToSeat.values.toSet() + currentSeatIds, scan.coverage, results.seatLicenceSkus(tenant.id, job.id), owners))
            } else Triple(scan, emptyList(), emptySet())
        } catch (e: Exception) {
            log.warn("Drive sharing rows could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
            Triple(null, emptyList<com.licencereclaim.persistence.DriveOwnerRow>(), emptySet<java.util.UUID>())
        }
        // Mobile devices spec §5: only with the gate on; optional to the hook as the Drive read is. A failure reading it is "not read".
        val (deviceScan, deviceRows) = try {
            val scan = if (mobileDevices != null && gates.mobileDevices(tenant)) mobileDevices.scan(tenant.id, job.id) else null
            scan to (if (scan?.shown == true) mobileDevices!!.devices(tenant.id, job.id) else emptyList())
        } catch (e: Exception) {
            log.warn("Mobile device rows could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
            null to emptyList()
        }
        // Groups audit spec §4: only with the gate on; optional to the hook as the Drive rows are. Any failure is "not read".
        val groups = try {
            if (groupsAudit != null && gates.groupsAudit(tenant)) {
                groupsAudit.scan(tenant.id, job.id)?.let { com.licencereclaim.groups.GroupsFacts(it, groupsAudit.groups(tenant.id, job.id)) }
            } else null
        } catch (e: Exception) {
            log.warn("Groups audit rows could not be read for tenant {}: {}", tenant.id, e.javaClass.name)
            null
        }
        val openGroups = if (groups != null) FindingKind.GROUPS_KINDS.mapNotNull { k -> findings.openOfKind(tenant.id, k).firstOrNull()?.let { k to it } }.toMap() else emptyMap()
        val groupsResolvable = groups?.let { com.licencereclaim.groups.GroupsFindings.evaluate(it, openGroups).resolvable }.orEmpty()
        return FindingInputs(
            currency = tenant.currency,
            adminGrantedOn = logDates.grantedOn,
            deletedOn = logDates.deletedOn,
            verdicts = verdicts,
            savingsLines = lines,
            activePricedLines = activePriced,
            neverUsedSeatSkus = neverUsed,
            atRiskBeforeRenewalSeatIds = atRisk,
            unusedAiAddons = aiSeats.seats(tenant.id, job.id).filter { it.verdict == AiSeatVerdict.NO_ACTIVITY_IN_APPS }
                .map { UnusedAiAddon(it.seatId, it.skuId, it.monthlyAmountMinor, it.provenance) },
            hygiene = hygieneSeats,
            hygieneFetched = hygieneFetched,
            forwardingBySeat = forwardingBySeat,
            sharedMailboxSeats = sharedMailboxes.find(tenant, job.id).candidates
                .map { SharedMailboxSeat(it.seatId, it.monthlyMinor, it.provenance) },
            editionOversized = oversized,
            unassigned = unassigned,
            currentSeatIds = currentSeatIds,
            previousSeatIds = previousSeatIds,
            releasedLicenceValueBySeat = released,
            previousAdminSeatIds = previousAdminSeatIds,
            previousForwardingSeatIds = previousForwardingSeatIds,
            unavailableKinds = unavailableKinds(hygieneFetched, forwardingFetched, aiScan, edition?.second, results.usageEvidenceComplete(tenant.id, job.id), FindingProducers.superAdminFlagUnknown(hygieneSeats), addOnFetched = addOnScan?.fetched == true,
                strengthRead = strengthRead, adminAccountFetched = adminAccountFetched, mailDnsUnavailable = FindingProducers.mailDnsUnavailable(dns)) +
                settingsUnavailable(security) + (if (FindingProducers.driveUnavailable(drive)) FindingKind.DRIVE_KINDS else emptySet()) +
                (if (FindingProducers.devicesUnavailable(deviceScan)) FindingKind.DEVICE_KINDS else emptySet()) +
                (com.licencereclaim.groups.GroupsFacts.unavailable(groups) - groupsResolvable),
            archivedSeatIds = archivedSeatIds,
            seenBeforePreviousScan = previous?.startedAt?.let { seats.firstSeenBefore(tenant.id, it) }.orEmpty(),
            scannedAt = job.startedAt,
            leaverStorageMb = leaverStorage.usedMbBySeat(tenant.id, job.id),
            previousScanStartedOn = previous?.startedAt?.atZone(tenant.timeZone)?.toLocalDate(),
            signInUnknownSeats = FindingProducers.signInUnknownSeats(hygieneSeats, job.startedAt),
            zone = tenant.timeZone,
            signInFacts = signInFacts,
            addOnLicences = addOnLicences,
            addOnUnreadProducts = addOnScan?.let { it.unreadProducts + it.notReadableProducts }.orEmpty(),
            strengthRead = strengthRead,
            strengthUnknownSeats = FindingProducers.strengthUnknownSeats(hygieneSeats),
            adminFacts = adminFacts,
            adminAccountFetched = adminAccountFetched,
            recoveryUnknownSeats = FindingProducers.recoveryUnknownSeats(hygieneSeats, adminFacts),
            mailDns = dns,
            openMailDnsGap = findings.openOfKind(tenant.id, FindingKind.MAIL_DNS_GAP).firstOrNull(),
            security = security,
            drive = drive,
            driveOwners = driveOwners,
            driveUnknownSeats = driveUnknown,
            devices = deviceScan,
            deviceRows = deviceRows,
            deviceUnknownSeats = FindingProducers.deviceUnknownSeats(deviceRows),
            groups = groups,
            openGroupFindings = openGroups,
        )
    }

    /**
     * Settings audit spec §1.5, §2: this scan's security reads, only with the gate on for the tenant (off, nothing for the
     * feature is made, ruling 389). Active seats are the scan's verdicts that are not suspended (an archived seat has none).
     */
    private fun securityFacts(tenant: Tenant, job: ScanJob, verdicts: List<com.licencereclaim.dormancy.DormancyVerdict>): com.licencereclaim.security.SecurityFacts? {
        if (!gates.securityReads(tenant)) return null
        val view = securityReads.forScan(tenant.id, job.id) ?: return null
        return com.licencereclaim.security.SecurityFacts(
            view = view,
            pathBySeat = seats.orgUnitPaths(tenant.id),
            activeSeats = verdicts.filter { !it.suspended }.map { it.seatId }.toSet(),
            mailAppKeysRead = job.optionalSignalsDropped == false,
            mailAppUse = job.usageSnapshotDate?.let { securityReads.mailAppUse(tenant.id, job.id, it) }.orEmpty(),
            usageWindowDays = job.thresholdDays,
        )
    }

    companion object {
        private val log = org.slf4j.LoggerFactory.getLogger(FindingInputsLoader::class.java)

        /**
         * Ruling 381: the settings kinds this scan cannot judge, so their open findings stay open. Every one without [security]
         * (gate off, or no row); a check not fully read; mail apps also without the mail-app keys (ruling 383); the group role
         * without a READ roles read.
         */
        fun settingsUnavailable(security: com.licencereclaim.security.SecurityFacts?): Set<FindingKind> {
            val scan = security?.view?.scan ?: return FindingKind.SETTINGS_KINDS
            return buildSet {
                FindingKind.SETTING_CHECKS.forEach { (kind, check) -> if (!com.licencereclaim.security.SettingsAudit.fullyRead(scan, check)) add(kind) }
                if (!security.mailAppKeysRead) add(FindingKind.SETTING_MAIL_APPS_UNUSED)
                if (scan.roles != com.licencereclaim.persistence.SecurityReadStatus.READ) add(FindingKind.ADMIN_ROLE_VIA_GROUP)
            }
        }

        /**
         * The kinds this scan could not see (spec §2.1: not seen is not gone). The edition is
         * unseen when the scan recorded no assessment or could not judge it (storage or Vault
         * unknown: `NOT_JUDGED`); a judged FITS_CURRENT or NOT_APPLICABLE does resolve. "Never used"
         * is claimed only on complete usage evidence, so a scan without it finds none and can resolve none. An unknown
         * super admin flag makes no sole-admin claim, so it can resolve none either.
         */
        fun unavailableKinds(
            hygieneFetched: Boolean, forwardingFetched: Boolean, aiScan: AiScanRecord?, edition: EditionFit?, usageEvidenceComplete: Boolean = true, superAdminFlagUnknown: Boolean = false, addOnFetched: Boolean = true,
            strengthRead: Boolean = true, adminAccountFetched: Boolean = true, mailDnsUnavailable: Boolean = false,
        ): Set<FindingKind> = buildSet {
            if (!hygieneFetched) addAll(FindingKind.HYGIENE_KINDS)
            if (!forwardingFetched) add(FindingKind.MAIL_FORWARDED_OUTSIDE)
            if (aiScan == null || !aiScan.assignmentsFetched || aiScan.activityFetched == false) add(FindingKind.UNUSED_AI_ADDON)
            if (edition == null || edition.state == EditionFitState.NOT_JUDGED) add(FindingKind.EDITION_OVERSIZED)
            if (!usageEvidenceComplete) add(FindingKind.NEVER_USED_LICENCE)
            if (superAdminFlagUnknown) add(FindingKind.SOLE_SUPER_ADMIN)
            // No scan row, or one that did not fetch: unknown, never "none" (a missing row is treated as an unfetched one).
            if (!addOnFetched) add(FindingKind.ADDON_ON_IDLE_SEAT)
            // Spec 2026-11-20 §1.3: refused strength keys say nothing about a passkey, either way.
            if (!strengthRead) add(FindingKind.ADMIN_NO_PASSKEY)
            // §2.2; ruling 452: without the hygiene rows' Directory flags a super admin past the cap looks like nobody.
            if (!adminAccountFetched || !hygieneFetched) add(FindingKind.SUPER_ADMIN_NO_RECOVERY)
            // Ruling 419: unknown is never "fixed".
            if (mailDnsUnavailable) add(FindingKind.MAIL_DNS_GAP)
        }
    }

    private fun forwardingSeats(tenant: Tenant, jobId: java.util.UUID, emailToSeat: Map<String, java.util.UUID>): Map<java.util.UUID, String> =
        forwarding.rows(tenant.id, jobId)
            .mapNotNull { r -> emailToSeat[r.actorEmail.lowercase()]?.let { it to r.destinationDomain } }
            .toMap()
}
