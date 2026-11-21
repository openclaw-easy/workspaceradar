package com.licencereclaim.ask

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class AskTextTest {
    @Test
    fun `every question has the spec's words`() {
        val expected = mapOf(
            AskQuestion.SAVINGS_WHEN to "What can I save, and when?",
            AskQuestion.SUSPENDED_LICENSED to "Which suspended accounts still hold a licence?",
            AskQuestion.NEVER_USED to "Which licences were never used?",
            AskQuestion.CHEAPER_EDITION to "Would a cheaper edition fit the whole domain?",
            AskQuestion.GEMINI_NO_ACTIVITY to "Who has Gemini but no Gemini activity?",
            AskQuestion.ADDONS_ON_IDLE to "Which add-ons sit on unused accounts?",
            AskQuestion.PAID_UNASSIGNED to "Am I paying for licences nobody holds?",
            AskQuestion.LEAVERS to "Who has left, and what is still to do?",
            AskQuestion.JOINED_LEFT to "Who joined or left since the last scan?",
            AskQuestion.LAST_LOGIN_WRONG to "Who looks inactive by last sign-in but is working?",
            AskQuestion.ADMINS_NO_2SV to "Which admins have no 2-step verification?",
            AskQuestion.WHO_ADMINS to "Who can administer the domain?",
            AskQuestion.FORWARDING_OUTSIDE to "Whose mail is forwarded outside the domain?",
            AskQuestion.DRIVE_SHARED_OUTSIDE to "Whose files were made public or shared outside the domain?",
            AskQuestion.ADMIN_CHANGES to "What changed in the Admin console since the last scan?",
            AskQuestion.MAIL_ACCESS to "Was anyone's mail exported, monitored or rerouted?",
        )
        assertThat(AskQuestion.entries.associateWith(AskText::question)).isEqualTo(expected)
    }

    @Test
    fun `the groups have the spec's headings, in order`() {
        assertThat(AskGroup.entries.map(AskText::group)).containsExactly("Licences and money", "People and leavers", "Security", "Admin changes")
    }

    @Test
    fun `four questions are starred, only the Gemini one is paid, and every question offers others next`() {
        assertThat(AskQuestion.entries.filter { it.starred })
            .containsExactly(AskQuestion.SAVINGS_WHEN, AskQuestion.LEAVERS, AskQuestion.ADMINS_NO_2SV, AskQuestion.ADMIN_CHANGES)
        assertThat(AskQuestion.entries.filter { it.paid }).containsExactly(AskQuestion.GEMINI_NO_ACTIVITY)
        for (q in AskQuestion.entries) assertThat(q.related).describedAs("$q").isNotEmpty().doesNotContain(q)
        // Drive sharing spec §6.5: related both ways with forwarding.
        assertThat(AskQuestion.DRIVE_SHARED_OUTSIDE.related).containsExactly(AskQuestion.FORWARDING_OUTSIDE)
        assertThat(AskQuestion.FORWARDING_OUTSIDE.related).contains(AskQuestion.DRIVE_SHARED_OUTSIDE)
        assertThat(AskQuestion.DRIVE_SHARED_OUTSIDE.group).isEqualTo(AskGroup.SECURITY)
        assertThat(AskQuestion.SAVINGS_WHEN.related).containsExactly(
            AskQuestion.SUSPENDED_LICENSED, AskQuestion.NEVER_USED, AskQuestion.CHEAPER_EDITION, AskQuestion.PAID_UNASSIGNED,
        )
    }

    @Test
    fun `an id that is no question parses to nothing`() {
        assertThat(AskQuestion.parse("SAVINGS_WHEN")).isEqualTo(AskQuestion.SAVINGS_WHEN)
        assertThat(AskQuestion.parse("savings_when")).isNull()
        assertThat(AskQuestion.parse("DROP_TABLE")).isNull()
    }

    @Test
    fun `the footer names the scan and adds the stale sentence only for a stale scan`() {
        val d = LocalDate.of(2026, 11, 19)
        assertThat(AskText.footer(d, 1, stale = false)).isEqualTo("From the scan of 19 November 2026.")
        assertThat(AskText.footer(d, 20, stale = true)).isEqualTo("From the scan of 19 November 2026. This scan is 20 days old: run a scan to refresh.")
    }

    @Test
    fun `a figure's provenance reads as the app words it`() {
        val declared = setOf(AskProvenance.ADMIN_DECLARED)
        val list = setOf(AskProvenance.LIST_PRICE_ESTIMATE)
        val both = declared + list
        assertThat(AskText.prov(declared)).isEqualTo("at your rates")
        assertThat(AskText.prov(list)).isEqualTo("at Google's list prices")
        assertThat(AskText.prov(both)).isEqualTo("at your rates and Google's list prices")
        assertThat(AskText.label(AskProvenance.ADMIN_DECLARED, declared)).isEqualTo("your rate")
        assertThat(AskText.label(AskProvenance.LIST_PRICE_ESTIMATE, list)).isEqualTo("list price")
        assertThat(AskText.label(AskProvenance.LIST_PRICE_ESTIMATE, both)).isEqualTo("your rates and list prices")
        assertThat(AskText.label(AskProvenance.MEASURED, emptySet())).isEqualTo("counted")
        assertThat(AskText.label(AskProvenance.ADMIN_DECLARED, emptySet())).isEqualTo("you entered")
        assertThat(AskText.label(AskProvenance.UNPRICED, emptySet())).isEqualTo("no price")
    }

    @Test
    fun `the release buttons say how many, cap at 200, and say See when actions are off`() {
        assertThat(AskText.reviewReleases(5, addOn = false)).isEqualTo("Review the 5 releases")
        assertThat(AskText.reviewReleases(1, addOn = false)).isEqualTo("Review the 1 release")
        assertThat(AskText.reviewReleases(3, addOn = true)).isEqualTo("Review the 3 add-on releases")
        assertThat(AskText.reviewReleases(201, addOn = false)).isEqualTo("Review the first 200 releases")
        assertThat(AskText.seeReleases(5)).isEqualTo("See the 5 releases")
    }
}
