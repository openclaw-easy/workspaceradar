package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.EarlierAdminLogRead
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Spec §2.1 as corrected (ruling 199): each event is new on exactly one scan, across lag, failed scans and unread names. */
class AdminLogNewsTest {
    private val p = Instant.parse("2026-11-12T08:00:00Z")
    private val s = Instant.parse("2026-11-19T08:00:00Z")
    private val all = AdminLogEvents.NAMES.toSet()
    private val sScan = AdminLogScanRecord(true, null, s, all, emptySet(), emptySet(), 0)
    private val earlier = listOf(EarlierAdminLogRead(UUID.randomUUID(), p, all))

    private fun row(at: Instant, firstSeen: Instant, name: String = "SUSPEND_USER", key: String = "$at|$name") = AdminLogEventRow(
        key, name, AdminLogEvents.group(name)!!, at, AdminLogActorKind.SEAT, UUID.randomUUID(), null, AdminLogTargetKind.SEAT, UUID.randomUUID(),
        emptyMap(), UUID.randomUUID(), firstSeen,
    )

    @Test
    fun `an event after the previous read is new, and one the previous read stored is not`() {
        val after = row(p.plusSeconds(3600), s)
        val before = row(p.minusSeconds(7200), p)
        assertThat(AdminLogNews.newOn(listOf(after, before), sScan, earlier)).containsExactly(after)
    }

    @Test
    fun `an event Google lagged on, inside the hour before the previous read, is new once, by the scan that first saw it`() {
        val lagged = row(p.minusSeconds(600), s)
        val seenByP = row(p.minusSeconds(600), p, key = "seen")
        assertThat(AdminLogNews.newOn(listOf(lagged, seenByP), sScan, earlier)).containsExactly(lagged)
    }

    @Test
    fun `an event first stored by a scan that later failed is reported once, by the next finished scan`() {
        // A scan F ran after P and failed: its read is not in the earlier reads, but its first-seen time is after P.
        val f = p.plus(Duration.ofDays(2))
        val storedByFailed = row(p.minusSeconds(900), f)
        assertThat(AdminLogNews.newOn(listOf(storedByFailed), sScan, earlier)).containsExactly(storedByFailed)
        // And a failed scan that ran before P: P read the same event, so S does not report it again.
        val storedBeforeP = row(p.minusSeconds(900), p.minusSeconds(300))
        assertThat(AdminLogNews.newOn(listOf(storedBeforeP), sScan, earlier)).isEmpty()
    }

    @Test
    fun `an event a later scan first stored is not new on an earlier one, so asking again after it never counts it twice`() {
        // P asked again once F (after P, failed) stored an event of the hour before P's read: S reports it, P must not.
        val pScan = sScan.copy(windowEnd = p)
        val pEarlier = listOf(EarlierAdminLogRead(UUID.randomUUID(), p.minus(Duration.ofDays(7)), all))
        val storedAfterP = row(p.minusSeconds(900), p.plus(Duration.ofDays(2)))
        assertThat(AdminLogNews.newOn(listOf(storedAfterP), pScan, pEarlier)).isEmpty()
        assertThat(AdminLogNews.newOn(listOf(storedAfterP), sScan, earlier)).containsExactly(storedAfterP)
        // On a first look too: what this read had not stored yet is not on it.
        assertThat(AdminLogNews.newOn(listOf(storedAfterP), pScan, emptyList())).isEmpty()
    }

    @Test
    fun `an event that occurred during the previous read, after its window end, is new on the next scan`() {
        val duringRead = row(p.plusSeconds(20), p)
        assertThat(AdminLogNews.newOn(listOf(duringRead), sScan, earlier)).containsExactly(duringRead)
    }

    @Test
    fun `with no earlier read of a name, new means the seven days before this read`() {
        val earlierWithoutDelete = listOf(EarlierAdminLogRead(UUID.randomUUID(), p, all - "DELETE_USER"))
        val recent = row(s.minus(Duration.ofDays(6)), s, "DELETE_USER")
        val old = row(s.minus(Duration.ofDays(8)), s, "DELETE_USER")
        assertThat(AdminLogNews.newOn(listOf(recent, old), sScan, earlierWithoutDelete)).containsExactly(recent)
    }

    @Test
    fun `a name this scan did not read is never new on it`() {
        val partial = sScan.copy(readEvents = all - "SUSPEND_USER", unreadEvents = setOf("SUSPEND_USER"))
        assertThat(AdminLogNews.newOn(listOf(row(p.plusSeconds(3600), s)), partial, earlier)).isEmpty()
    }

    @Test
    fun `an event this scan stored itself is new on it, at its read's very second`() {
        val first = row(s.minus(Duration.ofDays(1)), firstSeen = s)
        assertThat(AdminLogNews.isNew(first, s, p)).isTrue()
        assertThat(AdminLogNews.newOn(listOf(first), sScan, earlier)).containsExactly(first)
    }

