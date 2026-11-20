package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.AdminLogRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Spec 2026-11-19 (admin log) §1.4, §1.5, §1.7: who did it and to whom, by seat id, through renames; unread is unknown. */
class AdminLogStageTest(
    @Autowired val repo: AdminLogRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
) : PostgresTestBase() {
    private val now = Instant.parse("2026-11-19T08:00:00Z")
    private val stage get() = AdminLogStage(repo, seats, Clock.fixed(now.plusMillis(250), ZoneOffset.UTC))

    private fun user(local: String) = GoogleUser("g-$local", "$local@x.test", false, false, "/", Instant.parse("2024-01-01T00:00:00Z"), null)

    private fun event(name: String, daysAgo: Long, user: String? = null, actor: String? = "admin@x.test", caller: String? = "USER", destination: String? = null, renamedTo: String? = null, q: String = name) =
        now.minus(Duration.ofDays(daysAgo)).let { at -> AdminLogEvent("$at|$q|$name|0", name, AdminLogEvents.group(name)!!, at, actor, caller, user, destination, renamedTo) }

    @Test
    fun `stores who did it and to whom by seat id, an outside actor by its domain, and an unknown account as unmatched`() {
        val t = tenants.create("C-als-1", "als-1.test")
        val ids = seats.upsertAll(t.id, listOf(user("admin"), user("leaver"), user("alice"), user("small")))
        val job = jobs.create(t.id, 90)
        val listing = AdminLogListing.allRead(listOf(
            event("SUSPEND_USER", 40, user = "leaver@x.test"),
            event("CREATE_DATA_TRANSFER_REQUEST", 39, user = "leaver@x.test", destination = "alice@x.test"),
            event("ENFORCE_STRONG_AUTHENTICATION", 20, actor = "reseller@partner.example"),
            event("SUSPEND_USER", 10, user = "former@x.test", q = "former"),
            event("RESET_SIGNIN_COOKIES", 5, user = "leaver@x.test", actor = null, caller = "KEY"),
            event("REVOKE_ADMIN_PRIVILEGE", 65, user = "small.old@x.test"),
            event("RENAME_USER", 55, user = "small.old@x.test", renamedTo = "small@x.test"),
        ))

        stage.run(t, job, FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap(), adminLog = listing))

        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.windowEnd).isEqualTo(now)
        assertThat(scan.readEvents).hasSize(52)
        assertThat(scan.unmatchedTargets).isEqualTo(1)
        val byName = repo.view(t.id, scan).groupBy { it.name }
        val suspend = byName.getValue("SUSPEND_USER").single { it.targetKind == AdminLogTargetKind.SEAT }
        assertThat(suspend.targetSeatId).isEqualTo(ids.getValue("g-leaver"))
        assertThat(suspend.actorKind).isEqualTo(AdminLogActorKind.SEAT)
        assertThat(suspend.actorSeatId).isEqualTo(ids.getValue("g-admin"))
        assertThat(suspend.firstSeenAt).isEqualTo(now)
        assertThat(byName.getValue("SUSPEND_USER").single { it.targetKind == AdminLogTargetKind.UNMATCHED }.targetSeatId).isNull()
        assertThat(byName.getValue("CREATE_DATA_TRANSFER_REQUEST").single().details["destinationSeatId"]).isEqualTo(ids.getValue("g-alice").toString())
        val outside = byName.getValue("ENFORCE_STRONG_AUTHENTICATION").single()
        assertThat(outside.actorKind).isEqualTo(AdminLogActorKind.OUTSIDE)
        assertThat(outside.actorDomain).isEqualTo("partner.example")
        assertThat(outside.targetKind).isEqualTo(AdminLogTargetKind.NONE)
        assertThat(byName.getValue("RESET_SIGNIN_COOKIES").single().actorKind).isEqualTo(AdminLogActorKind.SYSTEM)
        assertThat(byName.getValue("REVOKE_ADMIN_PRIVILEGE").single().targetSeatId).describedAs("the rename chain").isEqualTo(ids.getValue("g-small"))
        assertThat(byName.getValue("RENAME_USER").single().targetSeatId).isEqualTo(ids.getValue("g-small"))
    }

    @Test
    fun `a Google warning keeps its target's own-domain address, so an unmatched target can be counted once per address`() {
        val t = tenants.create("C-als-gf", "als-gf.test")
        val ids = seats.upsertAll(t.id, listOf(user("admin"), user("bob")))
        val job = jobs.create(t.id, 90)
        val listing = AdminLogListing.allRead(listOf(
            event("suspicious_login", 3, user = "bob@x.test", actor = "bob@x.test", caller = null, q = "w1"),
            event("account_disabled_hijacked", 2, user = "former@x.test", actor = null, caller = null, q = "w2"),
            event("suspicious_login", 1, user = "someone@elsewhere.example", actor = null, caller = null, q = "w3"),
            event("SUSPEND_USER", 1, user = "former@x.test", q = "s1"),
        ))

        stage.run(t, job, FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap(), adminLog = listing))

        val rows = repo.view(t.id, repo.scan(t.id, job.id)!!, nonSettingsFrom = now.minus(Duration.ofDays(180))).associateBy { it.key.substringAfter('|').substringBefore('|') }
        assertThat(rows.getValue("w1").targetSeatId).isEqualTo(ids.getValue("g-bob"))
        assertThat(rows.getValue("w1").details["targetEmail"]).isEqualTo("bob@x.test")
        assertThat(rows.getValue("w2").targetKind).isEqualTo(AdminLogTargetKind.UNMATCHED)
        assertThat(rows.getValue("w2").details["targetEmail"]).isEqualTo("former@x.test")
        assertThat(rows.getValue("w3").details).describedAs("an outside address is never kept").doesNotContainKey("targetEmail")
        assertThat(rows.getValue("s1").details).describedAs("admin names keep what they kept").doesNotContainKey("targetEmail")
    }

    @Test
    fun `with RENAME_USER unread no rename is followed, and the unread names are recorded as such`() {
        val t = tenants.create("C-als-2", "als-2.test")
        seats.upsertAll(t.id, listOf(user("small")))
        val job = jobs.create(t.id, 90)
        val read = AdminLogEvents.NAMES.associateWith { AdminLogRead.READ } + mapOf("RENAME_USER" to AdminLogRead.UNREAD, "DELETE_USER" to AdminLogRead.NOT_READABLE)
        val listing = AdminLogListing(listOf(event("REVOKE_ADMIN_PRIVILEGE", 65, user = "small.old@x.test")), read)

        stage.run(t, job, FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap(), adminLog = listing))

        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.unreadEvents).containsExactly("RENAME_USER")
        assertThat(scan.notReadableEvents).containsExactly("DELETE_USER")
        assertThat(repo.view(t.id, scan).single().targetKind).isEqualTo(AdminLogTargetKind.UNMATCHED)
    }

    @Test
    fun `with RENAME_USER unread no address is matched to a seat, and with it read the same event is`() {
        val unreadTenant = tenants.create("C-als-4", "als-4.test")
        seats.upsertAll(unreadTenant.id, listOf(user("admin"), user("a"), user("alice")))
        val unreadJob = jobs.create(unreadTenant.id, 90)
        val events = listOf(
            event("SUSPEND_USER", 3, user = "a@x.test"),
            event("CREATE_DATA_TRANSFER_REQUEST", 2, user = "a@x.test", destination = "alice@x.test"),
            event("RESET_SIGNIN_COOKIES", 1, user = "a@x.test", actor = null, caller = "KEY"),
        )
        val read = AdminLogEvents.NAMES.associateWith { AdminLogRead.READ } + mapOf("RENAME_USER" to AdminLogRead.UNREAD)

        stage.run(unreadTenant, unreadJob, FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap(), adminLog = AdminLogListing(events, read)))

        val unreadScan = repo.scan(unreadTenant.id, unreadJob.id)!!
        val unread = repo.view(unreadTenant.id, unreadScan).associateBy { it.name }
        assertThat(unread.values.filter { it.name != "RESET_SIGNIN_COOKIES" }).allSatisfy {
            assertThat(it.targetKind).describedAs("a@ may be a reused address: unknown, never a guessed person").isEqualTo(AdminLogTargetKind.UNMATCHED)
            assertThat(it.targetSeatId).isNull()
            assertThat(it.actorKind).isEqualTo(AdminLogActorKind.UNKNOWN)
            assertThat(it.actorSeatId).isNull()
            assertThat(it.actorDomain).isNull()
        }
        assertThat(unread.getValue("CREATE_DATA_TRANSFER_REQUEST").details).doesNotContainKey("destinationSeatId").containsEntry("destinationDomain", "x.test")
        assertThat(unread.getValue("RESET_SIGNIN_COOKIES").actorKind).describedAs("no address involved").isEqualTo(AdminLogActorKind.SYSTEM)
        assertThat(unreadScan.unmatchedTargets).isEqualTo(3)

        val readTenant = tenants.create("C-als-5", "als-5.test")
        val ids = seats.upsertAll(readTenant.id, listOf(user("admin"), user("a"), user("alice")))
        val readJob = jobs.create(readTenant.id, 90)
        stage.run(readTenant, readJob, FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap(), adminLog = AdminLogListing.allRead(events)))
        val matched = repo.view(readTenant.id, repo.scan(readTenant.id, readJob.id)!!).single { it.name == "SUSPEND_USER" }
        assertThat(matched.targetSeatId).isEqualTo(ids.getValue("g-a"))
        assertThat(matched.actorSeatId).isEqualTo(ids.getValue("g-admin"))
    }

    @Test
    fun `unmatched targets are counted over the events the scan's view shows`() {
        val t = tenants.create("C-als-6", "als-6.test")
        val job = jobs.create(t.id, 90)
        fun at(instant: Instant, q: String) =
            AdminLogEvent("$instant|$q|SUSPEND_USER|0", "SUSPEND_USER", AdminLogGroup.ACCOUNTS, instant, "admin@x.test", "USER", "gone@x.test", null, null)
        val listing = AdminLogListing.allRead(listOf(
            at(now.minus(Duration.ofDays(3)), "inside"),
            at(now.minus(AdminLogGroup.ACCOUNTS.window), "at-the-window-start"),
            at(now.plusMillis(200), "after-the-read"),
        ))

        stage.run(t, job, FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap(), adminLog = listing))

        val scan = repo.scan(t.id, job.id)!!
        assertThat(repo.view(t.id, scan).count { it.targetKind == AdminLogTargetKind.UNMATCHED }).isEqualTo(1)
        assertThat(scan.unmatchedTargets).isEqualTo(1)
    }

    @Test
    fun `the read asks each group from its own window, and a failed stage is recorded as the whole log unknown`() {
        val t = tenants.create("C-als-3", "als-3.test")
        val job = jobs.create(t.id, 90)
        val fake = FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap())
        stage.run(t, job, fake)
        assertThat(fake.adminLogAsked.single()[AdminLogGroup.SETTINGS]).isEqualTo(now.minus(Duration.ofDays(35)))
        assertThat(fake.adminLogAsked.single()[AdminLogGroup.ACCOUNTS]).isEqualTo(now.minus(Duration.ofDays(180)))

        stage.recordUnavailable(t, job, "ADMIN_LOG_STAGE_ERROR")
        val scan = repo.scan(t.id, job.id)!!
        assertThat(scan.fetched).isFalse()
        assertThat(scan.unavailableReason).isEqualTo("ADMIN_LOG_STAGE_ERROR")
        assertThat(scan.wholeLogUnread).isTrue()
    }
}
