package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

enum class FindingKind {
    DORMANT_SEAT, SUSPENDED_STILL_LICENSED, NEVER_USED_LICENCE, AT_RISK_BEFORE_RENEWAL, UNUSED_AI_ADDON,
    UNASSIGNED_SEAT, SHARED_MAILBOX_ON_PAID_SEAT, EDITION_OVERSIZED, MAIL_FORWARDED_OUTSIDE,
    NO_2SV, ADMIN_ROLE, THIRD_PARTY_APP, NEW_USER, USER_GONE, SOLE_SUPER_ADMIN, SUPER_ADMIN_NOT_SIGNING_IN, ADDON_ON_IDLE_SEAT,
    ADMIN_NO_PASSKEY, SUPER_ADMIN_NO_RECOVERY, MAIL_DNS_GAP,
    SETTING_2SV_NOT_ENFORCED, SETTING_FORWARDING_OUTSIDE, SETTING_MAIL_APPS_UNUSED, SETTING_DRIVE_PUBLIC_LINKS, SETTING_MARKETPLACE_ANY_APP,
    ADMIN_ROLE_VIA_GROUP, DRIVE_FILES_PUBLIC,
    DEVICE_ON_LEAVER, DEVICE_COMPROMISED,
    GROUP_OPEN_TO_INTERNET, GROUP_OUTSIDE_MEMBERS, GROUP_OWNED_BY_LEAVERS;

    /**
     * Kinds whose findings carry a monthly figure. The figures are NOT additive across kinds (a seat
     * can be DORMANT_SEAT and NEVER_USED_LICENCE at once); the only set anyone sums is [IDLE_KINDS].
     */
    val carriesFigure: Boolean get() = this in FIGURE_KINDS

    companion object {
        val FIGURE_KINDS = setOf(DORMANT_SEAT, SUSPENDED_STILL_LICENSED, NEVER_USED_LICENCE, UNUSED_AI_ADDON, UNASSIGNED_SEAT, SHARED_MAILBOX_ON_PAID_SEAT, EDITION_OVERSIZED, ADDON_ON_IDLE_SEAT)

        /** The additive pair: DORMANT_SEAT + SUSPENDED_STILL_LICENSED equals the dashboard's idle figure. */
        val IDLE_KINDS = setOf(DORMANT_SEAT, SUSPENDED_STILL_LICENSED)

        /** The kinds the hygiene report produces: a scan that could not read it can neither find nor resolve them. */
        val HYGIENE_KINDS = setOf(NO_2SV, ADMIN_ROLE, THIRD_PARTY_APP, SOLE_SUPER_ADMIN, SUPER_ADMIN_NOT_SIGNING_IN, ADMIN_NO_PASSKEY)

        /** Settings audit spec §1.5 (ruling 381): each settings kind and the check whose full read it needs. */
        val SETTING_CHECKS: Map<FindingKind, SettingCheckId> = mapOf(
            SETTING_2SV_NOT_ENFORCED to SettingCheckId.TWO_SV,
            SETTING_FORWARDING_OUTSIDE to SettingCheckId.AUTO_FORWARDING,
            SETTING_MAIL_APPS_UNUSED to SettingCheckId.MAIL_APPS,
            SETTING_DRIVE_PUBLIC_LINKS to SettingCheckId.DRIVE_SHARING,
            SETTING_MARKETPLACE_ANY_APP to SettingCheckId.MARKETPLACE,
        )

        /**
         * The kinds the security reads produce, as [HYGIENE_KINDS]: a scan that did not fully read what one needs (its check, or
         * for [ADMIN_ROLE_VIA_GROUP] the roles) can neither find nor resolve it. Only with the security-reads gate on.
         */
        val SETTINGS_KINDS: Set<FindingKind> = SETTING_CHECKS.keys + ADMIN_ROLE_VIA_GROUP

        /** Drive sharing spec (2026-11-21) §6.1, §7.2: the kinds the Drive log read produces, only with its gate on. */
        val DRIVE_KINDS: Set<FindingKind> = setOf(DRIVE_FILES_PUBLIC)

        /** Mobile devices spec (2026-11-21) §5: the kinds the device read produces, only with its gate on (ruling 1001). */
        val DEVICE_KINDS: Set<FindingKind> = setOf(DEVICE_ON_LEAVER, DEVICE_COMPROMISED)
        /** Groups audit spec (2026-11-21) §4: the kinds the groups read produces, only with its gate on. */
        val GROUPS_KINDS: Set<FindingKind> = setOf(GROUP_OPEN_TO_INTERNET, GROUP_OUTSIDE_MEMBERS, GROUP_OWNED_BY_LEAVERS)
    }
}

