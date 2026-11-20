package com.licencereclaim.security

import com.licencereclaim.google.OrgUnit
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.SettingCheck
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.google.SettingPolicy
import com.licencereclaim.google.SettingType
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Ordered by severity: the worst of several wins (ruling 374). */
enum class Verdict { OK, UNKNOWN, RISKY }

enum class VerdictSource { POLICY, DEFAULT, EVIDENCE, NONE }

/** The org units one scan read, by normalised id; each unit's ancestry is followed up to the root, a loop cut short. */
class OrgUnitTree(val units: List<OrgUnit>) {
    private val byId = units.associateBy { it.id }
    private val byPath = units.associateBy { it.path }

    val root: OrgUnit? get() = units.firstOrNull { it.parentId == null && it.path == "/" }

    fun unit(id: String): OrgUnit? = byId[id]

    fun byPath(path: String): OrgUnit? = byPath[path]

    /** [id] and its ancestors, nearest first. */
    fun ancestry(id: String): List<String> {
        val out = mutableListOf<String>()
        var current = byId[id]
        while (current != null && current.id !in out) {
            out += current.id
            current = current.parentId?.let { byId[it] }
        }
        return out
    }
}

/**
 * What Radar already holds (spec §1.4, ruling 376), by org unit path, used only in the risky direction: how many seats
 * of a unit Google's sign-in log shows forwarding mail outside the domain, and the units where someone used IMAP or POP in
 * the usage window. Absence proves nothing.
 */
data class SettingsEvidence(
    val forwardingOutsideSeats: Map<String, Int> = emptyMap(),
    val imapUsedIn: Set<String> = emptySet(),
    val popUsedIn: Set<String> = emptySet(),
)

/**
 * One check's verdict for one org unit. [facts] holds only whitelisted reduced values (booleans, enum names, a date, counts;
 * ruling 378) and `base_verdict`, the unit's verdict before its exceptions. [exceptions]: the group, licence or other partial
 * rules laid over it; [riskyExceptions]: how many of them were judged risky.
 */
data class OuVerdict(
    val check: SettingCheckId,
    val orgUnitId: String,
    val verdict: Verdict,
    val source: VerdictSource,
    val facts: Map<String, Any>,
    val exceptions: Int,
    val riskyExceptions: Int,
    val unknownReason: String?,
)

/**
 * Settings audit spec §1.3, pure: the effective value of one check per org unit, from the policies of its types.
 *
 * 1. Base policies: those that apply to a whole unit ([PolicySettings.appliesToWholeUnit]) on the unit or an ancestor.
 * 2. Base value per field: from the base policy with the greatest `sortOrder` carrying it (merged fields concatenate);
 *    else the documented default; else unknown (ruling 375). Two or more candidates without a readable order: unknown.
 * 3. Exceptions: every other policy of the check's types that reaches the unit (on it or an ancestor, or naming no unit),
 *    each laid over the base where its order is greater, and judged on its own (ruling 514).
 * 4. The worst of the base and every exception wins: a partial rule can make a unit risky, never fine (ruling 374).
 * 5. Evidence (§1.4) then upgrades, never downgrades.
 */
object SettingsReducer {

    fun verdicts(
        check: SettingCheck,
        policies: List<SettingPolicy>,
        tree: OrgUnitTree,
        evidence: SettingsEvidence,
        scanStart: Instant,
        education: Boolean,
    ): List<OuVerdict> {
        val types = check.types.map { it.type }.toSet()
        val relevant = policies.filter { it.settingType in types }
        return tree.units.map { unit -> verdictFor(check, unit, relevant, tree, evidence, scanStart, education) }
    }

    /** Where one field's value came from. [order]: the sort order of the policy it came from, null for a default or unknown. */
    private enum class From { POLICY, DEFAULT, EVIDENCE, UNKNOWN }

    private data class Field(val value: Any?, val from: From, val order: BigDecimal? = null, val reason: String? = null)

    /** Every field of the check, keyed `type/field`. */
    private class Values(val fields: Map<String, Field>) {
        fun get(type: String, field: String): Field = fields["$type/$field"] ?: Field(null, From.UNKNOWN, reason = "NO_DEFAULT")
        fun with(type: String, field: String, f: Field) = Values(fields + ("$type/$field" to f))
    }

    private data class Judgement(val verdict: Verdict, val reason: String?, val facts: Map<String, Any>, val fromPolicy: Boolean, val fromEvidence: Boolean)

