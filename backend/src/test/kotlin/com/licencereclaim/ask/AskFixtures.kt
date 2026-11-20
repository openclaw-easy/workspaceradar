package com.licencereclaim.ask

import com.licencereclaim.agent.AdminState
import com.licencereclaim.agent.CreatedVia
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKey
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.Proposal
import com.licencereclaim.agent.ProposalKey
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.SeatRow
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** Builders for the pure answer tests, and the honesty rule every answer that is not ANSWERED keeps (spec §1.1). */
object AskFixtures {
    val TENANT: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    val JOB: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000bb")
    /** 10:00 in Berlin: the scan's date is 19 November in the tenant's zone. */
    val STARTED: Instant = Instant.parse("2026-11-19T09:00:00Z")
    val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")

    fun scan(
        planType: PlanType = PlanType.UNKNOWN, renewalDate: LocalDate? = null, actions: Boolean = true, stale: Boolean = false,
        currency: Currency = Currency.EUR, startedAt: Instant = STARTED,
    ) = AskScan(
        jobId = JOB, startedAt = startedAt, scanOn = LocalDate.of(2026, 11, 19), ageDays = if (stale) 20 else 1, stale = stale,
        thresholdDays = 90, zone = BERLIN, today = LocalDate.of(2026, 11, 20), currency = currency, planType = planType,
        renewalDate = renewalDate, domain = "example.test", agent = "Radar", actionsEnabled = actions,
    )

    fun seat(n: Int): UUID = UUID.fromString(String.format(Locale.ROOT, "00000000-0000-0000-0000-%012d", n))

    fun row(
        n: Int, email: String = "user$n@example.test", state: DormancyState = DormancyState.DORMANT, suspended: Boolean = false,
        days: Int? = 120, minor: Long? = 1380, provenance: PriceProvenance? = PriceProvenance.LIST_PRICE_ESTIMATE, unpriced: Int = 0,
        skus: List<String> = listOf("1010020028"), misleading: Boolean = false, neverUsed: Boolean = false, neverSignedIn: Boolean = false,
    ) = SeatRow(
        seatId = seat(n), primaryEmail = email, orgUnitPath = "/", state = state, confidence = Confidence.HIGH, suspended = suspended,
        daysInactive = days, lastActivityAt = Instant.parse("2026-07-01T10:00:00Z"), determiningSignal = "gmail:timestamp_last_interaction",
        skuIds = skus, monthlyAmountMinor = minor, provenance = provenance, unpricedSkuCount = unpriced, lastLoginMisleading = misleading,
        neverUsed = neverUsed, neverSignedIn = neverSignedIn,
    )

    fun finding(
        kind: FindingKind, seat: UUID?, sku: String? = null, minor: Long? = null, currency: Currency? = minor?.let { Currency.EUR },
        provenance: PriceProvenance? = minor?.let { PriceProvenance.LIST_PRICE_ESTIMATE }, details: Map<String, Any?> = emptyMap(),
        lastScan: UUID = JOB, lastSeen: Instant = STARTED, state: AdminState = AdminState.OPEN,
    ) = Finding(
        id = UUID.randomUUID(), tenantId = TENANT, kind = kind, subjectType = if (seat == null) SubjectType.DOMAIN else SubjectType.SEAT,
        subjectId = seat, skuId = sku, key = FindingKey.of(kind, seat, sku), monthlyMinor = minor, currency = currency, provenance = provenance,
        confidence = Confidence.HIGH, details = details, firstSeenAt = STARTED, lastSeenAt = lastSeen, firstScanJobId = JOB, lastScanJobId = lastScan,
        resolvedAt = null, resolvedByScanJobId = null, adminState = state, snoozedUntil = null, ignoreReason = null,
    )

    fun proposal(
        kind: ProposalKind, seat: UUID?, rests: List<Finding>, sku: String? = null, minor: Long? = 1380,
        currency: Currency? = minor?.let { Currency.EUR }, about: FindingKind? = null, state: ProposalState = ProposalState.PROPOSED,
    ) = Proposal(
        id = UUID.randomUUID(), tenantId = TENANT, kind = kind, subjectType = if (seat == null) SubjectType.DOMAIN else SubjectType.SEAT,
        subjectId = seat, skuId = sku, key = ProposalKey.of(kind, seat, sku, about), findingIds = rests.map { it.id }, monthlyMinor = minor,
        currency = currency, provenance = minor?.let { PriceProvenance.LIST_PRICE_ESTIMATE }, realisable = Realisable.UNKNOWN_PLAN,
        explanation = "x", reviewUrl = null, state = state, createdVia = CreatedVia.RULES, createdAt = STARTED,
        expiresAt = STARTED.plusSeconds(14 * 86_400L), decidedAt = null, decidedBy = null, decidedVia = null, declineReason = null,
        snoozedUntil = null, doneDeclaredAt = null,
    )

    val FORBIDDEN_STARTS = listOf("No ", "Nobody", "None", "Every")

    private const val PREPOSITION = "(?:for|per|in|on|at|of|to|from|by|with|than|across|over|since)"

    /**
     * Ruling 339: "all", "each" or "every" said over a count of zero ("all 0", "Of the 0 …, all use", "0 of 0"): vacuous in any
     * state. Checked per sentence of the answer's sentence and notes.
     */
    private val VACUOUS = listOf(
        Regex("\\b(all|each|every|of the) 0\\b", RegexOption.IGNORE_CASE),
        Regex("\\b0 of 0\\b"),
        // Ruling 358: the quantifier said of the zero group itself ("0 admin accounts, all of them …", "0 accounts each use …"),
        // within three words of the 0 and with no preposition between, so "0 licences are priced for each month" passes.
        Regex("\\b0 (?:(?!$PREPOSITION\\b)[\\w-]+,? ){0,3}(?:all|each|every)\\b", RegexOption.IGNORE_CASE),
    )

    /**
     * Spec §1.1: what was not read, or not read completely, is never said as "none" or "every"; and no answer, in any state,
     * says "all", "each" or "every" over none (ruling 339). Returns [a] for chaining.
     */
    fun honest(a: AskAnswer): AskAnswer {
        if (a.state == AskState.UNKNOWN || a.state == AskState.PARTIAL || a.state == AskState.NOT_YET) {
            assertThat(FORBIDDEN_STARTS.none { a.sentence.startsWith(it) }).describedAs("${a.question} ${a.state}: \"${a.sentence}\"").isTrue()
        }
        val sentences = (listOf(a.sentence) + a.notes).flatMap { it.split(". ") }
        for (part in sentences) {
            assertThat(VACUOUS.none { it.containsMatchIn(part) }).describedAs("${a.question} ${a.state}, vacuous over zero: \"$part\"").isTrue()
        }
        return a
    }
}
