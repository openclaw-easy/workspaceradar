package com.licencereclaim.google

/**
 * Settings audit spec (2026-11-20) §1.1: the six checks and the ten Cloud Identity setting types they read, and nothing else.
 * Nothing outside [CHECKS] is ever requested. Per type: the fields Radar reads (everything else in a policy's value is
 * ignored, ruling 378) and Google's documented defaults, the only defaults Radar ever assumes (ruling 375).
 */
enum class SettingCheckId { TWO_SV, AUTO_FORWARDING, MAIL_APPS, THIRD_PARTY_APPS, DRIVE_SHARING, MARKETPLACE }

/**
 * One setting type. [defaults] holds only what Google documents: a key mapped to null is documented as unset (2SV's
 * `enforced_from`), a key absent has no documented default and is unknown without a policy. [merged] fields concatenate
 * across policies (Google's Merge reducer); every other field takes the value of the greatest `sortOrder` (Max).
 */
data class SettingType(val type: String, val fields: Set<String>, val defaults: Map<String, Any?>, val merged: Set<String> = emptySet())

/** One check: its types and the Admin console page it links to (ruling 387: the console home until a path is confirmed live). */
data class SettingCheck(val id: SettingCheckId, val types: List<SettingType>, val consoleUrl: String)

object PolicySettings {
    const val PREFIX = "settings/"

    /** Ruling 387: none of the six deep links was confirmed live on 2026-11-20 (plan Task 1, item 9), so every check links here. */
    const val CONSOLE_HOME = "https://admin.google.com/"

    const val TWO_SV_ENROLLMENT = "security.two_step_verification_enrollment"
    const val TWO_SV_ENFORCEMENT = "security.two_step_verification_enforcement"
    const val TWO_SV_FACTOR = "security.two_step_verification_enforcement_factor"
    const val AUTO_FORWARDING = "gmail.auto_forwarding"
    const val IMAP = "gmail.imap_access"
    const val POP = "gmail.pop_access"
    const val THIRD_PARTY_APPS = "api_controls.unconfigured_third_party_apps"
    const val DRIVE_SHARING = "drive_and_docs.external_sharing"
    const val MARKETPLACE_ACCESS = "workspace_marketplace.apps_access_options"
    const val MARKETPLACE_ALLOWLIST = "workspace_marketplace.apps_allowlist"

    val CHECKS: List<SettingCheck> = listOf(
        SettingCheck(
            SettingCheckId.TWO_SV,
            listOf(
                SettingType(TWO_SV_ENROLLMENT, setOf("allow_enrollment"), mapOf("allow_enrollment" to true)),
                SettingType(TWO_SV_ENFORCEMENT, setOf("enforced_from"), mapOf("enforced_from" to null)),
                SettingType(TWO_SV_FACTOR, setOf("allowed_sign_in_factor_set"), mapOf("allowed_sign_in_factor_set" to "ALL")),
            ),
            CONSOLE_HOME,
        ),
        SettingCheck(
            SettingCheckId.AUTO_FORWARDING,
            listOf(SettingType(AUTO_FORWARDING, setOf("enable_auto_forwarding", "allowed_forwarding_destination"), mapOf("enable_auto_forwarding" to true))),
            CONSOLE_HOME,
        ),
        SettingCheck(
            SettingCheckId.MAIL_APPS,
            listOf(
                SettingType(IMAP, setOf("enable_imap_access", "imap_access_restriction"), emptyMap()),
                SettingType(POP, setOf("enable_pop_access"), emptyMap()),
            ),
            CONSOLE_HOME,
        ),
        SettingCheck(SettingCheckId.THIRD_PARTY_APPS, listOf(SettingType(THIRD_PARTY_APPS, setOf("access_level"), emptyMap())), CONSOLE_HOME),
        SettingCheck(
            SettingCheckId.DRIVE_SHARING,
            listOf(
                SettingType(
                    DRIVE_SHARING, setOf("external_sharing_mode", "allow_publishing_files"),
                    mapOf("external_sharing_mode" to "ALLOWED", "allow_publishing_files" to true),
                ),
            ),
            CONSOLE_HOME,
        ),
        SettingCheck(
            SettingCheckId.MARKETPLACE,
            listOf(
                SettingType(MARKETPLACE_ACCESS, setOf("access_level"), mapOf("access_level" to "ALLOW_ALL")),
                SettingType(MARKETPLACE_ALLOWLIST, setOf("apps"), mapOf("apps" to emptyList<Any>()), merged = setOf("apps")),
            ),
            CONSOLE_HOME,
        ),
    )