    private fun verdictFor(
        check: SettingCheck, unit: OrgUnit, policies: List<SettingPolicy>, tree: OrgUnitTree, evidence: SettingsEvidence,
        scanStart: Instant, education: Boolean,
    ): OuVerdict {
        val ancestry = tree.ancestry(unit.id).toSet()
        val (whole, partial) = policies.partition(PolicySettings::appliesToWholeUnit)
        // A policy on several units (no `orgUnit`, unit clauses joined by `||`) is each one's own value (ruling 537).
        val base = whole.filter { p -> PolicySettings.wholeUnits(p).any { it in ancestry } }
        val exceptions = partial.filter { reaches(it, ancestry) }

        var values = Values(check.types.flatMap { t -> t.fields.map { f -> "${t.type}/$f" to baseField(t, f, base) } }.toMap())
        values = withMailAppEvidence(check, values, unit.path, evidence)

        val baseJudgement = judge(check.id, values, scanStart, education)
        val exceptionJudgements = exceptions.map { e -> judge(check.id, laidOver(values, e, check), scanStart, education) }
        var verdict = (exceptionJudgements.map { it.verdict } + baseJudgement.verdict).maxBy { it.ordinal }
        val decidedByException = verdict != baseJudgement.verdict
        var source = when {
            verdict == Verdict.UNKNOWN -> VerdictSource.NONE
            decidedByException -> VerdictSource.POLICY
            baseJudgement.fromEvidence -> VerdictSource.EVIDENCE
            baseJudgement.fromPolicy -> VerdictSource.POLICY
            else -> VerdictSource.DEFAULT
        }
        val facts = baseJudgement.facts.toMutableMap()
        facts["base_verdict"] = baseJudgement.verdict.name

        // Ruling 376: Google's own sign-in log shows a seat here forwarding outside; whatever the policy says, it is allowed.
        if (check.id == SettingCheckId.AUTO_FORWARDING) {
            val seen = evidence.forwardingOutsideSeats[unit.path] ?: 0
            if (seen > 0) {
                facts["forwarding_seen"] = seen
                if (verdict != Verdict.RISKY) { verdict = Verdict.RISKY; source = VerdictSource.EVIDENCE }
            }
        }
        val reason = if (verdict == Verdict.UNKNOWN) {
            baseJudgement.reason.takeIf { baseJudgement.verdict == Verdict.UNKNOWN } ?: exceptionJudgements.firstOrNull { it.verdict == Verdict.UNKNOWN }?.reason ?: "NO_DEFAULT"
        } else null
        return OuVerdict(
            check.id, unit.id, verdict, source, facts, exceptions.size, exceptionJudgements.count { it.verdict == Verdict.RISKY }, reason,
        )
    }

    /** A partial policy reaches a unit when it sits on it or an ancestor, or names no unit at all (then it may reach any). */
    private fun reaches(p: SettingPolicy, ancestry: Set<String>): Boolean {
        val named = setOfNotNull(p.orgUnitId) + PolicySettings.orgUnitIdsIn(p.query)
        return named.isEmpty() || named.any { it in ancestry }
    }

    private fun baseField(type: SettingType, field: String, base: List<SettingPolicy>): Field {
        val carrying = base.filter { it.settingType == type.type && it.value.containsKey(field) }
        if (carrying.isEmpty()) {
            return if (type.defaults.containsKey(field)) Field(type.defaults[field], From.DEFAULT) else Field(null, From.UNKNOWN, reason = "NO_DEFAULT")
        }
        if (field in type.merged) {
            val merged = carrying.flatMap { (it.value[field] as? List<*>).orEmpty() }
            return Field(merged, From.POLICY, carrying.mapNotNull { it.sortOrder }.maxOrNull())
        }
        if (carrying.size > 1 && carrying.any { it.sortOrder == null }) return Field(null, From.UNKNOWN, reason = "ORDER_UNKNOWN")
        val winner = carrying.maxBy { it.sortOrder ?: BigDecimal.ZERO }
        return Field(winner.value[field], From.POLICY, winner.sortOrder)
    }

    /** The base with [e]'s fields where its order is greater than the base field's, or either order is unknown (conservative). */
    private fun laidOver(values: Values, e: SettingPolicy, check: SettingCheck): Values {
        val type = check.types.single { it.type == e.settingType }
        var out = values
        for (field in type.fields) {
            if (!e.value.containsKey(field)) continue
            val current = out.get(type.type, field)
            val wins = e.sortOrder == null || current.order == null || e.sortOrder > current.order
            if (!wins) continue
            val value = if (field in type.merged) (current.value as? List<*>).orEmpty() + (e.value[field] as? List<*>).orEmpty() else e.value[field]
            out = out.with(type.type, field, Field(value, From.POLICY, e.sortOrder))
        }
        return out
    }