enum class SubjectType { SEAT, DOMAIN }
enum class AdminState { OPEN, SNOOZED, IGNORED }

/**
 * Ruling 542 (review fix 6): with the security reads turned off for a tenant, its settings findings and their reviews are
 * neither resolved nor shown: they stay as they were, out of Home, the lists and the briefing, and come back as they stand if
 * the reads are turned on again. Drive sharing spec §7.2 (ruling 676): the same for the Drive kinds with `DRIVE_SHARING_ENABLED`
 * off; mobile devices spec §5 (ruling 1001): the device kinds with `MOBILE_DEVICES_ENABLED` off. Every reader asks
 * `FeatureGates.hiddenKinds` for the tenant's set once and filters by it, in SQL for a paged list.
 */
object SettingsVisibility {
    /** The finding kinds hidden for a tenant: the settings kinds with the reads off, the Drive kinds with Drive sharing off, the device kinds with the device read off, the groups kinds with the groups audit off. */
    fun hiddenKinds(securityReads: Boolean, driveSharing: Boolean, mobileDevices: Boolean, groupsAudit: Boolean): Set<FindingKind> =
        (if (securityReads) emptySet() else FindingKind.SETTINGS_KINDS) + (if (driveSharing) emptySet() else FindingKind.DRIVE_KINDS) +
            (if (mobileDevices) emptySet() else FindingKind.DEVICE_KINDS) + (if (groupsAudit) emptySet() else FindingKind.GROUPS_KINDS)

    fun hidden(f: Finding, hidden: Set<FindingKind>): Boolean = f.kind in hidden

    fun hidden(p: Proposal, hidden: Set<FindingKind>): Boolean = ProposalKey.about(p.key) in hidden

    fun findings(list: List<Finding>, hidden: Set<FindingKind>): List<Finding> = list.filterNot { hidden(it, hidden) }

    fun proposals(list: List<Proposal>, hidden: Set<FindingKind>): List<Proposal> = list.filterNot { hidden(it, hidden) }
}

/** Stable identity of a situation across scans (spec §2.1). */
object FindingKey {
    fun of(kind: FindingKind, subjectId: UUID?, skuId: String?): String =
        listOf(kind.name, subjectId?.toString() ?: "domain", skuId ?: "").joinToString("|")
}

/** What a producer found on one scan, before it is matched to stored findings. */
data class FindingCandidate(
    val kind: FindingKind,
    val subjectType: SubjectType,
    val subjectId: UUID?,
    val skuId: String?,
    val monthlyMinor: Long?,
    val currency: Currency?,
    val provenance: PriceProvenance?,
    val confidence: Confidence,
    val details: Map<String, Any?> = emptyMap(),
) {
    val key: String get() = FindingKey.of(kind, subjectId, skuId)
    init {
        require((monthlyMinor == null) == (currency == null)) { "money needs a currency" }
        require((monthlyMinor == null) == (provenance == null)) { "a figure needs a provenance, and only a figure" }
        require((subjectType == SubjectType.SEAT) == (subjectId != null)) { "a SEAT finding names a seat; a DOMAIN one does not" }
    }
}

data class Finding(
    val id: UUID,
    val tenantId: UUID,
    val kind: FindingKind,
    val subjectType: SubjectType,
    val subjectId: UUID?,
    val skuId: String?,
    val key: String,
    val monthlyMinor: Long?,
    val currency: Currency?,
    val provenance: PriceProvenance?,
    val confidence: Confidence,
    val details: Map<String, Any?>,
    val firstSeenAt: Instant,
    val lastSeenAt: Instant,
    val firstScanJobId: UUID,
    val lastScanJobId: UUID,
    val resolvedAt: Instant?,
    val resolvedByScanJobId: UUID?,
    val adminState: AdminState,
    val snoozedUntil: LocalDate?,
    val ignoreReason: String?,
) {
    val open: Boolean get() = resolvedAt == null
}

/** [TRANSFER_DATA]: a suspended leaver's Drive (and calendar) to a colleague (data transfer spec 2026-11-21); only ever inserted APPROVED. */
enum class ProposalKind { RELEASE_LICENCE, SUSPEND_USER, UNSUSPEND_USER, REASSIGN_LICENCE, REVIEW, TRANSFER_DATA }
enum class ProposalState { PROPOSED, APPROVED, EXECUTED, FAILED, SKIPPED_CHANGED, DECLINED, EXPIRED }
enum class Realisable { NOW, AT_RENEWAL, UNKNOWN_PLAN, NONE }
enum class DecisionChannel { APP, EMAIL_REPLY, SIGNED_LINK }
enum class CreatedVia { RULES, ADMIN }

