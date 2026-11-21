package com.licencereclaim.drive

import com.licencereclaim.google.DriveEvent
import com.licencereclaim.google.DriveLogEvents

/**
 * Drive sharing spec (2026-11-21) §2.4: what one event of a requested name counts as. PUBLIC, LINK, PUBLISHED, OUTSIDE and
 * MEMBER_OUTSIDE are exposures; NARROWED_LINK and NARROWED_PUBLISH are a link or a publication taken back, which only
 * "since restricted again" reads.
 */
enum class DriveKind { PUBLIC, LINK, PUBLISHED, OUTSIDE, MEMBER_OUTSIDE, NARROWED_LINK, NARROWED_PUBLISH;
    val exposure: Boolean get() = this != NARROWED_LINK && this != NARROWED_PUBLISH
    /** §6.1: open to anyone, what the finding is about. */
    val openToAnyone: Boolean get() = this == PUBLIC || this == LINK || this == PUBLISHED
}

/**
 * One event's kind. [outsideDomain]: the outside domain the kind names (OUTSIDE, MEMBER_OUTSIDE), lower-cased, null when Google
 * named none (OUTSIDE through `visibility_change = external`). [memberAddress]: MEMBER_OUTSIDE's outside person, lower-cased,
 * held in memory only so that people are counted once; never stored, logged or recorded. [toString] holds the kind and domain.
 */
data class Classified(val kind: DriveKind, val outsideDomain: String?, val memberAddress: String?) {
    override fun toString(): String = "Classified($kind, $outsideDomain)"
}

/** Spec §2.4, row for row. Pure: no clock, no I/O. "Outside" means a domain not in the tenant's own domains (ruling 657). */
object DriveClassifier {
    private const val PUBLIC_ON_THE_WEB = "public_on_the_web"
    private const val PEOPLE_WITH_LINK = "people_with_link"
    private const val PRIVATE = "private"
    private const val NONE = "none"
    private const val ALL = "all"
    private val STILL_OPEN = setOf(PUBLIC_ON_THE_WEB, PEOPLE_WITH_LINK)
    private val IN_DOMAIN = setOf("public_in_the_domain", "people_within_domain_with_link")
    private val MEMBER_ADDED = setOf("add_to_shared_drive", "change_roles", "re_share")
    private val DOMAIN = Regex("""[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?)+""")
    private const val MAX_DOMAIN = 253

    fun classify(e: DriveEvent, ownDomains: Set<String>): Classified? {
        fun p(name: String) = e.params[name]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        fun outside(domain: String?) = domain != null && domain != ALL && domain !in ownDomains
        val newValue = p("new_value")
        return when {
            DriveLogEvents.isVisibility(e.name) -> when {
                newValue == PUBLIC_ON_THE_WEB -> Classified(DriveKind.PUBLIC, null, null)
                newValue == PEOPLE_WITH_LINK -> Classified(DriveKind.LINK, null, null)
                newValue in IN_DOMAIN && outside(domain(p("target_domain"))) -> Classified(DriveKind.OUTSIDE, domain(p("target_domain")), null)
                // Ruling 659: an in-domain value with an own, `all`, missing or unreadable domain is internal. Ruling 748: not
                // restricted again when the event's resulting `visibility` says the file is still open to anyone.
                (newValue == PRIVATE || newValue in IN_DOMAIN) && p("visibility") !in STILL_OPEN -> Classified(DriveKind.NARROWED_LINK, null, null)
                else -> null
            }
            DriveLogEvents.isAccessScope(e.name) -> {
                // Ruling 660: only a link switched on counts, with its kind from the file's visibility.
                if (p("old_value") != NONE || newValue == null || newValue == NONE) return null
                when {
                    p("visibility") == PUBLIC_ON_THE_WEB -> Classified(DriveKind.PUBLIC, null, null)
                    p("visibility") == PEOPLE_WITH_LINK -> Classified(DriveKind.LINK, null, null)
                    outside(domain(p("target_domain"))) -> Classified(DriveKind.OUTSIDE, domain(p("target_domain")), null)
                    else -> null
                }
            }
            DriveLogEvents.isUserAccess(e.name) -> {
                if (newValue == null || newValue == NONE) return null
                val target = targetDomain(p("target_user"))
                when {
                    target != null && target !in ownDomains -> Classified(DriveKind.OUTSIDE, target, null)
                    // Ruling 661: Google's own word that the file became external, through a group for example; no domain named.
                    p("visibility_change") == "external" -> Classified(DriveKind.OUTSIDE, null, null)
                    else -> null
                }
            }
            e.name == DriveLogEvents.PUBLISH -> {
                val publish = p("new_publish_visibility")
                when {
                    publish == PUBLIC_ON_THE_WEB -> Classified(DriveKind.PUBLISHED, null, null)
                    newValue == NONE || publish == "nobody" || publish == "public_in_the_domain" -> Classified(DriveKind.NARROWED_PUBLISH, null, null)
                    else -> null
                }
            }
            e.name == DriveLogEvents.MEMBERSHIP -> {
                val role = p("added_role")
                val target = p("target_user")
                val domain = targetDomain(target)
                // Ruling 686: an added role Google did not name is not counted as one.
                if (p("membership_change_type") in MEMBER_ADDED && role != null && role != NONE && domain != null && domain !in ownDomains) {
                    Classified(DriveKind.MEMBER_OUTSIDE, domain, target)
                } else null
            }
            else -> null
        }
    }

    /** `target_user`'s domain: an address's, or a bare domain; null for anything that is neither. */
    fun targetDomain(target: String?): String? {
        val t = target?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return domain(if ('@' in t) t.substringAfterLast('@') else t)
    }

    /** A plausible domain name, lower-cased, or null. */
    fun domain(raw: String?): String? =
        raw?.trim()?.lowercase()?.trimEnd('.')?.takeIf { it.length <= MAX_DOMAIN && DOMAIN.matches(it) }
}
