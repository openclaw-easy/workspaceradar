package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.agent.AdminState
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.BriefingComposer
import com.licencereclaim.agent.BriefingFacts
import com.licencereclaim.agent.BriefingFactsBuilder
import com.licencereclaim.agent.BriefingPart
import com.licencereclaim.agent.BriefingService
import com.licencereclaim.agent.BriefingTemplate
import com.licencereclaim.agent.CreatedVia
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.Preference
import com.licencereclaim.agent.PreferenceKind
import com.licencereclaim.agent.Proposal
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalRules
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.ProposalText
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.agent.RoutineScheduler
import com.licencereclaim.agent.RoutineStatus
import com.licencereclaim.agent.RoutineSwitch
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.agent.SwitchResult
import com.licencereclaim.api.dto.AgentSettingsDto
import com.licencereclaim.api.dto.AgentSettingsUpdateDto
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
import com.licencereclaim.api.dto.ProposalDecision
import com.licencereclaim.api.dto.ProposalDto
import com.licencereclaim.api.dto.RoutineDto
import com.licencereclaim.api.dto.RoutineUpdateRequestDto
import com.licencereclaim.api.dto.WatchLineDto
import com.licencereclaim.billing.PaidFeature
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.HygieneRepository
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
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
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
 * approving is refused until step 2 wires execution, a review is marked done on the admin's word,
 * and every figure served is read from a stored finding, proposal or the scan's savings summary.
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
    private val hygiene: HygieneRepository,
    private val credentials: CredentialRepository,
    private val composer: BriefingComposer,
    private val briefings: BriefingService,
    private val routineSwitch: RoutineSwitch,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(AgentController::class.java)

    // ---- Home ----

    @GetMapping("/home")
    fun home(@RequestParam(required = false) jobId: UUID?, http: HttpServletRequest): ResponseEntity<HomeDto> {
        val tenant = tenant(http) ?: return unauthorized()
        val job = if (jobId != null) {
            jobs.find(tenant.id, jobId)?.takeIf { it.finished } ?: return ResponseEntity.notFound().build()
        } else jobs.latestFinished(tenant.id)
        val now = clock.instant()
        val today = today(tenant, now)
        val facts = job?.let { composer.factsFor(tenant, it, sample = false) }
        val open = proposals.open(tenant.id, now, today)
        val byId = open.associateBy { it.id }
        val top = facts?.proposals?.mapNotNull { byId[it.id] } ?: open.take(BriefingFactsBuilder.MAX_PROPOSALS)
        val releases = open.filter { it.kind == ProposalKind.RELEASE_LICENCE }
        val scanOn = facts?.scanOn ?: job?.startedAt?.atZone(tenant.timeZone)?.toLocalDate()
        val ctx = ProposalView(tenant.id)
        return ResponseEntity.ok(
            HomeDto(
                enabled = true,
                actionsEnabled = props.actionsEnabled,
                agentName = props.agentName,
                namesInEmail = tenant.namesInEmail,
                jobId = job?.id,
                scanStatus = job?.status,
                scanOn = scanOn,
                scanAgeDays = scanOn?.let { ChronoUnit.DAYS.between(it, today) },
                stale = job?.startedAt?.isBefore(now.minus(RoutineScheduler.STALE_AFTER)) ?: false,
                lead = if (job != null && facts != null) lead(tenant, job, facts) else null,
                number = facts?.let(::number),
                proposals = ctx.dtos(top),
                proposalCount = open.size,
                releaseCount = releases.size,
                // In the tenant's currency only: a proposal made before a currency change keeps its own figure.
                releaseMonthlyMinor = releases.filter { it.currency == tenant.currency }.mapNotNull { it.monthlyMinor }.takeIf { it.isNotEmpty() }?.sum(),
                currency = tenant.currency,
                changes = facts?.let(::changeLines).orEmpty(),
                watch = facts?.let(::watchLines).orEmpty(),
                findingCounts = findings.countsByKind(tenant.id),
                routines = routineSwitch.statuses(tenant).map(::routineDto),
                sampleSentAt = tenant.sampleBriefingSentAt,
            ),
        )
    }

    /** The NUMBER lead when there is one, else PROPOSE, else CHANGES, in the briefing's own words for this scan. */
    private fun lead(tenant: Tenant, job: ScanJob, facts: BriefingFacts): LeadDto {
        val stored = briefings.textFor(tenant, job, facts)
        val part = listOf(BriefingPart.NUMBER, BriefingPart.PROPOSE, BriefingPart.CHANGES).firstOrNull { it in facts.parts() }
            ?: return LeadDto(stored.text.headline, NOTHING_TO_DO, stored.writtenBy)
        val text = stored.text.leads[part]
        return LeadDto(stored.text.headline, text ?: BriefingTemplate.lead(part, facts), if (text == null) WrittenBy.TEMPLATE else stored.writtenBy)
    }

    private fun number(f: BriefingFacts) = NumberDto(
        count = f.idle.count, monthlyMinor = f.idle.monthlyMinor, currency = f.currency, unpricedCount = f.idle.unpricedCount,
        estimated = f.idle.estimated, ignoredCount = f.idleIgnored, realisableNowMinor = f.realisableNowMinor,
        realisableAtRenewalMinor = f.realisableAtRenewalMinor, planType = f.planType, renewalDate = f.renewalDate, thresholdDays = f.thresholdDays,
    )

    private fun changeLines(f: BriefingFacts): List<ChangeLineDto> {
        val c = f.changes
        fun money(minor: Long?) = minor to minor?.let { f.currency }
        return listOf(
            Triple("BECAME_DORMANT", c.becameDormant.count, money(c.becameDormant.monthlyMinor)),
            Triple("RETURNED_TO_ACTIVITY", c.returnedToActivity, money(null)),
            Triple("RELEASED", c.released.count, money(c.released.monthlyMinor)),
            Triple("NEW_USERS", c.newUsers, money(null)),
            Triple("USERS_GONE", c.usersGone, money(null)),
            Triple("NEW_ADMIN_ROLES", c.newAdminRoles, money(null)),
            Triple("NEW_OUTSIDE_FORWARDING", c.newOutsideForwarding, money(null)),
        ).filter { it.second > 0 }.map { (kind, count, m) -> ChangeLineDto(kind, count, m.first, m.second) }
    }

    private fun watchLines(f: BriefingFacts): List<WatchLineDto> {
        val w = f.watch
        val risk = w.atRiskBeforeRenewal
        return listOf(
            WatchLineDto(FindingKind.AT_RISK_BEFORE_RENEWAL, risk.count, risk.monthlyMinor, risk.monthlyMinor?.let { f.currency }, w.daysToRenewal),
            WatchLineDto(FindingKind.NEVER_USED_LICENCE, w.neverUsedInGrace, null, null, null),
            WatchLineDto(FindingKind.NO_2SV, w.withoutTwoSv, null, null, null),
            WatchLineDto(FindingKind.ADMIN_ROLE, w.adminRoles, null, null, null),
        ).filter { it.count > 0 }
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
        val rows = proposals.page(tenant.id, state, now, today(tenant, now), normalizedPage(page), normalizedSize(size))
        return ResponseEntity.ok(ProposalView(tenant.id).dtos(rows))
    }

    /**
     * The admin proposes a release or a suspension themselves, from the People table (spec §5.3).
     * The same guards as the rules, except the cool-down and the admin's own ignore list: they asked.
     */
    @PostMapping("/proposals")
    fun createProposal(@RequestBody body: CreateProposalRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        if (body.kind != ProposalKind.RELEASE_LICENCE && body.kind != ProposalKind.SUSPEND_USER) return badRequest("KIND_NOT_PROPOSABLE")
        val skuId = body.skuId?.trim()?.takeIf { it.isNotEmpty() }
        if (body.kind == ProposalKind.RELEASE_LICENCE && skuId == null) return badRequest("SKU_REQUIRED")
        val seat = seats.find(tenant.id, body.seatId) ?: return ResponseEntity.notFound().build()
        val now = clock.instant()
        val created = jobs.inTenantLock<CreateOutcome>(tenant.id) {
            val job = jobs.latestFinished(tenant.id) ?: return@inTenantLock Refusal(NO_SCAN)
            val verdict = results.verdicts(tenant.id, job.id).firstOrNull { it.seatId == seat.id } ?: return@inTenantLock Refusal(NOT_ELIGIBLE)
            val admin = hygiene.seats(tenant.id, job.id).any { it.seatId == seat.id && it.admin == true }
            val connected = credentials.adminEmail(tenant.id)?.trim()?.equals(seat.primaryEmail.trim(), ignoreCase = true) == true
            val suspended = verdict.suspended || seat.suspended
            val holds = skuId == null || skuId in results.seatLicenceSkus(tenant.id, job.id)[seat.id].orEmpty()
            if (admin || connected || verdict.state == DormancyState.ACTIVE || !holds || (body.kind == ProposalKind.SUSPEND_USER && suspended)) {
                return@inTenantLock Refusal(NOT_ELIGIBLE)
            }
            val idle = findings.open(tenant.id).filter { it.subjectId == seat.id && it.kind in FindingKind.IDLE_KINDS }
            val days = idle.firstNotNullOfOrNull { it.details["daysInactive"]?.toString() } ?: verdict.daysInactive?.toString()
            val candidate = if (body.kind == ProposalKind.RELEASE_LICENCE) {
                val line = results.savingsLines(tenant.id, job.id).firstOrNull { it.seatId == seat.id && it.skuId == skuId }
                val minor = line?.monthlyAmount?.minorUnits
                val currency = line?.monthlyAmount?.currency ?: tenant.currency
                val skuName = results.skuNames(tenant.id, job.id)[skuId] ?: skuId!!
                ProposalCandidate(
                    ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat.id, skuId, idle.map { it.id },
                    minor, minor?.let { currency }, line?.provenance?.takeIf { minor != null && it != PriceProvenance.UNPRICED },
                    ProposalRules.realisable(tenant.planType, minor),
                    BY_YOU + ProposalText.release(suspended, days, skuName, minor, currency, tenant.planType, tenant.renewalDate),
                )
            } else {
                ProposalCandidate(
                    ProposalKind.SUSPEND_USER, SubjectType.SEAT, seat.id, null, idle.map { it.id }, null, null, null,
                    Realisable.NONE, BY_YOU + ProposalText.suspend(days),
                )
            }
            if (candidate.key in proposals.openKeys(tenant.id)) return@inTenantLock Refusal(ALREADY_PROPOSED)
            val id = proposals.insertAll(tenant.id, listOf(candidate), now, now.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)), CreatedVia.ADMIN)
                .singleOrNull() ?: return@inTenantLock Refusal(ALREADY_PROPOSED)
            Created(id)
        }
        return when (created) {
            is Refusal -> conflict(created.reason)
            is Created -> {
                log.info("tenant {}: proposal {} created by the admin", tenant.id, created.id)
                ResponseEntity.status(HttpStatus.CREATED).body(ProposalView(tenant.id).dtos(listOfNotNull(proposals.find(tenant.id, created.id))).single())
            }
        }
    }

    private sealed interface CreateOutcome
    private data class Refusal(val reason: String) : CreateOutcome
    private data class Created(val id: UUID) : CreateOutcome

    @PostMapping("/proposals/{id}/decision")
    fun decide(@PathVariable id: UUID, @RequestBody body: DecisionRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        val p = proposals.find(tenant.id, id) ?: return ResponseEntity.notFound().build()
        val by = who(http, tenant)
        val now = clock.instant()
        val reason = body.reason?.trim()?.takeIf { it.isNotEmpty() }
        if (reason != null && reason.length > MAX_REASON) return badRequest("REASON_TOO_LONG")
        val ok = when (body.decision) {
            ProposalDecision.APPROVE -> {
                if (p.kind == ProposalKind.REVIEW) return conflict(NOT_APPROVABLE)
                if (!props.actionsEnabled) return conflict(ACTIONS_UNAVAILABLE)
                proposals.decide(tenant.id, id, ProposalState.APPROVED, by, DecisionChannel.APP, null, null, now)
            }
            ProposalDecision.DECLINE -> {
                val declined = proposals.decide(tenant.id, id, ProposalState.DECLINED, by, DecisionChannel.APP, reason, null, now)
                if (declined && body.never == true) learnNever(tenant, p, reason, by, now)
                declined
            }
            ProposalDecision.SNOOZE -> {
                val days = body.snoozeDays ?: DEFAULT_SNOOZE_DAYS
                if (days !in 1..MAX_SNOOZE_DAYS) return badRequest("SNOOZE_DAYS_OUT_OF_RANGE")
                val until = today(tenant, now).plusDays(days.toLong())
                val wakeUp = until.atStartOfDay(tenant.timeZone).toInstant()
                proposals.snooze(tenant.id, id, until, wakeUp.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS)))
            }
            ProposalDecision.DONE -> {
                if (p.kind != ProposalKind.REVIEW) return conflict(NOT_A_REVIEW)
                proposals.markDone(tenant.id, id, now)
            }
        }
        if (!ok) return conflict(ALREADY_DECIDED)
        log.info("tenant {}: proposal {} {}", tenant.id, id, body.decision)
        return ResponseEntity.noContent().build()
    }

    /**
     * "Never for this one": the seat (or, for a domain review, the kind of finding) goes on the
     * ignore list, so the rules stop proposing on it, and its other open release or suspension
     * proposals are withdrawn with the same reason.
     */
    private fun learnNever(tenant: Tenant, p: Proposal, reason: String?, by: String?, now: Instant) {
        val seat = p.subjectId
        if (p.subjectType == SubjectType.SEAT && seat != null) {
            prefs.add(tenant.id, PreferenceKind.IGNORE_SEAT, seat.toString(), reason, by)
            withdrawSeatProposals(tenant, seat, reason, by, now)
        } else {
            aboutKind(p)?.let { prefs.add(tenant.id, PreferenceKind.IGNORE_KIND, it.name, reason, by) }
        }
    }

    private fun withdrawSeatProposals(tenant: Tenant, seat: UUID, reason: String?, by: String?, now: Instant) {
        proposals.openForSeat(tenant.id, seat)
            .filter { it.state == ProposalState.PROPOSED && (it.kind == ProposalKind.RELEASE_LICENCE || it.kind == ProposalKind.SUSPEND_USER) }
            .forEach { proposals.decide(tenant.id, it.id, ProposalState.DECLINED, by, DecisionChannel.APP, reason, null, now) }
    }

    /** The finding kind a REVIEW is about: the key's fourth part ([com.licencereclaim.agent.ProposalKey]). */
    private fun aboutKind(p: Proposal): FindingKind? =
        p.key.split('|').getOrNull(3)?.let { name -> FindingKind.entries.firstOrNull { it.name == name } }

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
        val rows = findings.page(tenant.id, kind, includeResolved, seatId, normalizedPage(page), normalizedSize(size))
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
        if (!findings.setAdminState(tenant.id, id, body.state, body.until, reason)) return ResponseEntity.notFound().build()
        return ResponseEntity.noContent().build()
    }

    // ---- routines ----

    @GetMapping("/routines")
    fun routines(http: HttpServletRequest): ResponseEntity<List<RoutineDto>> {
        val tenant = tenant(http) ?: return unauthorized()
        return ResponseEntity.ok(routineSwitch.statuses(tenant).map(::routineDto))
    }

    /** Answers the routine as it now stands, so the app can say when the first email goes. */
    @PaidFeature
    @PutMapping("/routines/{kind}")
    fun setRoutine(@PathVariable kind: RoutineKind, @RequestBody body: RoutineUpdateRequestDto, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = tenant(http) ?: return unauthorized()
        return when (val r = routineSwitch.set(tenant, kind, body.enabled, http.adminEmail())) {
            is SwitchResult.Refused -> conflict(r.reason)
            is SwitchResult.Done -> {
                log.info("tenant {}: routine {} switched {}", tenant.id, kind, if (body.enabled) "on" else "off")
                ResponseEntity.ok(routineDto(r.status))
            }
        }
    }

    private fun routineDto(s: RoutineStatus) =
        RoutineDto(s.kind, s.enabled, s.recipient, s.lastRunAt, s.available, s.unavailableReason, s.nextRunAt, s.firstSendSoon)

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
                val id = runCatching { UUID.fromString(value) }.getOrNull() ?: return badRequest("UNKNOWN_SEAT")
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
        val by = who(http, tenant)
        val stored = prefs.add(tenant.id, body.kind, if (seatId != null) seatId.toString() else value, reason, by) ?: return conflict(ALREADY_SET)
        seatId?.let { withdrawSeatProposals(tenant, it, reason, by, clock.instant()) }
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

    private fun settingsDto(t: Tenant) = AgentSettingsDto(t.timeZone.id, t.namesInEmail, props.agentName, props.actionsEnabled)

    // ---- shared ----

    /** Turns proposals into DTOs with one address map, one SKU-name map and one findings read per request. */
    private inner class ProposalView(private val tenantId: UUID) {
        fun dtos(rows: List<Proposal>): List<ProposalDto> {
            if (rows.isEmpty()) return emptyList()
            val emails = seats.emails(tenantId)
            val skuNames = results.skuNamesForTenant(tenantId)
            val byFinding = findings.byIds(tenantId, rows.flatMap { it.findingIds }.toSet()).associateBy { it.id }
            return rows.map { p ->
                val days = p.findingIds.firstNotNullOfOrNull { byFinding[it]?.details?.get("daysInactive") as? Number }?.toInt()
                ProposalDto(
                    id = p.id, kind = p.kind, subjectType = p.subjectType, seatId = p.subjectId,
                    primaryEmail = p.subjectId?.let(emails::get), skuId = p.skuId, skuName = p.skuId?.let { skuNames[it] },
                    monthlyMinor = p.monthlyMinor, currency = p.currency, provenance = p.provenance, realisable = p.realisable,
                    explanation = p.explanation, reviewUrl = p.reviewUrl, state = p.state, createdVia = p.createdVia,
                    createdAt = p.createdAt, expiresAt = p.expiresAt, daysInactive = days, findingIds = p.findingIds,
                    snoozedUntil = p.snoozedUntil, decidedAt = p.decidedAt, declineReason = p.declineReason,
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
        const val BASE = "/api/v1/agent"
        const val NOTHING_TO_DO = "Nothing needs your attention."
        const val BY_YOU = "Proposed by you. "
        const val NOT_ELIGIBLE = "NOT_ELIGIBLE"
        const val NO_SCAN = "NO_SCAN"
        const val ALREADY_PROPOSED = "ALREADY_PROPOSED"
        const val ALREADY_DECIDED = "ALREADY_DECIDED"
        const val ACTIONS_UNAVAILABLE = "ACTIONS_UNAVAILABLE"
        const val NOT_A_REVIEW = "NOT_A_REVIEW"
        const val NOT_APPROVABLE = "NOT_APPROVABLE"
        const val ALREADY_SET = "ALREADY_SET"
        const val MAX_REASON = 200
        const val DEFAULT_SNOOZE_DAYS = 7
        const val MAX_SNOOZE_DAYS = 90
        const val MAX_FINDING_SNOOZE_DAYS = 366L
        const val MAX_OU_LENGTH = 1024
    }
}

/**
 * The one switch for the agent's API: with `agent.enabled` false every path under
 * [AgentController.BASE] is 404, signed in or not, before the paid-feature gate or any handler runs.
 */
@Component
class AgentApiGuard(private val props: AgentProperties, private val objectMapper: ObjectMapper) : HandlerInterceptor {
    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        if (props.enabled) return true
        response.status = HttpStatus.NOT_FOUND.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write(objectMapper.writeValueAsString(mapOf("error" to "not_found")))
        return false
    }
}

@Configuration
class AgentApiWebConfig(private val guard: AgentApiGuard) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(guard).addPathPatterns("${AgentController.BASE}/**").order(Ordered.HIGHEST_PRECEDENCE)
    }
}
