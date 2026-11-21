package com.licencereclaim.ask

import com.licencereclaim.adminlog.AdminLogReader
import com.licencereclaim.adminlog.LeaverChecklistService
import com.licencereclaim.agent.AddOnWatch
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.agent.BriefingFactsBuilder
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalContexts
import com.licencereclaim.agent.RoutineScheduler
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ForwardingRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SecurityReadRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.scan.DomainLicenceService
import com.licencereclaim.scan.EditionFitService
import com.licencereclaim.scan.SavingsReader
import com.licencereclaim.security.RoleText
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.temporal.ChronoUnit

/**
 * Spec 2026-11-20 §3: loads each question's inputs through the readers the screens use (read methods only, pinned by
 * `ArchitectureTest`), then hands them to the question's pure function. Nothing is cached, written or read from Google.
 * Every read names the tenant: the open proposals an answer links are that tenant's [ProposalRepository.open] alone.
 */
@Service
class AskService(
    private val props: AgentProperties,
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val findings: FindingRepository,
    private val proposals: ProposalRepository,
    private val seats: SeatRepository,
    private val savings: SavingsReader,
    private val contexts: ProposalContexts,
    private val editionFit: EditionFitService,
    private val aiSeats: AiSeatRepository,
    private val addOnWatch: AddOnWatch,
    private val addOns: AddOnRepository,
    private val licences: DomainLicenceService,
    private val leavers: LeaverChecklistService,
    private val hygiene: HygieneRepository,
    private val forwarding: ForwardingRepository,
    private val adminLogs: AdminLogReader,
    private val entitlement: Entitlement,
    private val gates: FeatureGates,
    private val securityReads: SecurityReadRepository,
    private val driveSharing: com.licencereclaim.persistence.DriveSharingRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(AskService::class.java)

    /** The scan in the tenant's terms, dated as Home dates it (its start, in the tenant's zone), in the tenant's currency. */
    fun scanOf(tenant: Tenant, job: ScanJob): AskScan {
        val now = clock.instant()
        val started = job.startedAt ?: now
        val scanOn = started.atZone(tenant.timeZone).toLocalDate()
        val today = now.atZone(tenant.timeZone).toLocalDate()
        return AskScan(
            jobId = job.id, startedAt = started, scanOn = scanOn, ageDays = ChronoUnit.DAYS.between(scanOn, today),
            stale = started.isBefore(now.minus(RoutineScheduler.STALE_AFTER)), thresholdDays = job.thresholdDays, zone = tenant.timeZone,
            today = today, currency = tenant.currency, planType = tenant.planType, renewalDate = tenant.renewalDate,
            domain = tenant.primaryDomain, agent = props.agentName, actionsEnabled = props.actionsEnabled,
        )
    }

    fun isPaid(tenant: Tenant): Boolean = entitlement.isPaid(tenant)

    /** Drive sharing spec §7.2: the questions that do not exist for [tenant] while their gate is off. */
    fun hiddenQuestions(tenant: Tenant): Set<AskQuestion> = AskQuestion.hidden(gates.driveSharing(tenant))

    fun answer(tenant: Tenant, job: ScanJob, q: AskQuestion, s: AskScan = scanOf(tenant, job), paid: Boolean = isPaid(tenant)): AskAnswer {
        val t = tenant.id
        val j = job.id
        // Home's own list (ruling 280), this tenant's only.
        fun openProposals(open: List<Finding>) = OpenProposals(proposals.open(t, clock.instant(), s.today), open)
        // Ruling 349: the agent's hook reconciles S's findings after S is marked finished, and swallows its failures. Ruling 570:
        // the evidence is the marker it writes in the reconcile's own transaction, read with the scan row (no statement of its
        // own); a failed hook leaves it null until HookRecoverySweep reconciles S (ruling 571). An open finding last seen on S is
        // the same proof, written only by a reconcile that committed (it covers a scan the release before V46 finished during a
        // deploy).
        fun reconciled(open: List<Finding>) = job.agentReconciledAt != null || open.any { it.lastScanJobId == j }
        return when (q) {
            AskQuestion.SAVINGS_WHEN -> {
                val open = findings.open(t)
                MoneyAnswers.savingsWhen(
                    s,
                    SavingsInputs(
                        savings.read(tenant, job).summary,
                        BriefingFactsBuilder.idleIgnored(open, contexts.ignoredSeats(t), contexts.ignoredKinds(t)),
                        // People's IDLE filter, every row (its count is seatRowCount(DORMANT, licensed)).
                        results.seatRows(t, j, DormancyState.DORMANT, ALL_ROWS, 0, licensed = true),
                        openProposals(open),
                    ),
                )
            }
            AskQuestion.SUSPENDED_LICENSED -> MoneyAnswers.suspendedLicensed(
                s,
                SuspendedInputs(
                    results.seatRows(t, j, null, ALL_ROWS, 0, suspended = true, licensed = true), results.savingsLines(t, j), results.skuNames(t, j),
                    openProposals(findings.open(t)),
                    // Ruling 354: the list's own count.
                    count = results.seatRowCount(t, j, null, suspended = true, licensed = true),
                    // Ruling 351: People renders its Leavers section when forScan has a leaver: one leaver finding on S and the
                    // scan's admin-log row (ruling 267), read here without building the checklists.
                    leaversShown = leavers.leaverFindings(t, j).isNotEmpty() && adminLogs.scan(t, j) != null,
                ),
            )
            AskQuestion.NEVER_USED -> MoneyAnswers.neverUsed(
                s,
                NeverUsedInputs(
                    rows = results.seatRows(t, j, null, ALL_ROWS, 0, neverUsedOnly = true),
                    firstSeen = results.licenceFirstSeen(t, j),
                    neverUsedSkus = results.neverUsedSeatSkus(t, j),
                    evidenceComplete = results.usageEvidenceComplete(t, j),
                    findings = findings.open(t).filter { it.kind == FindingKind.NEVER_USED_LICENCE && it.lastScanJobId == j },
                    skuNames = results.skuNames(t, j),
                    count = results.seatRowCount(t, j, null, neverUsedOnly = true),
                ),
            )
            AskQuestion.CHEAPER_EDITION -> {
                val fit = editionFit.assess(tenant, j)?.second
                fit?.reason?.takeIf { it !in EditionAddOnAnswers.EDITION_REASONS }?.let {
                    log.warn("ask CHEAPER_EDITION: edition reason {} has no sentence, tenant {}", it, t)
                }
                EditionAddOnAnswers.cheaperEdition(s, fit)
            }
            // Paid, as the AI seat screen is: a free tenant's answer reads nothing (spec §3). The seats are the screen's: read
            // only when the assignments were fetched (its READY state).
            AskQuestion.GEMINI_NO_ACTIVITY -> if (!paid) EditionAddOnAnswers.geminiLocked() else {
                val scan = aiSeats.scan(t, j)
                EditionAddOnAnswers.gemini(s, GeminiInputs(scan, if (scan?.assignmentsFetched == true) aiSeats.seats(t, j) else emptyList()))
            }
            // Every seat's address, so every watched line has its row (the count is the list's length).
            AskQuestion.ADDONS_ON_IDLE -> {
                val open = findings.open(t)
                EditionAddOnAnswers.addOnsOnIdle(s, AddOnInputs(addOns.scan(t, j), addOnWatch.read(tenant), seats.emails(t), openProposals(open), reconciled(open)))
            }
            AskQuestion.PAID_UNASSIGNED -> MoneyAnswers.paidUnassigned(s, licences.unassigned(tenant))
            AskQuestion.LEAVERS -> {
                val leaving = leavers.leaverFindings(t, j)
                // People's Leavers checklist, by seat (ruling 322): none without the scan's admin-log read.
                val checklists = if (leaving.isEmpty()) emptyMap() else leavers.forScan(tenant, job).associate { it.entry.seatId to it.entry }
                val open = findings.open(t)
                PeopleAnswers.leavers(
                    s,
                    LeaverInputs(
                        leaving, checklists, adminLogs.scan(t, j), seats.emails(t), jobs.previousFinished(t, job) != null, openProposals(open),
                        reconciled = leaving.isNotEmpty() || reconciled(open),
                        // Ruling 350: People's suspended-licensed count, read only when no leaver finding would contradict it.
                        suspendedLicensed = if (leaving.isEmpty()) results.seatRowCount(t, j, null, suspended = true, licensed = true) else 0,
                    ),
                )
            }
            AskQuestion.JOINED_LEFT -> {
                val created = findings.createdByScan(t, j).filter { it.kind == FindingKind.NEW_USER || it.kind == FindingKind.USER_GONE }
                val joined = created.filter { it.kind == FindingKind.NEW_USER }.mapNotNull { it.subjectId }.toSet()
                val gone = created.filter { it.kind == FindingKind.USER_GONE }.mapNotNull { it.subjectId }.toSet()
                // Ruling 322: a `#leaver-` link only for a seat People's Leavers checklist shows (forScan, narrowed to these seats).
                val checklistSeats = if (gone.isEmpty()) emptySet() else leavers.forScan(tenant, job, only = gone).map { it.entry.seatId }.toSet()
                val open = findings.open(t)
                PeopleAnswers.joinedLeft(
                    s,
                    JoinedLeftInputs(
                        jobs.previousFinished(t, job)?.startedAt, created, seats.emails(t), seats.creationTimes(t, joined), openProposals(open),
                        checklistSeats, reconciled = created.isNotEmpty() || reconciled(open),
                    ),
                )
            }
            // Every row of People's MISSED_BY_LAST_LOGIN filter, not a page; the count is seatRowCount's itself (ruling 354).
            AskQuestion.LAST_LOGIN_WRONG -> PeopleAnswers.lastLoginWrong(
                s, results.seatRows(t, j, null, ALL_ROWS, 0, lastLoginMisleadingOnly = true), results.seatRowCount(t, j, null, lastLoginMisleadingOnly = true),
            )
            AskQuestion.ADMINS_NO_2SV, AskQuestion.WHO_ADMINS -> {
                val scan = hygiene.scan(t, j)
                val open = findings.open(t)
                // Ruling 510: WHO_ADMINS names the roles only when the security reads are on for the tenant and the roles were read.
                // Review fix 5: optional to the answer; a failure reading them is "not read", and the answer is as without them.
                val roles = if (q == AskQuestion.WHO_ADMINS && gates.securityReads(tenant)) {
                    try {
                        securityReads.roles(t, j)?.takeIf { it.read }
                    } catch (e: Exception) {
                        log.warn("ask WHO_ADMINS: roles could not be read for tenant {}: {}", t, e.javaClass.simpleName)
                        null
                    }
                } else null
                val inputs = HygieneInputs(
                    scan, if (scan?.fetched == true) hygiene.seats(t, j) else emptyList(), seats.emails(t), open, openProposals(open), reconciled(open),
                    roles?.let { r ->
                        AdminRolesRead(
                            RoleText.bySeat(r.rows, r.pathByUnit, tenant.timeZone), RoleText.groupCount(r.rows),
                            r.rows.filter { it.superAdminRole == true }.mapNotNull { it.seatId }.toSet(),
                        )
                    },
                )
                if (q == AskQuestion.ADMINS_NO_2SV) SecurityAnswers.adminsNo2sv(s, inputs) else SecurityAnswers.whoAdmins(s, inputs)
            }
            AskQuestion.FORWARDING_OUTSIDE -> {
                val scan = forwarding.scan(t, j)
                // Lower-cased keys: the answer looks a forwarding row's address up lower-cased.
                val byEmail = seats.emails(t).entries.associate { it.value.lowercase() to it.key }
                SecurityAnswers.forwardingOutside(
                    s, ForwardingInputs(scan, if (scan?.fetched == true) forwarding.rows(t, j) else emptyList(), byEmail, openProposals(findings.open(t))),
                )
            }
            // Drive sharing spec §6.5: Security's own rows; nothing is read with the gate off, and addresses, SKU names and the
            // open reviews only when a row or a not-covered SKU needs them.
            AskQuestion.DRIVE_SHARED_OUTSIDE -> if (!gates.driveSharing(tenant)) SecurityAnswers.driveOff(s) else {
                val scan = driveSharing.scan(t, j)
                val rows = if (scan?.fetched == true) driveSharing.owners(t, j) else emptyList()
                val uncovered = scan?.fetched == true && scan.coverage.values.any { it == com.licencereclaim.persistence.SkuCoverage.SILENT || it == com.licencereclaim.persistence.SkuCoverage.UNREAD }
                val named = rows.any { it.seatId != null }
                SecurityAnswers.driveSharedOutside(
                    s,
                    DriveInputs(
                        scan, rows, if (named) seats.emails(t) else emptyMap(), if (uncovered) results.skuNames(t, j) else emptyMap(),
                        if (named) openProposals(findings.open(t)) else null,
                    ),
                )
            }
            AskQuestion.ADMIN_CHANGES -> {
                val scan = adminLogs.scan(t, j)
                AdminLogAnswers.adminChanges(
                    s,
                    AdminChangesInputs(
                        scan, if (scan == null) BriefingAdminLog.NONE else adminLogs.briefing(tenant, job),
                        if (scan == null) emptyList() else adminLogs.newOn(t, j), seats.emails(t),
                    ),
                )
            }
            AskQuestion.MAIL_ACCESS -> {
                val scan = adminLogs.scan(t, j)
                AdminLogAnswers.mailAccess(s, MailAccessInputs(scan, if (scan == null) emptyList() else adminLogs.view(t, j), seats.emails(t)))
            }
        }
    }

    companion object {
        /**
         * More rows than any Business domain has seats (300 at most): a list answer sorts the whole filtered list and sends five.
         * Its count is the filter's own `seatRowCount` (ruling 354), so past this cap the number stays the list's, the items stay
         * capped, and no part sum is stated.
         */
        const val ALL_ROWS = 5_000
    }
}
