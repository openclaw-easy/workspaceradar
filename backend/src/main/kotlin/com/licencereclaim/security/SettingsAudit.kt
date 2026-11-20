package com.licencereclaim.security

import com.licencereclaim.google.OrgUnit
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.persistence.SecurityReadScanRecord
import com.licencereclaim.persistence.SecurityReadStatus
import com.licencereclaim.persistence.SecurityReadView
import java.util.UUID

/**
 * Everything the agent's producers read of one scan's security reads (settings audit spec §1.5, §2), from stored rows only:
 * the view itself, each seat's org unit path (the Directory's as stored today, the only place a user's unit is named; for an
 * older scan that is today's unit, not the one the person was in then), the seats active on
 * the scan (not suspended, not archived: a verdict that is not suspended), and whether the mail-app keys were read.
 */
data class SecurityFacts(
    val view: SecurityReadView,
    val pathBySeat: Map<UUID, String>,
    val activeSeats: Set<UUID>,
    /** The scan read the IMAP and POP keys (`optional_signals_dropped` false): only then is "nobody used it" a fact. */
    val mailAppKeysRead: Boolean,
    /** `imap` / `pop` to the seats seen using it inside the usage window ([com.licencereclaim.persistence.SecurityReadRepository.mailAppUse]). */
    val mailAppUse: Map<String, Set<UUID>>,
    /** The usage window in days: the scan's dormancy threshold. */
    val usageWindowDays: Int,
)

/** One org unit a check calls risky, holding [activeUsers] active seats; [viaException] when only a group, licence or other partial rule makes it so. */
data class RiskyUnit(val path: String, val activeUsers: Int, val viaException: Boolean, val seats: Set<UUID>)

/** Pure helpers over [SecurityFacts] shared by the findings and the Security API, so both count the same seats. */
object SettingsAudit {
    /** The DTO and finding lists are cut here (spec §1.5); the rest is a count. */
    const val MAX_UNITS = 20

    /** Ruling 381: a check counts only when the org units were read and every one of its types was. */
    fun fullyRead(scan: SecurityReadScanRecord, check: SettingCheckId): Boolean =
        scan.orgUnits == SecurityReadStatus.READ && PolicySettings.check(check).types.all { it.type in scan.readTypes }

    /** The active seats of each unit, by unit id; a unit's own people, never its sub-units'. */
    fun activeSeatsByUnit(units: List<OrgUnit>, pathBySeat: Map<UUID, String>, activeSeats: Set<UUID>): Map<String, Set<UUID>> {
        val byPath = activeSeats.mapNotNull { s -> pathBySeat[s]?.let { it to s } }.groupBy({ it.first }, { it.second })
        return units.associate { u -> u.id to byPath[u.path].orEmpty().toSet() }
    }

    /**
     * Ruling 380: the units [check] calls RISKY that hold at least one active seat; an empty unit harms nobody today. Units
     * risky by their own value come first, then by people, then by path.
     */
    fun riskyUnits(facts: SecurityFacts, check: SettingCheckId): List<RiskyUnit> {
        if (!fullyRead(facts.view.scan, check)) return emptyList()
        val tree = OrgUnitTree(facts.view.orgUnits)
        val seats = activeSeatsByUnit(facts.view.orgUnits, facts.pathBySeat, facts.activeSeats)
        return facts.view.verdicts.filter { it.check == check && it.verdict == Verdict.RISKY }.mapNotNull { v ->
            val unit = tree.unit(v.orgUnitId) ?: return@mapNotNull null
            val active = seats[unit.id].orEmpty()
            if (active.isEmpty()) return@mapNotNull null
            RiskyUnit(unit.path, active.size, viaException(v), active)
        }.sortedWith(compareBy<RiskyUnit> { it.viaException }.thenByDescending { it.activeUsers }.thenBy { it.path })
    }

    /** Risky only through a group, licence or other partial rule: the unit's own value is not, and no evidence made it so. */
    fun viaException(v: OuVerdict): Boolean =
        v.verdict == Verdict.RISKY && v.source != VerdictSource.EVIDENCE && v.facts["base_verdict"] != Verdict.RISKY.name

    /**
     * Spec §1.5, ruling 383: per unit holding an active seat, the protocols on by an explicit policy that nobody there used in the
     * usage window. Only when the check was fully read and the mail-app keys were read; empty otherwise, which proves nothing.
     */
    fun unusedMailApps(facts: SecurityFacts): List<Pair<RiskyUnit, List<String>>> {
        if (!facts.mailAppKeysRead || !fullyRead(facts.view.scan, SettingCheckId.MAIL_APPS)) return emptyList()
        val tree = OrgUnitTree(facts.view.orgUnits)
        val seats = activeSeatsByUnit(facts.view.orgUnits, facts.pathBySeat, facts.activeSeats)
        val usedIn = facts.mailAppUse.mapValues { (_, s) -> s.mapNotNull { facts.pathBySeat[it] }.toSet() }
        return facts.view.verdicts.filter { it.check == SettingCheckId.MAIL_APPS }.mapNotNull { v ->
            val unit = tree.unit(v.orgUnitId) ?: return@mapNotNull null
            val active = seats[unit.id].orEmpty()
            if (active.isEmpty()) return@mapNotNull null
            val protocols = PROTOCOLS.filter { p ->
                v.facts[p] == "ON" && v.facts["${p}_source"] == "POLICY" && unit.path !in usedIn[p].orEmpty()
            }
            if (protocols.isEmpty()) null else RiskyUnit(unit.path, active.size, false, active) to protocols.map { it.uppercase() }
        }.sortedWith(compareByDescending<Pair<RiskyUnit, List<String>>> { it.first.activeUsers }.thenBy { it.first.path })
    }

    private val PROTOCOLS = listOf("imap", "pop")
}
