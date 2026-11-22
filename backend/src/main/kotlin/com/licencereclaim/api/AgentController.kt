package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.adminlog.LeaverChecklistService
import com.licencereclaim.agent.ActionExecutor
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.AddOnRelease
import com.licencereclaim.agent.ActionRecord
import com.licencereclaim.agent.ActionRules
import com.licencereclaim.agent.AdminState
import com.licencereclaim.agent.ApproveOutcome
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.BriefingAmount
import com.licencereclaim.agent.BriefingComposer
import com.licencereclaim.agent.BriefingFacts
import com.licencereclaim.agent.BriefingFactsBuilder
import com.licencereclaim.agent.BriefingPart
import com.licencereclaim.agent.BriefingService
import com.licencereclaim.agent.DomainProfile
import com.licencereclaim.agent.BriefingTemplate
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.Preference
import com.licencereclaim.agent.PreferenceKind
import com.licencereclaim.agent.ProposalDecision
import com.licencereclaim.agent.ProposalDecisionService
import com.licencereclaim.agent.ProposalOutcome
import com.licencereclaim.agent.Proposal
import com.licencereclaim.agent.ProposalKey
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.SettingsVisibility
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.agent.RoutineScheduler
import com.licencereclaim.agent.RoutineStatus
import com.licencereclaim.agent.RoutineSwitch
import com.licencereclaim.agent.ScheduleRules
import com.licencereclaim.agent.OpenProposalFigures
import com.licencereclaim.agent.SwitchResult
import com.licencereclaim.agent.WeeklyOnUpgrade
import com.licencereclaim.api.dto.ActionCallDto
import com.licencereclaim.api.dto.ActionDto
import com.licencereclaim.api.dto.ActionSummaryDto
import com.licencereclaim.api.dto.AgentSettingsDto
import com.licencereclaim.api.dto.AgentSettingsUpdateDto
import com.licencereclaim.api.dto.ApprovalDto
import com.licencereclaim.api.dto.ApproveAllRequestDto
import com.licencereclaim.api.dto.ApproveAllResponseDto
import com.licencereclaim.api.dto.AskQuestionDto
import com.licencereclaim.api.dto.ChangeLineDto
import com.licencereclaim.api.dto.CreateProposalRequestDto
import com.licencereclaim.api.dto.DecisionRequestDto
import com.licencereclaim.api.dto.FindingDto
import com.licencereclaim.api.dto.FindingStateRequestDto
import com.licencereclaim.api.dto.HomeDto
import com.licencereclaim.api.dto.LeadDto
import com.licencereclaim.api.dto.MessageDto
import com.licencereclaim.api.dto.NumberDto
import com.licencereclaim.api.dto.PreferenceDto
import com.licencereclaim.api.dto.PreferenceRequestDto
import com.licencereclaim.api.dto.ProfileDto
import com.licencereclaim.api.dto.ProposalDto
import com.licencereclaim.api.dto.RefusedDto
import com.licencereclaim.api.dto.RoutineDto
import com.licencereclaim.api.dto.RoutineUpdateRequestDto
import com.licencereclaim.api.dto.ScheduleDto
import com.licencereclaim.api.dto.CurrentFigureDto
import com.licencereclaim.api.dto.ScheduleOptionsDto
import com.licencereclaim.api.dto.WatchLineDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.billing.BillingReasons
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.QueuedMessage
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.PriceProvenance
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The agent's whole HTTP surface (agent spec §5): Home, proposals, findings, routines, activity,
 * preferences and the agent's settings. Every handler resolves the tenant from the session
 * ([tenantId]) and nothing else; an id of another tenant's row is 404. Nothing here calls Google:
 * an approval is stored and handed to the action runner ([ProposalDecisionService]), a review is
 * marked done on the admin's word, and every figure served is read from a stored finding, proposal,
 * action or the scan's savings summary. The action endpoints are 404 while `agent.actions-enabled` is off.
 *
 * With `agent.enabled` false, [AgentApiGuard] answers 404 before any of this (or the paid-feature
 * gate) runs.
 */