    /** The ten types, in the order they are read. */
    val TYPES: List<String> = CHECKS.flatMap { c -> c.types.map { it.type } }

    fun check(id: SettingCheckId): SettingCheck = CHECKS.single { it.id == id }

    fun type(name: String): SettingType? = CHECKS.firstNotNullOfOrNull { c -> c.types.firstOrNull { it.type == name } }

    /** The checks whose every type is in [types]: the ones a scan read fully (ruling 381). */
    fun checksFullyIn(types: Set<String>): List<SettingCheck> = CHECKS.filter { c -> c.types.all { it.type in types } }

    /**
     * Ruling 372, live fact 2026-11-20: one type per listing, anchored, the `settings/` prefix optional. Dots are escaped for
     * the regular expression, and the backslash once more for the CEL string literal: `gmail\\.auto_forwarding`.
     */
    fun filterFor(type: String): String {
        require(type in TYPES) { "not one of the ten setting types" }
        return "setting.type.matches('^(settings/)?${type.replace(".", "\\\\.")}$')"
    }

    fun stripPrefix(type: String): String = type.removePrefix(PREFIX)

    /** Ruling 377: `orgUnits/{id}` (the Policy API) and `id:{id}` (the Directory) name the same unit. Blank is none. */
    fun normaliseOrgUnitId(raw: String?): String? {
        var id = raw?.trim() ?: return null
        id = id.removePrefix("orgUnits/").removePrefix("id:")
        return id.takeIf { it.isNotEmpty() }
    }

    /** Ruling 377: `enforcedFrom` and `enforced_from` are one field. */
    fun snakeCase(key: String): String = key.replace(CAMEL_HUMP) { "_" + it.value.lowercase() }.lowercase()

    /** The org unit ids a policy's CEL query names (`orgUnitId('…')`), normalised. */
    fun orgUnitIdsIn(query: String?): Set<String> =
        if (query == null) emptySet() else ORG_UNIT_IN_QUERY.findAll(query).mapNotNull { normaliseOrgUnitId(it.groupValues[1]) }.toSet()

    /**
     * Spec §1.3 and ruling 514: a policy applies to the whole of its unit only when it names one unit, no group, and its query
     * carries no other condition (a licence, a group, several clauses). Anything else applies to part of a unit: an exception.
     */
    fun appliesToWholeUnit(p: SettingPolicy): Boolean = wholeUnits(p).isNotEmpty()

    /**
     * The units [p] applies to wholly. With its one `orgUnit`: that unit, when the query carries no other condition. With no
     * `orgUnit` (Google sets it only for a single value): every unit of a query that is nothing but unit clauses joined by
     * `||`, each clause naming one unit and nothing else (ruling 537); each unit then holds it as its own value. Empty for a
     * group, a licence, `&&`, a negation or no unit at all: an exception.
     */
    fun wholeUnits(p: SettingPolicy): Set<String> {
        if (p.group != null) return emptySet()
        val q = p.query
        if (p.orgUnitId != null) return if (q == null || OTHER_CONDITION.none { it in q }) setOf(p.orgUnitId) else emptySet()
        if (q == null || OTHER_CONDITION.any { it != "||" && it in q }) return emptySet()
        val clauses = q.split("||")
        val ids = clauses.map { orgUnitIdsIn(it) }
        return if (ids.all { it.size == 1 } && clauses.size == ORG_UNIT_IN_QUERY.findAll(q).count()) ids.flatten().toSet() else emptySet()
    }

    private val CAMEL_HUMP = Regex("(?<=[a-z0-9])[A-Z]")
    private val ORG_UNIT_IN_QUERY = Regex("""orgUnitId\(\s*['"]([^'"]+)['"]\s*\)""")
    private val OTHER_CONDITION = listOf("groups", "group(", "licenses", "&&", "||", "!")
}