/** What the admin can do with a proposal in the app. */
enum class ProposalDecision { DECLINE, SNOOZE, DONE, APPROVE }

object ProposalKey {
    fun of(kind: ProposalKind, subjectId: UUID?, skuId: String?, about: FindingKind? = null): String =
        listOf(kind.name, subjectId?.toString() ?: "domain", skuId ?: "", about?.name ?: "").joinToString("|")

    /** The finding kind a review's key is about; null for any other key, or a review keyed before reviews named one. */
    fun about(key: String): FindingKind? =
        key.split('|').takeIf { it.size == 4 && it[0] == ProposalKind.REVIEW.name }?.get(3)?.let { n -> FindingKind.entries.firstOrNull { it.name == n } }

    /** The licence a release's key names; null for any other key. */
    fun releasedSku(key: String): String? =
        key.split('|').takeIf { it.size == 4 && it[0] == ProposalKind.RELEASE_LICENCE.name }?.get(2)?.ifEmpty { null }
}

data class ProposalCandidate(
    val kind: ProposalKind,
    val subjectType: SubjectType,
    val subjectId: UUID?,
    val skuId: String?,
    val findingIds: List<UUID>,
    val monthlyMinor: Long?,
    val currency: Currency?,
    val provenance: PriceProvenance?,
    val realisable: Realisable,
    val explanation: String,
    val reviewUrl: String? = null,
    /** For REVIEW: the kind of finding the review is about, so two reviews of one seat do not share a key. */
    val about: FindingKind? = null,
) {
    val key: String get() = ProposalKey.of(kind, subjectId, skuId, about)
}

data class Proposal(
    val id: UUID,
    val tenantId: UUID,
    val kind: ProposalKind,
    val subjectType: SubjectType,
    val subjectId: UUID?,
    val skuId: String?,
    val key: String,
    val findingIds: List<UUID>,
    val monthlyMinor: Long?,
    val currency: Currency?,
    val provenance: PriceProvenance?,
    val realisable: Realisable,
    val explanation: String,
    val reviewUrl: String?,
    val state: ProposalState,
    val createdVia: CreatedVia,
    val createdAt: Instant,
    val expiresAt: Instant,
    val decidedAt: Instant?,
    val decidedBy: String?,
    val decidedVia: DecisionChannel?,
    val declineReason: String?,
    val snoozedUntil: LocalDate?,
    val doneDeclaredAt: Instant?,
    val holdReason: HoldReason? = null,
    val undoOfActionId: UUID? = null,
    /** Set on an APPROVED row that runs on a date (scheduled actions spec §1, ruling 600); null for an immediate approval. */
    val schedule: Schedule? = null,
    /** When the admin chose Run now on this approval's schedule (ruling 657); null when it never had one or ran on its date. */
    val runNowAt: Instant? = null,
)

/**
 * An approval's date (scheduled actions spec §1.2–§1.4, §7): due at 06:00 on [scheduledFor] in [zone], the tenant's zone when it
 * was scheduled (ruling 604), never run at or after [runBy] (ruling 606), under the [plan] and [renewal] it was approved for
 * (ruling 609). [scheduledAt] is the latest date decision (ruling 613).
 */
data class Schedule(
    val scheduledFor: LocalDate,
    val zone: ZoneId,
    val dueAt: Instant,
    val runBy: Instant,
    val plan: PlanType,
    val renewal: LocalDate?,
    val scheduledAt: Instant,
) {
    init { require(runBy.isAfter(dueAt)) { "a schedule's window ends after it is due" } }
}

/**
 * [ADMIN_ALERT]: admin-log poll spec (2026-11-21) §4.3, the same-day security alert. Queued by the daily read of the admin log
 * ([AdminAlertService]), never by the calendar sweep; off unless an admin switches it on.
 */
enum class RoutineKind { WEEKLY_BRIEFING, RENEWAL_COUNTDOWN, CHANGES, MONTHLY_SAVINGS_STATEMENT, ADMIN_ALERT }
/** How a routine came on: by the admin in the app, or with the first paid subscription. */
enum class RoutineVia { APP, UPGRADE }
enum class PreferenceKind { IGNORE_SEAT, IGNORE_OU, IGNORE_KIND }

data class Preference(
    val id: UUID,
    val tenantId: UUID,
    val kind: PreferenceKind,
    val value: String,
    val reason: String?,
    val createdAt: Instant,
    val createdBy: String?,
)