    /** Ruling 376: someone used IMAP (or POP) here in the usage window, so it is on here, whatever Radar could not read. */
    private fun withMailAppEvidence(check: SettingCheck, values: Values, path: String, evidence: SettingsEvidence): Values {
        if (check.id != SettingCheckId.MAIL_APPS) return values
        var out = values
        if (path in evidence.imapUsedIn && out.get(PolicySettings.IMAP, IMAP_ON).value != true) {
            out = out.with(PolicySettings.IMAP, IMAP_ON, Field(true, From.EVIDENCE))
        }
        if (path in evidence.popUsedIn && out.get(PolicySettings.POP, POP_ON).value != true) {
            out = out.with(PolicySettings.POP, POP_ON, Field(true, From.EVIDENCE))
        }
        return out
    }

    // ---- the six judgements ----

    private fun judge(check: SettingCheckId, v: Values, scanStart: Instant, education: Boolean): Judgement = when (check) {
        SettingCheckId.TWO_SV -> twoSv(v, scanStart)
        SettingCheckId.AUTO_FORWARDING -> forwarding(v)
        SettingCheckId.MAIL_APPS -> mailApps(v)
        SettingCheckId.THIRD_PARTY_APPS -> thirdPartyApps(v)
        SettingCheckId.DRIVE_SHARING -> drive(v)
        SettingCheckId.MARKETPLACE -> marketplace(v, education)
    }

    /** A builder for one judgement: the facts it may state, and whether a policy or evidence decided anything. */
    private class Facts {
        val map = linkedMapOf<String, Any>()
        var policy = false
        var evidence = false
        fun used(f: Field) { if (f.from == From.POLICY) policy = true; if (f.from == From.EVIDENCE) evidence = true }
        fun done(verdict: Verdict, reason: String? = null) = Judgement(verdict, reason, map, policy, evidence)
    }

    private fun bool(f: Field): Boolean? = f.value as? Boolean
    private fun enumName(f: Field): String? = (f.value as? String)?.takeIf { ENUM_NAME.matches(it) }
    private fun unknown(f: Field) = f.from == From.UNKNOWN

    /**
     * Ruling 384: not enforced is `enforced_from` unset or after the scan, or enrollment disallowed. Methods are shown only.
     * The source counts only the fields that decided the verdict (ruling 563): risky, the risky ones; fine, both.
     */
    private fun twoSv(v: Values, scanStart: Instant): Judgement {
        val facts = Facts()
        val from = v.get(PolicySettings.TWO_SV_ENFORCEMENT, "enforced_from")
        val enrol = v.get(PolicySettings.TWO_SV_ENROLLMENT, "allow_enrollment")
        val factor = v.get(PolicySettings.TWO_SV_FACTOR, "allowed_sign_in_factor_set")
        var reason: String? = null
        val enforced: Boolean? = when {
            unknown(from) -> { reason = from.reason; null }
            from.value == null -> false
            else -> instantOf(from.value)?.let { at -> facts.map["enforced_from"] = at.atZone(ZoneOffset.UTC).toLocalDate().toString(); !at.isAfter(scanStart) }
                ?: run { reason = "UNREADABLE_VALUE"; null }
        }
        enforced?.let { facts.map["enforced"] = it }
        val allow = bool(enrol)
        allow?.let { facts.map["allow_enrollment"] = it }
        if (allow == null) reason = reason ?: if (unknown(enrol)) enrol.reason else "UNREADABLE_VALUE"
        enumName(factor)?.let { facts.map["allowed_sign_in_factor_set"] = it }
        return when {
            allow == false || enforced == false -> {
                if (allow == false) facts.used(enrol)
                if (enforced == false) facts.used(from)
                facts.done(Verdict.RISKY)
            }
            allow == null || enforced == null -> facts.done(Verdict.UNKNOWN, reason)
            else -> { facts.used(from); facts.used(enrol); facts.done(Verdict.OK) }
        }
    }

    private fun forwarding(v: Values): Judgement {
        val facts = Facts()
        val enable = v.get(PolicySettings.AUTO_FORWARDING, "enable_auto_forwarding").also(facts::used)
        val dest = v.get(PolicySettings.AUTO_FORWARDING, "allowed_forwarding_destination")
        val on = bool(enable) ?: return facts.done(Verdict.UNKNOWN, if (unknown(enable)) enable.reason else "UNREADABLE_VALUE")
        facts.map["enable_auto_forwarding"] = on
        if (!on) return facts.done(Verdict.OK)
        facts.used(dest)
        if (unknown(dest)) return facts.done(Verdict.UNKNOWN, dest.reason)
        val name = enumName(dest)
        name?.let { facts.map["allowed_forwarding_destination"] = it }
        return when (name) {
            "ANY_ADDRESS" -> facts.done(Verdict.RISKY)
            "INTERNAL_ADDRESSES" -> facts.done(Verdict.OK)
            else -> facts.done(Verdict.UNKNOWN, "UNRECOGNISED_VALUE")
        }
    }