    @Test
    fun `an event exactly an hour before the previous read is outside the lag hour, and one a second later is inside`() {
        assertThat(AdminLogNews.isNew(row(p.minus(AdminLogNews.LAG), s), s, p)).isFalse()
        assertThat(AdminLogNews.isNew(row(p.minus(AdminLogNews.LAG).plusSeconds(1), s), s, p)).isTrue()
    }

    @Test
    fun `an earlier read at or after this scan's read is never taken for P, whatever the caller passes`() {
        val later = EarlierAdminLogRead(UUID.randomUUID(), s.plusSeconds(60), all)
        val same = EarlierAdminLogRead(UUID.randomUUID(), s, all)
        assertThat(AdminLogNews.previousEnd("SUSPEND_USER", earlier + later + same, s)).isEqualTo(p)
        assertThat(AdminLogNews.previousEnd("SUSPEND_USER", listOf(later, same), s)).isNull()
        // With only a later read passed, the event is judged as a first look, not dropped as before that read.
        val recent = row(s.minus(Duration.ofDays(1)), s)
        assertThat(AdminLogNews.newOn(listOf(recent), sScan, listOf(later))).containsExactly(recent)
    }

    private fun setting(name: String, app: String?, setting: String, key: String, at: Instant, scope: String? = null) = row(at, s, name, key).copy(
        details = listOfNotNull(app?.let { "application" to it }, "setting" to setting, scope?.let { "scope" to it }).toMap(),
    )

    @Test
    fun `setting events that differ in second, setting, application, name or scope stay separate changes`() {
        val at = Instant.parse("2026-11-18T10:07:47.011Z")
        val footer = "AppendFooter rules[0] append_footer_info"
        fun keys(vararg events: AdminLogEventRow) = AdminLogSettings.deduped(events.toList()).map { it.key }

        assertThat(keys(setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "a", at), setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "b", at.plusSeconds(1))))
            .describedAs("same setting, a second apart").containsExactly("a", "b")
        assertThat(keys(setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "a", at), setting("CHANGE_APPLICATION_SETTING", "Gmail", "Spam filter", "b", at)))
            .describedAs("two settings, same second").containsExactly("a", "b")
        assertThat(keys(setting("CHANGE_EMAIL_SETTING", null, "Footer", "a", at), setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "b", at.plusSeconds(1))))
            .describedAs("an email setting at a second with no Gmail application setting").containsExactly("a", "b")
        assertThat(keys(setting("CHANGE_EMAIL_SETTING", null, "Footer", "a", at), setting("CHANGE_APPLICATION_SETTING", "Drive and Docs", "Footer", "b", at)))
            .describedAs("a non-Gmail application setting does not take an email setting").containsExactly("a", "b")
        assertThat(keys(setting("CHANGE_APPLICATION_SETTING", "Drive and Docs", footer, "a", at), setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "b", at)))
            .describedAs("same setting name in two applications").containsExactly("a", "b")
        assertThat(keys(setting("DELETE_APPLICATION_SETTING", "Gmail", footer, "a", at), setting("CREATE_APPLICATION_SETTING", "Gmail", footer, "b", at)))
            .describedAs("a delete and a create of one setting").containsExactly("a", "b")
        assertThat(keys(setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "a", at, "Sales"), setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "b", at, "Support")))
            .describedAs("one setting on two org units").containsExactly("a", "b")
        assertThat(keys(setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "a", at, "Sales"), setting("CHANGE_APPLICATION_SETTING", "GMAIL", footer, "b", at, "Sales")))
            .describedAs("the edition copies on one org unit still merge").containsExactly("a")
        assertThat(AdminLogSettings.scope(setting("CHANGE_APPLICATION_SETTING", "Gmail", footer, "a", at, " Sales "))).isEqualTo("Sales")
    }

    @Test
    fun `one setting change logged twice, or as an email and a Gmail pair, is one change`() {
        // Live 2026-11-19: once per edition, at the same second; and CHANGE_EMAIL_SETTING beside a GMAIL application setting.
        val at = Instant.parse("2026-11-18T10:07:47.011Z")
        val events = listOf(
            setting("CREATE_APPLICATION_SETTING", "Gmail", "AppendFooter rules[0] append_footer_info", "a", at),
            setting("CREATE_APPLICATION_SETTING", "GMAIL", "AppendFooter rules[0] append_footer_info", "b", at),
            setting("CHANGE_EMAIL_SETTING", null, "Footer", "c", at),
        )
        assertThat(AdminLogSettings.deduped(events).map { it.key }).containsExactly("a")
        assertThat(AdminLogSettings.application(events[1])).isEqualTo("Gmail")
        assertThat(AdminLogSettings.application(events[2])).isEqualTo("Gmail")
    }
}