@RestController
@RequestMapping(AgentController.BASE)
class AgentController(
    private val props: AgentProperties,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val findings: FindingRepository,
    private val proposals: ProposalRepository,
    private val prefs: AgentPreferenceRepository,
    private val messages: AgentMessageRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val credentials: CredentialRepository,
    private val composer: BriefingComposer,
    private val briefings: BriefingService,
    private val routineSwitch: RoutineSwitch,
    private val weeklyOnUpgrade: WeeklyOnUpgrade,
    private val decisions: ProposalDecisionService,
    private val actions: ActionRepository,
    private val executor: ActionExecutor,
    private val entitlement: Entitlement,
    private val profile: DomainProfile,
    private val addOnWatch: com.licencereclaim.agent.AddOnWatch,
    private val leaverChecklists: LeaverChecklistService,
    private val clock: Clock = Clock.systemUTC(),
    private val gates: FeatureGates = FeatureGates(props),
    /** The figure a plan-changed schedule stands at under the plan now (ruling 659). Absent: no `currentFigure` is sent. */
    private val figures: OpenProposalFigures? = null,
    /** Admin-log poll spec (2026-11-21) §4.2: Home's daily-check line. Absent: none is sent. */
    private val adminLogReader: com.licencereclaim.adminlog.AdminLogReader? = null,
    /** Ruling 850: the same-day alert is offered only with the daily read on. */
    private val adminLogPoll: com.licencereclaim.adminlog.AdminLogPollProperties = com.licencereclaim.adminlog.AdminLogPollProperties(),
    /** Data transfer spec §7: a transfer's row on Activity and the release warning. Absent: neither. */
    private val dataTransfers: com.licencereclaim.agent.DataTransferService? = null,
) {
    private val log = LoggerFactory.getLogger(AgentController::class.java)

    /** [SUPPORTED_ROUTINES], and the same-day alert while the daily read is on (ruling 869). */
    private val offeredRoutines: Set<RoutineKind> get() =
        if (adminLogPoll.enabled) SUPPORTED_ROUTINES + RoutineKind.ADMIN_ALERT else SUPPORTED_ROUTINES

    // ---- Profile ----

    @GetMapping("/profile")
    fun profile(http: HttpServletRequest): ResponseEntity<ProfileDto> {
        val tenant = tenant(http) ?: return unauthorized()
        val dto = profile.read(tenant) ?: return ResponseEntity.noContent().build()
        return ResponseEntity.ok(dto)
    }

    /** The admin answered "your domain as I see it"; the first time is kept. */
    @PutMapping("/profile/answered")
    fun profileAnswered(http: HttpServletRequest): ResponseEntity<Void> {
        val tenant = tenant(http) ?: return unauthorized()
        tenants.markProfileAnswered(tenant.id, clock.instant())
        return ResponseEntity.noContent().build()
    }

    // ---- Home ----

    @GetMapping("/home")
    fun home(@RequestParam(required = false) jobId: UUID?, http: HttpServletRequest): ResponseEntity<HomeDto> {
        val tenant = tenant(http) ?: return unauthorized()
        // A lost return from checkout: the weekly comes on here instead, once, and never over an explicit off.
        weeklyOnUpgrade.maybeEnable(tenant, http.adminEmail())
        val job = if (jobId != null) {
            jobs.find(tenant.id, jobId)?.takeIf { it.finished } ?: return ResponseEntity.notFound().build()
        } else jobs.latestFinished(tenant.id)
        val now = clock.instant()
        val today = today(tenant, now)
        val facts = job?.let { composer.factsFor(tenant, it, sample = false) }
        val open = SettingsVisibility.proposals(proposals.open(tenant.id, now, today), gates.hiddenKinds(tenant))
        val byId = open.associateBy { it.id }
        val top = facts?.proposals?.mapNotNull { byId[it.id] } ?: open.take(BriefingFactsBuilder.MAX_PROPOSALS)
        val releases = open.filter { it.kind == ProposalKind.RELEASE_LICENCE }
        // Ruling 197: add-on releases are summed apart; the plan's qualifier on Home covers the Workspace releases only.
        val addOnIds = AddOnRelease.ids(releases, findings.byIds(tenant.id, releases.flatMap { it.findingIds }.toSet()))
        val (addOnsSummed, summed) = releases.filter { it.currency == tenant.currency }.partition { it.id in addOnIds }
        val scanOn = facts?.scanOn ?: job?.startedAt?.atZone(tenant.timeZone)?.toLocalDate()
        val daily = job?.let { dailyCheckLine(tenant, it) }
        val ctx = ProposalView(tenant.id)
        return ResponseEntity.ok(
            HomeDto(
                enabled = true,
                actionsEnabled = props.actionsEnabled,
                agentName = props.agentName,
                namesInEmail = tenant.namesInEmail,
                timeZone = tenant.timeZone.id,
                jobId = job?.id,
                scanStatus = job?.status,
                scanOn = scanOn,
                scanAgeDays = scanOn?.let { ChronoUnit.DAYS.between(it, today) },
                stale = job?.startedAt?.isBefore(now.minus(RoutineScheduler.STALE_AFTER)) ?: false,
                lead = if (job != null && facts != null) lead(tenant, job, facts) else null,
                number = facts?.let(::number),
                coverageNote = facts?.let(BriefingTemplate::coverageNote),
                proposals = ctx.dtos(top),
                proposalCount = open.size,
                // Counted over the same proposals as the sum beside it, so "N releases, worth X" agree.
                releaseCount = summed.size,
                openReleaseCount = releases.size,
                // In the tenant's currency only: a proposal made before a currency change keeps its own figure.
                releaseMonthlyMinor = summed.mapNotNull { it.monthlyMinor }.takeIf { it.isNotEmpty() }?.sum(),
                releaseEstimated = summed.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
                currency = tenant.currency,
                changes = facts?.let(::changeLines).orEmpty(),
                watch = facts?.let(::watchLines).orEmpty() + addOnWatchLine(tenant),
                findingCounts = findings.countsByKind(tenant.id) - gates.hiddenKinds(tenant),
                routines = supportedRoutines(tenant),
                sampleSentAt = tenant.sampleBriefingSentAt,
                recentActions = if (props.actionsEnabled) {
                    ActionView(tenant.id).dtos(actions.recent(tenant.id, now.minus(RECENT_ACTIONS_WINDOW), MAX_RECENT_ACTIONS), withCalls = false)
                } else emptyList(),
                canSuspend = executor.canSuspend(tenant.id),
                addOnReleaseCount = addOnsSummed.size,
                addOnReleaseMonthlyMinor = addOnsSummed.mapNotNull { it.monthlyMinor }.takeIf { it.isNotEmpty() }?.sum(),
                addOnReleaseEstimated = addOnsSummed.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
                adminLogLine = facts?.takeIf { BriefingPart.ADMIN_LOG in it.parts() }?.let { BriefingTemplate.lead(BriefingPart.ADMIN_LOG, it) },
                // Ruling 490: Google's warnings beside the other parts, as the email says them (counts only, never an address).
                flaggedLine = facts?.takeIf { BriefingPart.FLAGGED in it.parts() }?.let { BriefingTemplate.lead(BriefingPart.FLAGGED, it) },
                // Drive sharing spec §6.4: the Drive lead beside the other parts, counts only, as the email says it.
                driveLine = facts?.takeIf { BriefingPart.DRIVE_SHARING in it.parts() }?.let { BriefingTemplate.lead(BriefingPart.DRIVE_SHARING, it) },
                // Alert center spec §5.3: the alert lead beside the other parts, counts only, as the email says it.
                alertsLine = facts?.takeIf { BriefingPart.ALERT_CENTER in it.parts() }?.let { BriefingTemplate.lead(BriefingPart.ALERT_CENTER, it) },
                dailyCheckLine = daily?.text,
                dailyCheckAnchor = daily?.anchor,
                ask = if (job != null) {
                    AskQuestionDto.chips({ entitlement.isPaid(tenant) }, com.licencereclaim.ask.AskQuestion.hidden(gates.driveSharing(tenant))) { log.warn("home: the paid check for Ask Radar's chips failed, tenant {}: {}", tenant.id, it.javaClass.simpleName) }
                } else emptyList(),
            ),
        )
    }

    /**
     * The first part in the template's order (NUMBER, PROPOSE, CHANGES, WATCH, ADMIN_LOG, FLAGGED, DRIVE_SHARING), in the briefing's
     * words for this scan; never waits on the model ([BriefingService.storedOrTemplate]).
     */
    private fun lead(tenant: Tenant, job: ScanJob, facts: BriefingFacts): LeadDto {
        val stored = briefings.storedOrTemplate(tenant, job, facts)
        val part = LEAD_ORDER.firstOrNull { it in facts.parts() } ?: return LeadDto(stored.text.headline, BriefingTemplate.coverageNote(facts) ?: NOTHING_TO_DO, stored.writtenBy)
        val text = stored.text.leads[part]
        val modelWrote = stored.writtenBy == WrittenBy.AI && text != null && part in BriefingTemplate.MODEL_PARTS
        return LeadDto(stored.text.headline, text ?: BriefingTemplate.lead(part, facts), if (modelWrote) WrittenBy.AI else WrittenBy.TEMPLATE)
    }

    /** Spec 2026-11-21 §4.2: optional as the admin log is (ruling 271); a failure reading it leaves the line out. */
    private fun dailyCheckLine(tenant: Tenant, job: ScanJob): com.licencereclaim.adminlog.DailyCheckLine? = try {
        adminLogReader?.sinceScan(tenant.id, job.id)?.let { adminLogReader.dailyCheckLine(tenant, it) }
    } catch (e: Exception) {
        log.warn("home: the daily check line could not be read for tenant {}: {}", tenant.id, e.javaClass.simpleName)
        null
    }

    private fun number(f: BriefingFacts) = NumberDto(
        count = f.idle.count, monthlyMinor = f.idle.monthlyMinor, currency = f.currency, unpricedCount = f.idle.unpricedCount,
        estimated = f.idle.estimated, ignoredCount = f.idleIgnored, realisableNowMinor = f.realisableNowMinor,
        realisableAtRenewalMinor = f.realisableAtRenewalMinor, planType = f.planType, renewalDate = f.renewalDate, thresholdDays = f.thresholdDays,
    )

    private fun changeLines(f: BriefingFacts): List<ChangeLineDto> {
        val c = f.changes
        fun line(kind: String, a: BriefingAmount) = ChangeLineDto(kind, a.count, a.monthlyMinor, a.monthlyMinor?.let { f.currency }, a.estimated)
        fun count(kind: String, n: Int) = ChangeLineDto(kind, n, null, null, false)
        return listOf(
            line("BECAME_DORMANT", c.becameDormant),
            count("RETURNED_TO_ACTIVITY", c.returnedToActivity),
            count("NOW_COUNTED_ACTIVE", c.nowCountedActive),
            line("RELEASED", c.released),
            count("NEW_USERS", c.newUsers),
            count("USERS_GONE", c.usersGone),
            count("NEW_ADMIN_ROLES", c.newAdminRoles),
            count("NEW_OUTSIDE_FORWARDING", c.newOutsideForwarding),
        ).filter { it.count > 0 }
    }

    private fun watchLines(f: BriefingFacts): List<WatchLineDto> {
        val w = f.watch
        val risk = w.atRiskBeforeRenewal
        return listOf(
            WatchLineDto(FindingKind.AT_RISK_BEFORE_RENEWAL, risk.count, risk.monthlyMinor, risk.monthlyMinor?.let { f.currency }, risk.estimated, w.daysToRenewal),
            WatchLineDto(FindingKind.NEVER_USED_LICENCE, w.neverUsedInGrace, null, null, false, null, w.neverUsedNeverSignedIn.takeIf { it > 0 }),
            WatchLineDto(FindingKind.NO_2SV, w.withoutTwoSv, null, null, false, null),
            WatchLineDto(FindingKind.ADMIN_ROLE, w.adminRoles, null, null, false, null),
        ).filter { it.count > 0 }
    }

    /**
     * Ruling 189: add-ons on idle accounts, visible outside People. Read from the open findings, not from the briefing's facts, so
     * the weekly email is unchanged. The figure is the sum only when every finding's SKU is priced in the tenant's currency;
     * otherwise there is none, and Home says how to get one (a partial sum would understate). Ruling 196: each SKU is priced as it
     * is now (the declared rate, else a list price), the rule a price change reprices the scan's add-on lines by, not the figure
     * the finding stored at its scan, so a price set in Settings reaches Home at once. Only a list price is an estimate.
     */
    private fun addOnWatchLine(tenant: Tenant): List<WatchLineDto> {
        val w = addOnWatch.read(tenant)
        if (w.lines.isEmpty()) return emptyList()
        return listOf(WatchLineDto(FindingKind.ADDON_ON_IDLE_SEAT, w.lines.size, w.monthlyMinor, w.monthlyMinor?.let { tenant.currency }, w.estimated, null))
    }

    // ---- proposals ----

    @GetMapping("/proposals")
    fun proposals(
        @RequestParam(defaultValue = "PROPOSED") state: ProposalState,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        http: HttpServletRequest,
    ): ResponseEntity<List<ProposalDto>> {
        val tenant = tenant(http) ?: return unauthorized()
        val now = clock.instant()
        val hidden = gates.hiddenKinds(tenant)
        val rows = proposals.page(tenant.id, state, now, today(tenant, now), normalizedPage(page), normalizedSize(size), hidden)
        return ResponseEntity.ok(ProposalView(tenant.id).dtos(rows))
    }

    /**
     * The admin proposes a release or a suspension themselves, from the People table (spec §5.3),
     * judged by the rules' own eligibility ([ProposalDecisionService.create]).
     */
    @PostMapping("/proposals")
    fun createProposal(@RequestBody body: CreateProposalRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        if (body.kind != ProposalKind.RELEASE_LICENCE && body.kind != ProposalKind.SUSPEND_USER) return badRequest("KIND_NOT_PROPOSABLE")
        val skuId = body.skuId?.trim()?.takeIf { it.isNotEmpty() }
        if (body.kind == ProposalKind.RELEASE_LICENCE && skuId == null) return badRequest("SKU_REQUIRED")
        return when (val r = decisions.create(tenant, body.seatId, body.kind, if (body.kind == ProposalKind.RELEASE_LICENCE) skuId else null)) {
            is ProposalOutcome.Created -> {
                log.info("tenant {}: proposal {} created by the admin", tenant.id, r.id)
                ResponseEntity.status(HttpStatus.CREATED).body(ProposalView(tenant.id).dtos(listOfNotNull(proposals.find(tenant.id, r.id))).single())
            }
            else -> outcome(r)
        }
    }

    @PostMapping("/proposals/{id}/decision")
    fun decide(@PathVariable id: UUID, @RequestBody body: DecisionRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        val reason = body.reason?.trim()?.takeIf { it.isNotEmpty() }
        if (reason != null && reason.length > MAX_REASON) return badRequest("REASON_TOO_LONG")
        val days = body.snoozeDays ?: DEFAULT_SNOOZE_DAYS
        if (body.decision == ProposalDecision.SNOOZE && days !in 1..MAX_SNOOZE_DAYS) return badRequest("SNOOZE_DAYS_OUT_OF_RANGE")
        // Scheduled actions spec §8: the date is read with APPROVE only; any other decision ignores it.
        if (body.decision == ProposalDecision.APPROVE) {
            val date = approvalDate(body.scheduledFor) ?: return badRequest(SCHEDULED_FOR_INVALID)
            return approvalResponse(tenant, decisions.approve(tenant, id, who(http, tenant), scheduledFor = date.date))
        }
        val r = decisions.decide(tenant, id, body.decision, reason, days, body.never == true, who(http, tenant))
        if (r == ProposalOutcome.Done) log.info("tenant {}: proposal {} {}", tenant.id, id, body.decision)
        return outcome(r)
    }

    @GetMapping("/proposals/{id}")
    fun proposal(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<ProposalDto> {
        val tenant = tenant(http) ?: return unauthorized()
        val p = proposals.find(tenant.id, id)?.takeUnless { SettingsVisibility.hidden(it, gates.hiddenKinds(tenant)) }
            ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(ProposalView(tenant.id).dtos(listOf(p)).single())
    }

    /**
     * Approves exactly the ids given, each judged on its own (the answer lists what was refused and
     * why). The paid check is the service's, so a free tenant gets one 402 and a paid one the full
     * list; this handler carries no `@PaidFeature`. With a date (scheduled actions spec §6) one outside the window is a 400 for
     * the whole call and nothing is approved; `SCHEDULE_FULL` and `NOT_SCHEDULABLE` are refusals per id.
     */
    @PostMapping("/proposals/approve-all")
    fun approveAll(@RequestBody body: ApproveAllRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        if (body.ids.isEmpty()) return badRequest("IDS_REQUIRED")
        if (body.ids.size > MAX_BULK) return badRequest("TOO_MANY_IDS")
        val date = approvalDate(body.scheduledFor) ?: return badRequest(SCHEDULED_FOR_INVALID)
        val r = decisions.approveAll(tenant, body.ids, who(http, tenant), scheduledFor = date.date) ?: return paidFeature()
        r.callRefused?.let { return refusal(it) }
        if (r.approved.isNotEmpty()) log.info("tenant {}: {} proposals approved together{}", tenant.id, r.approved.size, if (date.date != null) ", scheduled" else "")
        val grant = if (r.needsGrant) grantUrl("/home") else null
        return ResponseEntity.ok(ApproveAllResponseDto(r.approved, r.refused.map { RefusedDto(it.first, it.second) }, grant))
    }

    /** The answer to an approval or an undo: the proposal as it stands after the inline run, and the grant link when a scope is missing. */
    private fun approvalResponse(tenant: Tenant, r: ApproveOutcome): ResponseEntity<Any> = when (r) {
        is ApproveOutcome.Approved -> {
            log.info("tenant {}: proposal {} approved", tenant.id, r.proposalId)
            val p = proposals.find(tenant.id, r.proposalId)!!
            val dto = ProposalView(tenant.id).dtos(listOf(p)).single()
            ResponseEntity.ok(ApprovalDto(dto, if (r.needsGrant || p.holdReason == HoldReason.SCOPE_REQUIRED) grantUrl("/home?proposal=${p.id}") else null))
        }
        ApproveOutcome.PaidFeature -> paidFeature()
        ApproveOutcome.NotFound -> ResponseEntity.notFound().build()
        is ApproveOutcome.Refused -> refusal(r.reason)
    }

    /** What an approval's `scheduledFor` asks for: [date] null is now. */
    private data class ApprovalDate(val date: LocalDate?)

    /**
     * Ruling 653: on POST approve and approve-all, only an absent key or an explicit JSON null means now; a string must be an ISO
     * date as it stands (no trimming). Anything else (an empty or blank string, a word, a number, an object) is null here, a 400,
     * and nothing is approved: an approval asked with something that is not a date is never stored as an immediate one.
     */
    private fun approvalDate(field: JsonNode?): ApprovalDate? = when {
        field == null || field.isNull || field.isMissingNode -> ApprovalDate(null)
        field.isTextual -> runCatching { LocalDate.parse(field.asText()) }.getOrNull()?.let(::ApprovalDate)
        else -> null
    }

    /** Spec §8: a date outside the window is the request's fault (400 `error`); every other refusal is the row's state (409 `reason`). */
    private fun refusal(reason: String): ResponseEntity<Any> =
        if (reason == ProposalDecisionService.DATE_OUT_OF_RANGE) badRequest(reason) else conflict(reason)

    /**
     * Scheduled actions spec §4.1: a new date for a scheduled approval that is only waiting, or `{"scheduledFor": null}` to run it
     * now. The key must be there (ruling 632): Run now reaches Google at once, so an empty body never means it. Approve's gates are
     * the service's (actions on, the suspension gate, the connected admin, paid); 204, or 400 / 402 / 404 / 409 as approve answers.
     * 404 while actions are off. The answer carries no proposal: the app reads it back (ruling 70's reading of an unknown outcome).
     */
    @PutMapping("/proposals/{id}/schedule")
    fun reschedule(@PathVariable id: UUID, @RequestBody body: JsonNode, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        if (!props.actionsEnabled) return ResponseEntity.notFound().build()
        val field = body.takeIf { it.isObject }?.get("scheduledFor") ?: return badRequest(SCHEDULED_FOR_REQUIRED)
        val date = when {
            field.isNull -> null
            field.isTextual -> runCatching { LocalDate.parse(field.asText()) }.getOrNull() ?: return badRequest(SCHEDULED_FOR_REQUIRED)
            else -> return badRequest(SCHEDULED_FOR_REQUIRED)
        }
        return when (val r = decisions.reschedule(tenant, id, date, who(http, tenant))) {
            is ApproveOutcome.Approved -> {
                log.info("tenant {}: proposal {} {}", tenant.id, id, if (date == null) "set to run now" else "rescheduled")
                ResponseEntity.noContent().build()
            }
            ApproveOutcome.PaidFeature -> paidFeature()
            ApproveOutcome.NotFound -> ResponseEntity.notFound().build()
            is ApproveOutcome.Refused -> refusal(r.reason)
        }
    }

    /**
     * Spec §1.3, §2, §8: the dates the Approve dialog may offer, in the tenant's zone now. A read, so not paid: the approval that
     * uses them is (ruling 634). [ScheduleOptionsDto.beforeRenewal] is judged for a figure realisable at renewal; the dialog
     * offers it only on such a proposal (ruling 633). 404 while actions are off; 409 `RENEWAL_DATE_PASSED` when no date is left.
     */
    @GetMapping("/schedule-options")
    fun scheduleOptions(http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        if (!props.actionsEnabled) return ResponseEntity.notFound().build()
        val today = ScheduleRules.today(tenant, clock.instant())
        // Ruling 643: an annual renewal date past or tomorrow leaves no date; the dialog offers Now and says to update it in Settings.
        val w = ScheduleRules.window(tenant, today) ?: return conflict(ProposalDecisionService.RENEWAL_DATE_PASSED)
        return ResponseEntity.ok(
            ScheduleOptionsDto(
                today = today, earliest = w.earliest, latest = w.latest, latestReason = w.latestReason,
                beforeRenewal = ScheduleRules.beforeRenewal(tenant, today, Realisable.AT_RENEWAL),
                zone = tenant.timeZone.id, dueTime = ScheduleRules.DUE_TIME.toString(),
            ),
        )
    }

    private fun paidFeature(): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(mapOf("reason" to BillingReasons.PAID_FEATURE))

    /** Where the admin grants the Directory write scope, and the app path they return to. */
    private fun grantUrl(returnTo: String) = "/oauth2/grant?return=" + URLEncoder.encode(returnTo, StandardCharsets.UTF_8)

    private fun outcome(r: ProposalOutcome): ResponseEntity<Any> = when (r) {
        ProposalOutcome.Done -> ResponseEntity.noContent().build()
        ProposalOutcome.NotFound -> ResponseEntity.notFound().build()
        is ProposalOutcome.Refused -> conflict(r.reason)
        is ProposalOutcome.Created -> ResponseEntity.status(HttpStatus.CREATED).build()
    }

    // ---- actions ----

    @GetMapping("/actions")
    fun actions(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        http: HttpServletRequest,
    ): ResponseEntity<List<ActionDto>> {
        val tenant = tenant(http) ?: return unauthorized()
        if (!props.actionsEnabled) return ResponseEntity.notFound().build()
        val rows = actions.page(tenant.id, normalizedPage(page), normalizedSize(size))
        return ResponseEntity.ok(ActionView(tenant.id).dtos(rows, withCalls = false))
    }

    /** One action with the two Google calls as recorded. */
    @GetMapping("/actions/{id}")
    fun action(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<ActionDto> {
        val tenant = tenant(http) ?: return unauthorized()
        if (!props.actionsEnabled) return ResponseEntity.notFound().build()
        val a = actions.find(tenant.id, id) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(ActionView(tenant.id).dtos(listOf(a), withCalls = true).single())
    }

    /** Undoing is the admin's own click and never a paid feature: putting a licence back is not gated. */
    @PostMapping("/actions/{id}/undo")
    fun undo(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        if (!props.actionsEnabled) return ResponseEntity.notFound().build()
        return approvalResponse(tenant, decisions.undo(tenant, id, who(http, tenant)))
    }

    // ---- findings ----

    @GetMapping("/findings")
    fun findings(
        @RequestParam(required = false) kind: FindingKind?,
        @RequestParam(defaultValue = "false") includeResolved: Boolean,
        @RequestParam(required = false) seatId: UUID?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        http: HttpServletRequest,
    ): ResponseEntity<List<FindingDto>> {
        val tenant = tenant(http) ?: return unauthorized()
        val hidden = gates.hiddenKinds(tenant)
        val rows = findings.page(tenant.id, kind, includeResolved, seatId, normalizedPage(page), normalizedSize(size), hidden)
        val emails = if (rows.any { it.subjectId != null }) seats.emails(tenant.id) else emptyMap()
        return ResponseEntity.ok(rows.map { findingDto(it, emails) })
    }

    @PutMapping("/findings/{id}/state")
    fun setFindingState(@PathVariable id: UUID, @RequestBody body: FindingStateRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        val today = today(tenant, clock.instant())
        if (body.state == AdminState.SNOOZED) {
            val until = body.until ?: return badRequest("SNOOZE_NEEDS_DATE")
            if (!until.isAfter(today) || until.isAfter(today.plusDays(MAX_FINDING_SNOOZE_DAYS))) return badRequest("SNOOZE_DATE_OUT_OF_RANGE")
        }
        val reason = body.reason?.trim()?.takeIf { it.isNotEmpty() }
        if (reason != null && reason.length > MAX_REASON) return badRequest("REASON_TOO_LONG")
        // A finding hidden with its gate off (the security reads, Drive sharing) is not there to decide on (ruling 542).
        if (findings.find(tenant.id, id)?.let { SettingsVisibility.hidden(it, gates.hiddenKinds(tenant)) } == true) return ResponseEntity.notFound().build()
        if (!findings.setAdminState(tenant.id, id, body.state, body.until, reason)) return ResponseEntity.notFound().build()
        return ResponseEntity.noContent().build()
    }

    // ---- routines ----

    @GetMapping("/routines")
    fun routines(http: HttpServletRequest): ResponseEntity<List<RoutineDto>> {
        val tenant = tenant(http) ?: return unauthorized()
        return ResponseEntity.ok(supportedRoutines(tenant))
    }

    /** Only the routines sent with content of their own ([SUPPORTED_ROUTINES]). */
    private fun supportedRoutines(tenant: Tenant): List<RoutineDto> =
        routineSwitch.statuses(tenant).filter { it.kind in offeredRoutines }.map(::routineDto)

    /**
     * Answers the routine as it now stands, so the app can say when the first email goes. Switching
     * on is paid (402 `PAID_FEATURE`, the gate's own answer); switching off never is, so a tenant
     * whose plan lapsed can always stop the emails. That is why this handler carries no `@PaidFeature`.
     */
    @PutMapping("/routines/{kind}")
    fun setRoutine(@PathVariable kind: RoutineKind, @RequestBody body: RoutineUpdateRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        if (kind !in offeredRoutines) return ResponseEntity.notFound().build()
        if (body.enabled && !entitlement.isPaid(tenant)) {
            return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(mapOf("reason" to BillingReasons.PAID_FEATURE))
        }
        return when (val r = routineSwitch.set(tenant, kind, body.enabled, http.adminEmail())) {
            is SwitchResult.Refused -> conflict(r.reason)
            is SwitchResult.Done -> {
                log.info("tenant {}: routine {} switched {}", tenant.id, kind, if (body.enabled) "on" else "off")
                ResponseEntity.ok(routineDto(r.status))
            }
        }
    }

    private fun routineDto(s: RoutineStatus) =
        RoutineDto(s.kind, s.enabled, s.recipient, s.lastRunAt, s.available, s.unavailableReason, s.nextRunAt, s.firstSendSoon, s.enabledVia.name, s.enabledAt)

    // ---- activity ----

    @GetMapping("/activity")
    fun activity(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        http: HttpServletRequest,
    ): ResponseEntity<List<MessageDto>> {
        val tenant = tenant(http) ?: return unauthorized()
        return ResponseEntity.ok(messages.page(tenant.id, normalizedPage(page), normalizedSize(size)).map { messageDto(it, withBody = false) })
    }

    @GetMapping("/activity/{id}")
    fun message(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<MessageDto> {
        val tenant = tenant(http) ?: return unauthorized()
        val m = messages.find(tenant.id, id) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(messageDto(m, withBody = true))
    }

    private fun messageDto(m: QueuedMessage, withBody: Boolean) = MessageDto(
        id = m.id, routineKind = m.routineKind, recipient = m.recipient, subject = m.subject, scanJobId = m.scanJobId,
        createdAt = m.createdAt, sentAt = m.sentAt, lastError = m.lastError, sample = m.sample, writtenBy = m.writtenBy,
        proposalIds = m.proposalIds, renderedText = if (withBody) m.renderedText else null,
    )

    // ---- preferences ----

    @GetMapping("/preferences")
    fun preferences(http: HttpServletRequest): ResponseEntity<List<PreferenceDto>> {
        val tenant = tenant(http) ?: return unauthorized()
        val list = prefs.list(tenant.id)
        val emails = if (list.any { it.kind == PreferenceKind.IGNORE_SEAT }) seats.emails(tenant.id) else emptyMap()
        return ResponseEntity.ok(list.map { preferenceDto(it, emails) })
    }

    @PostMapping("/preferences")
    fun addPreference(@RequestBody body: PreferenceRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        val value = body.value.trim()
        val reason = body.reason?.trim()?.takeIf { it.isNotEmpty() }
        if (reason != null && reason.length > MAX_REASON) return badRequest("REASON_TOO_LONG")
        val seatId = when (body.kind) {
            PreferenceKind.IGNORE_SEAT -> {
                // A seat id, or the address the admin knows it by (Settings' add form); kept by id either way.
                val id = runCatching { UUID.fromString(value) }.getOrNull()
                    ?: seats.emails(tenant.id).entries.firstOrNull { it.value.equals(value, ignoreCase = true) }?.key
                    ?: return badRequest("UNKNOWN_SEAT")
                seats.find(tenant.id, id)?.id ?: return badRequest("UNKNOWN_SEAT")
            }
            PreferenceKind.IGNORE_KIND -> {
                if (FindingKind.entries.none { it.name == value }) return badRequest("UNKNOWN_KIND")
                null
            }
            PreferenceKind.IGNORE_OU -> {
                if (!value.startsWith("/") || value.length > MAX_OU_LENGTH) return badRequest("UNKNOWN_ORG_UNIT")
                null
            }
        }
        val stored = decisions.addPreference(tenant, body.kind, seatId?.toString() ?: value, reason, who(http, tenant)) ?: return conflict(ALREADY_SET)
        val emails = if (seatId != null) seats.emails(tenant.id) else emptyMap()
        return ResponseEntity.status(HttpStatus.CREATED).body(preferenceDto(stored, emails))
    }

    @DeleteMapping("/preferences/{id}")
    fun deletePreference(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<Void> {
        val tenant = tenant(http) ?: return unauthorized()
        if (!prefs.delete(tenant.id, id)) return ResponseEntity.notFound().build()
        return ResponseEntity.noContent().build()
    }

    private fun preferenceDto(p: Preference, emails: Map<UUID, String>): PreferenceDto {
        val label = if (p.kind == PreferenceKind.IGNORE_SEAT) runCatching { UUID.fromString(p.value) }.getOrNull()?.let(emails::get) ?: p.value else p.value
        return PreferenceDto(p.id, p.kind, p.value, label, p.reason, p.createdAt, p.createdBy)
    }

    // ---- settings ----

    @GetMapping("/settings")
    fun settings(http: HttpServletRequest): ResponseEntity<AgentSettingsDto> {
        val tenant = tenant(http) ?: return unauthorized()
        return ResponseEntity.ok(settingsDto(tenant))
    }

    @PutMapping("/settings")
    fun updateSettings(@RequestBody body: AgentSettingsUpdateDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        // A region only: a fixed offset would put every briefing an hour out for half the year.
        val zone = body.timeZone?.let { id ->
            runCatching { ZoneId.of(id.trim()) }.getOrNull()?.takeIf { it !is ZoneOffset } ?: return badRequest("UNKNOWN_TIME_ZONE")
        }
        zone?.let { tenants.setTimeZone(tenant.id, it) }
        body.namesInEmail?.let { tenants.setNamesInEmail(tenant.id, it, who(http, tenant)) }
        return ResponseEntity.ok(settingsDto(tenants.find(tenant.id) ?: tenant))
    }

    private fun settingsDto(t: Tenant) = AgentSettingsDto(t.timeZone.id, t.namesInEmail, props.agentName, props.actionsEnabled, executor.canSuspend(t.id), gates.suspensions(t))

    // ---- shared ----

    /** Turns proposals into DTOs with one address map, one SKU-name map and one findings read per request. */
    private inner class ProposalView(private val tenantId: UUID) {
        fun dtos(rows: List<Proposal>): List<ProposalDto> {
            if (rows.isEmpty()) return emptyList()
            val emails = seats.emails(tenantId)
            val skuNames = results.skuNamesForTenant(tenantId)
            val byFinding = findings.byIds(tenantId, rows.flatMap { it.findingIds }.toSet()).associateBy { it.id }
            val latest = if (props.actionsEnabled) actions.latestForProposals(tenantId, rows.map { it.id }) else emptyMap()
            // Spec §3.1: the release of a suspended seat and the departed-account review carry the leaver's summary.
            val onLeaver = rows.filter { p -> p.subjectId != null && leaverProposal(p, p.findingIds.mapNotNull(byFinding::get)) }
            val leaverSeats = onLeaver.mapNotNull { it.subjectId }.toSet()
            val leavers = if (leaverSeats.isEmpty()) emptyMap() else leavers(leaverSeats)
            val onLeaverIds = onLeaver.map { it.id }.toSet()
            // Ruling 659: a waiting schedule whose plan changed says what it would cost under the plan now; read once for the page,
            // and priced from one set of reads for all its rows (ruling 664).
            val planChanged = rows.filter { p -> p.state == ProposalState.APPROVED && p.schedule != null && p.kind == ProposalKind.RELEASE_LICENCE }
            val tenantNow = if (planChanged.isEmpty() || figures == null) null else tenants.find(tenantId)
            // Ruling 1071: an open or waiting release on a seat whose transfer is not over says so; read once for the page.
            val releaseSeats = rows.filter { it.kind == ProposalKind.RELEASE_LICENCE && it.state in OPEN_STATES }.mapNotNull { it.subjectId }.toSet()
            // Ruling 1096 (M-9): extra, like the leaver's summary; a failure leaves the page without the warning.
            val (unfinished, unresolved) = if (releaseSeats.isEmpty() || dataTransfers == null) emptySet<UUID>() to emptySet() else try {
                tenants.find(tenantId)?.let { dataTransfers.unfinishedSeats(it, releaseSeats) to dataTransfers.unresolvedSeats(it, releaseSeats) }
                    ?: (emptySet<UUID>() to emptySet())
            } catch (e: Exception) {
                log.warn("tenant {}: the transfer warning could not be read: {}", tenantId, e.javaClass.simpleName)
                emptySet<UUID>() to emptySet()
            }
            val currentFigures = tenantNow?.let { t -> currentFigures(t, planChanged.filter { ScheduleRules.planChanged(it.schedule!!, t) }) }.orEmpty()
            return rows.map { p ->
                val days = p.findingIds.firstNotNullOfOrNull { byFinding[it]?.details?.get("daysInactive") as? Number }?.toInt()
                ProposalDto(
                    id = p.id, kind = p.kind, subjectType = p.subjectType, seatId = p.subjectId,
                    primaryEmail = p.subjectId?.let(emails::get), skuId = p.skuId, skuName = p.skuId?.let { skuNames[it] },
                    monthlyMinor = p.monthlyMinor, currency = p.currency, provenance = p.provenance, realisable = p.realisable,
                    explanation = p.explanation, reviewUrl = p.reviewUrl, state = p.state, createdVia = p.createdVia,
                    createdAt = p.createdAt, expiresAt = p.expiresAt, daysInactive = days, findingIds = p.findingIds,
                    snoozedUntil = p.snoozedUntil, decidedAt = p.decidedAt, decidedBy = p.decidedBy, declineReason = p.declineReason,
                    holdReason = p.holdReason, latestAction = latest[p.id]?.let { ActionSummaryDto(it.id, it.outcome, it.reason, it.startedAt, it.finishedAt) },
                    undoOfActionId = p.undoOfActionId,
                    withdrawable = p.state == ProposalState.APPROVED && p.holdReason != HoldReason.UNKNOWN_OUTCOME &&
                        latest[p.id]?.outcome.let { it != ActionOutcome.RUNNING && it != ActionOutcome.UNKNOWN_OUTCOME },
                    addOn = AddOnRelease.of(p, p.findingIds.mapNotNull(byFinding::get)),
                    leaver = p.subjectId?.takeIf { p.id in onLeaverIds }?.let(leavers::get)?.summary?.toDto(),
                    reviewOf = if (p.kind == ProposalKind.REVIEW) ProposalKey.about(p.key) ?: p.findingIds.firstNotNullOfOrNull { byFinding[it]?.kind } else null,
                    // Only while it is still an approval: a withdrawn, expired, run or skipped row keeps its columns but is no longer "Scheduled".
                    schedule = p.schedule?.takeIf { p.state == ProposalState.APPROVED }?.let { ScheduleDto(it.scheduledFor, it.zone.id, it.dueAt, it.runBy, it.scheduledAt) },
                    // Spec §2: context beside the date field on a suspended leaver's release; nothing is suggested from it (ruling 607).
                    suspendedOn = p.subjectId?.takeIf { p.id in onLeaverIds && p.kind == ProposalKind.RELEASE_LICENCE }?.let(leavers::get)?.suspendedOn,
                    currentFigure = currentFigures[p.id],
                    transferUnfinished = true.takeIf { p.kind == ProposalKind.RELEASE_LICENCE && p.state in OPEN_STATES && p.subjectId in unfinished },
                    transferUnresolved = true.takeIf { p.kind == ProposalKind.RELEASE_LICENCE && p.state in OPEN_STATES && p.subjectId in unresolved },
                )
            }
        }

        /** Extra, like the leaver's summary: a pricing failure leaves the page's rows without it (logged by ids and type only). */
        private fun currentFigures(t: Tenant, rows: List<Proposal>): Map<UUID, CurrentFigureDto> = if (rows.isEmpty()) emptyMap() else try {
            figures?.current(t, rows).orEmpty().mapValues { (_, f) -> CurrentFigureDto(f.monthlyMinor, f.currency, f.provenance, f.realisable) }
        } catch (e: Exception) {
            log.warn("tenant {}: the current figures of proposals {} failed: {}", tenantId, rows.map { it.id }.sorted(), e.javaClass.simpleName)
            emptyMap()
        }

        /** A summary (and a suspension date) is extra: a failure building one leaves the proposal without it, never fails the answer (logged by seat id only). */
        private fun leavers(seatIds: Set<UUID>): Map<UUID, com.licencereclaim.adminlog.LeaverEntry> = try {
            tenants.find(tenantId)?.let { t -> leaverChecklists.entries(t, jobs.latestFinished(tenantId), seatIds) }.orEmpty()
        } catch (e: Exception) {
            log.warn("tenant {}: leaver summary failed for seats {}: {}", tenantId, seatIds.sorted(), e.javaClass.simpleName)
            emptyMap()
        }
    }

    /** A release resting on a suspended seat's finding, or the review of an account gone from the directory. */
    private fun leaverProposal(p: Proposal, findings: List<Finding>): Boolean = findings.any {
        (p.kind == ProposalKind.RELEASE_LICENCE && it.kind == FindingKind.SUSPENDED_STILL_LICENSED) ||
            (p.kind == ProposalKind.REVIEW && it.kind == FindingKind.USER_GONE)
    }

    /** Turns actions into DTOs with one address map, one SKU-name map, one proposals read and one undone-by read per request. */
    private inner class ActionView(private val tenantId: UUID) {
        fun dtos(rows: List<ActionRecord>, withCalls: Boolean): List<ActionDto> {
            if (rows.isEmpty()) return emptyList()
            val emails = seats.emails(tenantId)
            val skuNames = results.skuNamesForTenant(tenantId)
            val figures = proposals.byIds(tenantId, rows.map { it.proposalId }.distinct()).associateBy { it.id }
            val undoneBy = actions.undoneBy(tenantId, rows.map { it.id })
            val now = clock.instant()
            val transferRows = rows.filter { it.kind == ProposalKind.TRANSFER_DATA }.map { it.proposalId }
            val transferViews = if (transferRows.isEmpty() || dataTransfers == null) emptyMap() else try {
                tenants.find(tenantId)?.let { dataTransfers.views(it, transferRows) }.orEmpty()
            } catch (e: Exception) {
                log.warn("tenant {}: transfer rows could not be read: {}", tenantId, e.javaClass.simpleName)
                emptyMap()
            }
            return rows.map { a ->
                val p = figures[a.proposalId]
                // Only a done action with an inverse can be undone; the seat query is skipped for the rest.
                val later = if (a.outcome == ActionOutcome.DONE && ActionRules.inverseKind(a.kind) != null) actions.laterActionBlocksUndo(tenantId, a) else true
                ActionDto(
                    id = a.id, proposalId = a.proposalId, kind = a.kind, seatId = a.subjectId, primaryEmail = a.subjectId?.let(emails::get),
                    skuId = a.skuId, skuName = a.skuId?.let { skuNames[it] }, monthlyMinor = p?.monthlyMinor, currency = p?.currency,
                    outcome = a.outcome, reason = a.reason, approvedBy = a.approvedBy, approvedAt = a.approvedAt,
                    startedAt = a.startedAt, finishedAt = a.finishedAt, undoable = ActionRules.undoable(a, later, now),
                    undoOfActionId = a.undoOfActionId, undoneByActionId = undoneBy[a.id],
                    precheck = if (withCalls) a.precheck?.let { ActionCallDto(it.endpoint, it.verb, it.requestJson, it.status, it.responseJson) } else null,
                    write = if (withCalls) a.write?.let { ActionCallDto(it.endpoint, it.verb, it.requestJson, it.status, it.responseJson) } else null,
                    identity = if (withCalls) a.identity?.let { ActionCallDto(it.endpoint, it.verb, it.requestJson, it.status, it.responseJson) } else null,
                    scheduledFor = a.scheduled?.scheduledFor, scheduledZone = a.scheduled?.zone?.id,
                    dueAt = a.scheduled?.dueAt, scheduledAt = a.scheduled?.scheduledAt, runNowAt = a.runNowAt,
                    transfer = transferViews[a.proposalId]?.toDto(),
                    moreCalls = if (withCalls && a.moreCalls.isNotEmpty()) a.moreCalls.map { ActionCallDto(it.endpoint, it.verb, it.requestJson, it.status, it.responseJson) } else null,
                )
            }
        }
    }

    private fun findingDto(f: Finding, emails: Map<UUID, String>) = FindingDto(
        id = f.id, kind = f.kind, subjectType = f.subjectType, seatId = f.subjectId, primaryEmail = f.subjectId?.let(emails::get),
        skuId = f.skuId, monthlyMinor = f.monthlyMinor, currency = f.currency, provenance = f.provenance, confidence = f.confidence,
        details = f.details, firstSeenAt = f.firstSeenAt, lastSeenAt = f.lastSeenAt, firstScanJobId = f.firstScanJobId,
        lastScanJobId = f.lastScanJobId, resolvedAt = f.resolvedAt, adminState = f.adminState, snoozedUntil = f.snoozedUntil,
        ignoreReason = f.ignoreReason,
    )

    private fun tenant(http: HttpServletRequest): Tenant? = http.tenantId()?.let(tenants::find)

    /** Who to credit with a write: the signed-in admin, else whoever consented last. */
    private fun who(http: HttpServletRequest, tenant: Tenant): String? =
        (http.adminEmail() ?: credentials.adminEmail(tenant.id))?.trim()?.lowercase()

    /** The tenant's own calendar day: proposals' snoozes are compared with it. */
    private fun today(tenant: Tenant, now: Instant): LocalDate = now.atZone(tenant.timeZone).toLocalDate()

    private val ScanJob.finished: Boolean get() = status == ScanStatus.COMPLETE || status == ScanStatus.PARTIAL

    private fun <T> unauthorized(): ResponseEntity<T> = ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
    private fun conflict(reason: String): ResponseEntity<Any> = ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("reason" to reason))
    private fun badRequest(error: String): ResponseEntity<Any> = ResponseEntity.badRequest().body(mapOf("error" to error))

    companion object {
        /** A release still open or approved and waiting: what the transfer warning is shown on (ruling 1071). */
        private val OPEN_STATES = setOf(ProposalState.PROPOSED, ProposalState.APPROVED)
        const val BASE = "/api/v1/agent"
        const val NOTHING_TO_DO = "Nothing needs your attention."
        /**
         * Home's lead: the first of these the briefing has, as the template picks its headline. ADMIN_LOG last (ruling 215):
         * alone, it pairs with its own headline "Admin changes on {domain}", never "Nothing needs your attention". FLAGGED after it
         * (spec 2026-11-20 §4.2), with its own "Google's account warnings on {domain}". DRIVE_SHARING after FLAGGED (spec 2026-11-21
         * §6.4), with "Files shared outside {domain}". ALERT_CENTER last (alert center spec §5.3), with "Google's alerts on {domain}".
         */
        val LEAD_ORDER = listOf(BriefingPart.NUMBER, BriefingPart.PROPOSE, BriefingPart.CHANGES, BriefingPart.WATCH, BriefingPart.ADMIN_LOG, BriefingPart.FLAGGED, BriefingPart.DRIVE_SHARING, BriefingPart.ALERT_CENTER)
        const val ALREADY_SET = "ALREADY_SET"
        /** `PUT /proposals/{id}/schedule` without `scheduledFor` (a date, or an explicit null for Run now): ruling 632. */
        const val SCHEDULED_FOR_REQUIRED = "SCHEDULED_FOR_REQUIRED"
        /** POST approve or approve-all with a `scheduledFor` that is neither absent, null nor an ISO date (ruling 653). */
        const val SCHEDULED_FOR_INVALID = "SCHEDULED_FOR_INVALID"
        const val MAX_REASON = 200
        /** Most ids one approve-all takes. */
        const val MAX_BULK = 200
        /** Home's "done recently": what finished in this long, and how many of it. */
        val RECENT_ACTIONS_WINDOW: Duration = Duration.ofDays(7)
        const val MAX_RECENT_ACTIONS = 5
        const val DEFAULT_SNOOZE_DAYS = 7
        const val MAX_SNOOZE_DAYS = 90

        /**
         * The routines with content of their own. The monthly statement would send the weekly
         * briefing's text under another name, so it is neither listed nor switchable until it has
         * its content; the scheduler's code for it stays.
         */
        val SUPPORTED_ROUTINES = setOf(RoutineKind.WEEKLY_BRIEFING, RoutineKind.RENEWAL_COUNTDOWN, RoutineKind.CHANGES)
        const val MAX_FINDING_SNOOZE_DAYS = 366L
        const val MAX_OU_LENGTH = 1024
    }
}
