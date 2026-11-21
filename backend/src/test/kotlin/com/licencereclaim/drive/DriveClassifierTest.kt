package com.licencereclaim.drive

import com.licencereclaim.google.DriveEvent
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.google.DriveLogEvents.ACCESS_SCOPE
import com.licencereclaim.google.DriveLogEvents.ACCESS_SCOPE_HR
import com.licencereclaim.google.DriveLogEvents.MEMBERSHIP
import com.licencereclaim.google.DriveLogEvents.PUBLISH
import com.licencereclaim.google.DriveLogEvents.USER_ACCESS
import com.licencereclaim.google.DriveLogEvents.USER_ACCESS_HR
import com.licencereclaim.google.DriveLogEvents.VISIBILITY
import com.licencereclaim.google.DriveLogEvents.VISIBILITY_HR
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** Drive sharing spec §2.4, row for row, and the edge cases of §9. */
class DriveClassifierTest {
    private val own = setOf("x.test", "alias.test")

    private fun e(name: String, vararg params: Pair<String, String>) = DriveEvent(
        "k", name, Instant.parse("2026-11-20T10:00:00Z"), "a@x.test", "USER", "f1", null, "a@x.test", false, params.toMap(),
    )

    private data class Row(val name: String, val params: Map<String, String>, val expected: Classified?)

    private fun row(name: String, expected: Classified?, vararg params: Pair<String, String>) = Row(name, params.toMap(), expected)
    private fun kind(k: DriveKind, domain: String? = null, member: String? = null) = Classified(k, domain, member)

