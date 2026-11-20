package com.licencereclaim.adminlog

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.ask.AdminChangesInputs
import com.licencereclaim.ask.AdminLogAnswers
import com.licencereclaim.ask.AskFixtures
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.AdminLogRead
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Review Focus 4, ruling 402: Google's login warnings ride the admin-log plumbing but never reach its consumers. An unread login
 * name leaves the admin log fully read; a login event is in no timeline, leaver step, `ADMIN_LOG` count or Ask Radar answer.
 */
class AdminLogPartitionTest : ApiTestBase() {
    @Autowired lateinit var reader: AdminLogReader
    @Autowired lateinit var repo: AdminLogRepository

    private val actor = FixtureDomain.client.listUsers().first().primaryEmail
    private val leaver = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-suspended-0@") }

    private fun event(name: String, target: String?) = Instant.now().minus(Duration.ofDays(2)).let { at ->
        AdminLogEvent("$at|q-$name|$name|0", name, AdminLogEvents.group(name)!!, at, actor, "USER", target, null, null)
    }

    private fun scan(tag: String, listing: AdminLogListing): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-part-$tag", "part-$tag.test")
        val client = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = listing
        }
        return tenant.id to orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY).id
    }

    private val adminOnly = listOf(event("SUSPEND_USER", leaver.primaryEmail))
    private val withWarnings = adminOnly + listOf(
        event("suspicious_login", leaver.primaryEmail),
        event("gov_attack_warning", leaver.primaryEmail),
        event("account_disabled_password_leak", "stranger@outside.test"),
    )

    @Test
    fun `an unread login name and login events change nothing the admin log's consumers read`() {
        val read = AdminLogEvents.NAMES.associateWith { AdminLogRead.READ } + ("account_disabled_hijacked" to AdminLogRead.UNREAD)
        val (t, j) = scan("warnings", AdminLogListing(withWarnings, read))
        val (tc, jc) = scan("control", AdminLogListing.allRead(adminOnly))

        // Stored: the warnings are kept (Batch B reads them), but the admin view of the read holds admin names only.
        assertThat(jdbc.sql("select count(*) from admin_log_event where tenant_id = ? and event_group = 'GOOGLE_FLAGGED'").param(t).query(Int::class.java).single()).isEqualTo(3)
        val full = repo.scan(t, j)!!
        assertThat(full.unreadEvents).containsExactly("account_disabled_hijacked")
        assertThat(full.unmatchedTargets).describedAs("the unmatched warning is not the admin log's").isZero()
        val adminScan = reader.scan(t, j)!!
        assertThat(adminScan.readEvents).isEqualTo(AdminLogEvents.ADMIN_NAMES)
        assertThat(adminScan.unreadEvents + adminScan.notReadableEvents).isEmpty()

        // The briefing's ADMIN_LOG part: not "partly unread", and the same counts as without the warnings.
        val tenant = tenants.find(t)!!
        val briefing = reader.briefing(tenant, jobs.find(t, j)!!)
        assertThat(briefing.incomplete).isFalse()
        assertThat(briefing).isEqualTo(reader.briefing(tenants.find(tc)!!, jobs.find(tc, jc)!!))

        // The views, what is new, the timeline the Security screen and Ask Radar build from them.
        assertThat(reader.view(t, j).map { it.name }).containsExactly("SUSPEND_USER")
        assertThat(reader.newOn(t, j).map { it.name }).containsExactly("SUSPEND_USER")
        val seat = ReclamationCalculator.seatIdFor(t, leaver.id)
        assertThat(reader.viewFor(t, full, setOf(seat)).map { it.name }).containsExactly("SUSPEND_USER")
        val emails = seats.emails(t)
        val answer = AdminLogAnswers.adminChanges(AskFixtures.scan(), AdminChangesInputs(adminScan, briefing, reader.newOn(t, j), emails))
        assertThat(answer.items).hasSize(1)
        assertThat(answer.items.joinToString { it.toString() }).doesNotContain("suspicious").doesNotContain("government")

        // The leaver checklist: the same steps as on the scan with no warnings at all.
        fun steps(tenantId: UUID, jobId: UUID, seatId: UUID) = LeaverChecklist.build(
            LeaverInput(seatId, LeaverKind.SUSPENDED, reader.viewFor(tenantId, reader.scan(tenantId, jobId)!!, setOf(seatId)), null, null, null, null),
            reader.scan(tenantId, jobId), AdminLogLabels(seats.emails(tenantId)), ZoneOffset.UTC, LocalDate.now(ZoneOffset.UTC),
        ).steps.map { it.step to it.status }
        assertThat(steps(t, j, seat)).isEqualTo(steps(tc, jc, ReclamationCalculator.seatIdFor(tc, leaver.id)))

        // Security's Admin changes: no login row, no unread group, and no evidence link for a login name.
        val body = objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/admin-log?full=true") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(body["unreadGroups"].toList()).isEmpty()
        assertThat(body["days"].flatMap { it["rows"] }.flatMap { it["eventNames"] }.map { it.asText() }).containsExactly("SUSPEND_USER")
        assertThat(mockMvc.get("/api/v1/scans/$j/admin-log/evidence/suspicious_login") { signedIn(t) }.andReturn().response.status).isEqualTo(404)
    }

    @Test
    fun `every login name unread with every admin name read is no admin-log gap, and the reverse is the whole log unread`() {
        val loginUnread = AdminLogEvents.NAMES.associateWith { if (it in AdminLogEvents.LOGIN_NAMES) AdminLogRead.UNREAD else AdminLogRead.READ }
        val (t, j) = scan("login-unread", AdminLogListing(adminOnly, loginUnread))
        assertThat(reader.scan(t, j)!!.wholeLogUnread).isFalse()
        assertThat(reader.briefing(tenants.find(t)!!, jobs.find(t, j)!!).incomplete).isFalse()

        val adminUnread = AdminLogEvents.NAMES.associateWith { if (it in AdminLogEvents.ADMIN_NAMES) AdminLogRead.UNREAD else AdminLogRead.READ }
        val (t2, j2) = scan("admin-unread", AdminLogListing(withWarnings.filter { it.name in AdminLogEvents.LOGIN_NAMES }, adminUnread))
        assertThat(reader.scan(t2, j2)!!.wholeLogUnread).isTrue()
        assertThat(repo.scan(t2, j2)!!.login.wholeLogUnread).isFalse()
    }
}
