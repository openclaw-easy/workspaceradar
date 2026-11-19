package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogTargetKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Spec §2.3: newest first by the tenant's day; noisy settings one row per application, day and actor (ruling 217). */
class AdminLogTimelineTest {
    private val admin = UUID.randomUUID()
    private val zone = ZoneId.of("Europe/Berlin")
    private val labels = AdminLogLabels(mapOf(admin to "admin@x.test"))

    private fun e(name: String, at: String, details: Map<String, Any?> = emptyMap(), key: String = "$name$at$details") = AdminLogEventRow(
        key, name, AdminLogEvents.group(name)!!, Instant.parse(at), AdminLogActorKind.SEAT, admin, null,
        if (AdminLogEvents.spec(name)!!.targeted) AdminLogTargetKind.UNMATCHED else AdminLogTargetKind.NONE, null, details, UUID.randomUUID(), Instant.parse(at),
    )

    @Test
    fun `six Gmail setting changes in one day are one row, a setting changed three times one line`() {
        val day = "2026-11-18T"
        val view = listOf(
            e("CHANGE_APPLICATION_SETTING", "${day}09:00:00Z", mapOf("application" to "Gmail", "setting" to "Autoforwarding")),
            e("CHANGE_APPLICATION_SETTING", "${day}09:05:00Z", mapOf("application" to "Gmail", "setting" to "Autoforwarding")),
            e("CHANGE_APPLICATION_SETTING", "${day}09:10:00Z", mapOf("application" to "Gmail", "setting" to "Autoforwarding")),
            e("CHANGE_APPLICATION_SETTING", "${day}09:15:00Z", mapOf("application" to "Gmail", "setting" to "Spam filter")),
            e("CHANGE_APPLICATION_SETTING", "${day}09:20:00Z", mapOf("application" to "Gmail", "setting" to "Approved senders")),
            e("CHANGE_APPLICATION_SETTING", "${day}09:25:00Z", mapOf("application" to "GMAIL", "setting" to "Image URL proxy")),
            e("SUSPEND_USER", "2026-11-17T23:30:00Z"),
        )

        val t = AdminLogTimeline.build(view, labels, zone)

        assertThat(t.days.map { it.date }).containsExactly(LocalDate.of(2026, 11, 18))
        val rows = t.days.single().rows
        assertThat(rows.map { it.sentence }).containsExactly("admin@x.test changed 4 Gmail settings", "admin@x.test suspended an account Radar has no record of")
        assertThat(rows.first().settings).containsExactly("Autoforwarding changed (changed 3 times)", "Spam filter changed", "Approved senders changed", "Image URL proxy changed")
        assertThat(rows.first().eventNames).containsExactly("CHANGE_APPLICATION_SETTING")
        assertThat(t.truncated).isFalse()
    }

    @Test
    fun `an automated event is shown and marked, and more than the cap is cut to the newest`() {
        val auto = e("SUSPEND_USER", "2026-11-10T09:00:00Z").copy(actorKind = AdminLogActorKind.SYSTEM, actorSeatId = null)
        assertThat(AdminLogTimeline.build(listOf(auto), labels, zone).days.single().rows.single().automatic).isTrue()

        val many = (1..5).map { e("SUSPEND_USER", "2026-11-1${it}T09:00:00Z") }
        val cut = AdminLogTimeline.build(many, labels, zone, max = 3)
        assertThat(cut.truncated).isTrue()
        assertThat(cut.days.flatMap { it.rows }).hasSize(3)
        assertThat(cut.days.first().date).isEqualTo(LocalDate.of(2026, 11, 15))
    }
}