    /** Spec §1.5: never risky on its own; the facts carry whether each protocol is on and how Radar knows (ruling 383). */
    private fun mailApps(v: Values): Judgement {
        val facts = Facts()
        val imap = v.get(PolicySettings.IMAP, IMAP_ON).also(facts::used)
        val pop = v.get(PolicySettings.POP, POP_ON).also(facts::used)
        fun protocol(name: String, f: Field): Boolean? = bool(f)?.also { on ->
            facts.map[name] = if (on) "ON" else "OFF"
            facts.map["${name}_source"] = f.from.name
        }
        val imapOn = protocol("imap", imap)
        val popOn = protocol("pop", pop)
        val restriction = v.get(PolicySettings.IMAP, "imap_access_restriction")
        (restriction.value as? Map<*, *>)?.let { r ->
            (r["allow_all_mail_clients"] as? Boolean)?.let { facts.map["allow_all_mail_clients"] = it }
            (r["allowed_oauth_mail_client_list"] as? List<*>)?.let { facts.map["allowed_mail_clients"] = it.size }
        }
        return if (imapOn == null || popOn == null) facts.done(Verdict.UNKNOWN, "NO_DEFAULT") else facts.done(Verdict.OK)
    }

    /** Ruling 382: shown, never judged, until the live shape of "allow any app" is known. */
    private fun thirdPartyApps(v: Values): Judgement {
        val facts = Facts()
        val level = v.get(PolicySettings.THIRD_PARTY_APPS, "access_level").also(facts::used)
        val name = enumName(level)
        name?.let { facts.map["access_level"] = it }
        return facts.done(Verdict.UNKNOWN, if (name != null) "NOT_JUDGED" else level.reason ?: "UNREADABLE_VALUE")
    }

    /** Ruling 385: risky only with sharing outside allowed and publishing to anyone with the link allowed. */
    private fun drive(v: Values): Judgement {
        val facts = Facts()
        val mode = v.get(PolicySettings.DRIVE_SHARING, "external_sharing_mode").also(facts::used)
        val name = enumName(mode)
        name?.let { facts.map["external_sharing_mode"] = it }
        return when (name) {
            "DISALLOWED", "ALLOWLISTED_DOMAINS" -> facts.done(Verdict.OK)
            "ALLOWED" -> {
                val publish = v.get(PolicySettings.DRIVE_SHARING, "allow_publishing_files").also(facts::used)
                val on = bool(publish)
                on?.let { facts.map["allow_publishing_files"] = it }
                when (on) {
                    true -> facts.done(Verdict.RISKY)
                    false -> facts.done(Verdict.OK)
                    null -> facts.done(Verdict.UNKNOWN, if (unknown(publish)) publish.reason else "UNREADABLE_VALUE")
                }
            }
            null -> facts.done(Verdict.UNKNOWN, if (unknown(mode)) mode.reason else "UNREADABLE_VALUE")
            else -> facts.done(Verdict.UNKNOWN, "UNRECOGNISED_VALUE")
        }
    }

    /** Ruling 386: ALLOW_ALL is risky; on an Education domain Google's default is not known to Radar. */
    private fun marketplace(v: Values, education: Boolean): Judgement {
        val facts = Facts()
        val level = v.get(PolicySettings.MARKETPLACE_ACCESS, "access_level").also(facts::used)
        val apps = (v.get(PolicySettings.MARKETPLACE_ALLOWLIST, "apps").value as? List<*>).orEmpty()
        facts.map["allowlisted_apps"] = apps.count { (it as? Map<*, *>)?.get("access") != "BLOCKED" }
        apps.count { (it as? Map<*, *>)?.get("access") == "BLOCKED" }.takeIf { it > 0 }?.let { facts.map["blocked_apps"] = it }
        if (level.from == From.DEFAULT && education) return facts.done(Verdict.UNKNOWN, "EDUCATION_DEFAULT")
        val name = enumName(level)
        name?.let { facts.map["access_level"] = it }
        return when (name) {
            "ALLOW_ALL" -> facts.done(Verdict.RISKY)
            "ALLOW_LISTED_APPS", "ALLOW_NONE" -> facts.done(Verdict.OK)
            null -> facts.done(Verdict.UNKNOWN, if (unknown(level)) level.reason else "UNREADABLE_VALUE")
            else -> facts.done(Verdict.UNKNOWN, "UNRECOGNISED_VALUE")
        }
    }

    /** An RFC 3339 time, or a bare date at UTC midnight; anything else is unreadable. */
    private fun instantOf(value: Any?): Instant? {
        val text = value as? String ?: return null
        return runCatching { Instant.parse(text) }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(text).toInstant() }.getOrNull()
            ?: runCatching { LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
    }

    private const val IMAP_ON = "enable_imap_access"
    private const val POP_ON = "enable_pop_access"
    private val ENUM_NAME = Regex("[A-Z][A-Z0-9_]{0,63}")
}