    @Test
    fun `every row of the table`() {
        val rows = listOf(VISIBILITY, VISIBILITY_HR).flatMap { v ->
            listOf(
                row(v, kind(DriveKind.PUBLIC), "new_value" to "public_on_the_web"),
                row(v, kind(DriveKind.LINK), "new_value" to "people_with_link"),
                row(v, kind(DriveKind.OUTSIDE, "partner.example"), "new_value" to "public_in_the_domain", "target_domain" to "Partner.Example"),
                row(v, kind(DriveKind.OUTSIDE, "partner.example"), "new_value" to "people_within_domain_with_link", "target_domain" to "partner.example"),
                row(v, kind(DriveKind.NARROWED_LINK), "new_value" to "private"),
                // Ruling 659: `all`, an own domain or none at all is internal.
                row(v, kind(DriveKind.NARROWED_LINK), "new_value" to "public_in_the_domain", "target_domain" to "all"),
                row(v, kind(DriveKind.NARROWED_LINK), "new_value" to "people_within_domain_with_link", "target_domain" to "alias.test"),
                row(v, kind(DriveKind.NARROWED_LINK), "new_value" to "public_in_the_domain"),
                // The event's resulting `visibility` says the file is still open to anyone: not restricted again.
                row(v, null, "new_value" to "private", "visibility" to "people_with_link"),
                row(v, null, "new_value" to "private", "visibility" to "Public_On_The_Web"),
                row(v, null, "new_value" to "public_in_the_domain", "target_domain" to "all", "visibility" to "public_on_the_web"),
                row(v, kind(DriveKind.NARROWED_LINK), "new_value" to "private", "visibility" to "private"),
                row(v, kind(DriveKind.NARROWED_LINK), "new_value" to "people_within_domain_with_link", "visibility" to "people_within_domain_with_link"),
                row(v, null, "new_value" to "shared_externally"),
                row(v, null),
            )
        } + listOf(ACCESS_SCOPE, ACCESS_SCOPE_HR).flatMap { a ->
            listOf(
                row(a, kind(DriveKind.PUBLIC), "old_value" to "none", "new_value" to "can_view", "visibility" to "public_on_the_web"),
                row(a, kind(DriveKind.LINK), "old_value" to "none", "new_value" to "can_edit", "visibility" to "people_with_link"),
                row(a, kind(DriveKind.OUTSIDE, "partner.example"), "old_value" to "none", "new_value" to "can_view", "target_domain" to "partner.example", "visibility" to "people_within_domain_with_link"),
                // Ruling 660: a link already on, changed from view to edit, is not a new exposure; nor is switching one off.
                row(a, null, "old_value" to "can_view", "new_value" to "can_edit", "visibility" to "public_on_the_web"),
                row(a, null, "old_value" to "none", "new_value" to "none", "visibility" to "people_with_link"),
                row(a, null, "new_value" to "can_view", "visibility" to "people_with_link"),
                row(a, null, "old_value" to "none", "new_value" to "can_view", "target_domain" to "all", "visibility" to "people_within_domain_with_link"),
                row(a, null, "old_value" to "none", "new_value" to "can_view", "target_domain" to "x.test", "visibility" to "public_in_the_domain"),
            )
        } + listOf(USER_ACCESS, USER_ACCESS_HR).flatMap { u ->
            listOf(
                row(u, kind(DriveKind.OUTSIDE, "partner.example"), "new_value" to "can_view", "target_user" to "Client@Partner.example"),
                row(u, kind(DriveKind.OUTSIDE, "gmail.com"), "new_value" to "can_edit", "target_user" to "someone@gmail.com"),
                row(u, kind(DriveKind.OUTSIDE, "partner.example"), "new_value" to "can_comment", "target_user" to "partner.example"),
                // Ruling 661: an own group with outside members, when Google says the file became external.
                row(u, kind(DriveKind.OUTSIDE), "new_value" to "can_view", "target_user" to "team@x.test", "visibility_change" to "external"),
                row(u, kind(DriveKind.OUTSIDE), "new_value" to "can_view", "target_user" to "not an address", "visibility_change" to "external"),
                row(u, null, "new_value" to "can_view", "target_user" to "carol@x.test"),
                row(u, null, "new_value" to "can_view", "target_user" to "carol@x.test", "visibility_change" to "none"),
                row(u, null, "new_value" to "none", "target_user" to "client@partner.example", "visibility_change" to "external"),
                row(u, null, "target_user" to "client@partner.example"),
                row(u, null, "new_value" to "can_view", "target_user" to "garbage"),
            )
        } + listOf(
            row(PUBLISH, kind(DriveKind.PUBLISHED), "new_publish_visibility" to "public_on_the_web", "new_value" to "auto"),
            row(PUBLISH, kind(DriveKind.NARROWED_PUBLISH), "new_value" to "none", "new_publish_visibility" to "unchanged"),
            row(PUBLISH, kind(DriveKind.NARROWED_PUBLISH), "new_publish_visibility" to "nobody"),
            row(PUBLISH, kind(DriveKind.NARROWED_PUBLISH), "new_publish_visibility" to "public_in_the_domain"),
            row(PUBLISH, null, "new_publish_visibility" to "unchanged", "new_value" to "fixed"),
            row(MEMBERSHIP, kind(DriveKind.MEMBER_OUTSIDE, "agency.example", "contractor@agency.example"),
                "membership_change_type" to "add_to_shared_drive", "added_role" to "writer", "target_user" to "Contractor@Agency.example"),
            row(MEMBERSHIP, kind(DriveKind.MEMBER_OUTSIDE, "agency.example", "c@agency.example"), "membership_change_type" to "change_roles", "added_role" to "organizer", "target_user" to "c@agency.example"),
            row(MEMBERSHIP, kind(DriveKind.MEMBER_OUTSIDE, "agency.example", "c@agency.example"), "membership_change_type" to "re_share", "added_role" to "reader", "target_user" to "c@agency.example"),
            row(MEMBERSHIP, null, "membership_change_type" to "remove_from_shared_drive", "removed_role" to "writer", "target_user" to "c@agency.example"),
            row(MEMBERSHIP, null, "membership_change_type" to "add_to_shared_drive", "added_role" to "none", "target_user" to "c@agency.example"),
            row(MEMBERSHIP, null, "membership_change_type" to "add_to_shared_drive", "target_user" to "c@agency.example"),
            row(MEMBERSHIP, null, "membership_change_type" to "add_to_shared_drive", "added_role" to "writer", "target_user" to "carol@x.test"),
            row("view", null, "new_value" to "public_on_the_web"),
        )
        rows.forEach { r ->
            assertThat(DriveClassifier.classify(e(r.name, *r.params.toList().toTypedArray()), own)).describedAs("${r.name} ${r.params}").isEqualTo(r.expected)
        }
        // Every requested name is covered by at least one counted row.
        assertThat(rows.filter { it.expected != null }.map { it.name }.toSet()).containsExactlyInAnyOrderElementsOf(DriveLogEvents.NAMES)
    }

    @Test
    fun `domains are read only when they are domains, and the kind flags say what each kind is`() {
        assertThat(DriveClassifier.targetDomain(" Bob@Partner.Example ")).isEqualTo("partner.example")
        assertThat(DriveClassifier.targetDomain("partner.example.")).isEqualTo("partner.example")
        assertThat(DriveClassifier.targetDomain("all")).isNull()
        assertThat(DriveClassifier.targetDomain("bob@")).isNull()
        assertThat(DriveClassifier.targetDomain("${"a".repeat(250)}.com")).isNull()
        assertThat(DriveClassifier.targetDomain(null)).isNull()
        assertThat(DriveKind.entries.filter { it.openToAnyone }).containsExactly(DriveKind.PUBLIC, DriveKind.LINK, DriveKind.PUBLISHED)
        assertThat(DriveKind.entries.filterNot { it.exposure }).containsExactly(DriveKind.NARROWED_LINK, DriveKind.NARROWED_PUBLISH)
        assertThat(Classified(DriveKind.MEMBER_OUTSIDE, "agency.example", "secret@agency.example").toString()).doesNotContain("secret")
    }
}
