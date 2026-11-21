package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.ForwardingActivity
import com.licencereclaim.google.ForwardingEvent
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.Duration
import java.time.Instant

/** Spec §3.1 as corrected (ruling 219): the leavers on the seat page, the one-line summary on their proposals. */
class LeaverApiTest : AgentTestBase() {
    @org.springframework.beans.factory.annotation.Autowired lateinit var proposals: com.licencereclaim.persistence.ProposalRepository
    @org.springframework.beans.factory.annotation.Autowired lateinit var leaverStorage: com.licencereclaim.persistence.LeaverStorageRepository
    private fun json(tenantId: java.util.UUID, path: String): JsonNode =
        objectMapper.readTree(mockMvc.get(path) { signedIn(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    @Test
    fun `a suspended, still licensed seat is a leaver with what the log shows, and its release says how many steps`() {
        seedPrices()
        val tenant = tenants.create("C-leaver-api", "leaver-api.test")
        val leaver = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-suspended-0@") }.primaryEmail
        val at = Instant.now().minus(Duration.ofDays(30))
        val suspend = AdminLogEvent("$at|q|SUSPEND_USER|0", "SUSPEND_USER", AdminLogGroup.ACCOUNTS, at, FixtureDomain.client.listUsers().first().primaryEmail, "USER", leaver, null, null)
        val client = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = AdminLogListing.allRead(listOf(suspend))
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

        val page = json(tenant.id, "/api/v1/scans/${job.id}/seats?size=1")
        val leavers = page["leavers"].toList()
        assertThat(leavers.map { it["email"].asText() }).hasSize(5).contains(leaver)
        val entry = leavers.single { it["email"].asText() == leaver }
        assertThat(entry["kind"].asText()).isEqualTo("SUSPENDED")
        assertThat(entry["steps"].single { it["step"].asText() == "SUSPENDED" }["status"].asText()).isEqualTo("SEEN")
        assertThat(entry["summary"]["seen"].asInt()).isEqualTo(1)
        assertThat(entry["summary"]["total"].asInt()).isEqualTo(4)
        val storageDate = leaverStorage.reportDate(tenant.id, job.id)!!.format(com.licencereclaim.savings.SavingsLabels.longDate)
        val storage = entry["steps"].single { it["step"].asText() == "STORAGE" }
        assertThat(storage["status"].asText()).isEqualTo("INFO")
        assertThat(storage["lines"].map { it.asText() }).containsExactly("Holds about 2 GB (Google's usage report of $storageDate).")

        fun releaseOf(prefix: String) = proposals.openForSeat(tenant.id, seatIdByEmailPrefix(tenant.id, prefix)).first { it.kind == ProposalKind.RELEASE_LICENCE }.id
        val release = json(tenant.id, "/api/v1/agent/proposals/${releaseOf("bs-suspended-0@")}")
        assertThat(release["leaver"]["seen"].asInt()).isEqualTo(1)
        assertThat(release["leaver"]["total"].asInt()).isEqualTo(4)
        assertThat(json(tenant.id, "/api/v1/agent/proposals/${releaseOf("bs-dormant-0@")}")["leaver"]?.isNull ?: true).isTrue()
        // Scheduled actions spec §2: the release carries the day the log shows the suspension, in the tenant's zone; none without one.
        assertThat(release["suspendedOn"].asText()).isEqualTo(at.atZone(java.time.ZoneId.of("Europe/Berlin")).toLocalDate().toString())
        assertThat(json(tenant.id, "/api/v1/agent/proposals/${releaseOf("bs-suspended-1@")}")["suspendedOn"].isNull).describedAs("no SUSPEND_USER in the log").isTrue()
        assertThat(json(tenant.id, "/api/v1/agent/proposals/${releaseOf("bs-dormant-0@")}")["suspendedOn"].isNull).isTrue()
    }

    @Test
    fun `an account deleted since the last scan is a leaver with its deletion and restore window, and its review carries the summary`() {
        seedPrices()
        val tenant = tenants.create("C-leaver-gone", "leaver-gone.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val gone = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-dormant-0@") }.primaryEmail
        // Deleted after the first scan saw it: a deletion from before then is an earlier departure (ruling 268).
        val at = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        val delete = AdminLogEvent("$at|q|DELETE_USER|0", "DELETE_USER", AdminLogGroup.ACCOUNTS, at, FixtureDomain.client.listUsers().first().primaryEmail, "USER", gone, null, null)
        val client = object : GoogleWorkspaceClient by FixtureDomain.clientWithout("bs-dormant-0") {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = AdminLogListing.allRead(listOf(delete))
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

        val leavers = json(tenant.id, "/api/v1/scans/${job.id}/seats?size=1")["leavers"].toList()
        assertThat(leavers).describedAs("the five suspended seats and the one gone").hasSize(6)
        val entry = leavers.single { it["email"].asText() == gone }
        assertThat(entry["kind"].asText()).isEqualTo("GONE")
        val steps = entry["steps"].associateBy { it["step"].asText() }
        assertThat(steps["DELETED"]!!["status"].asText()).isEqualTo("SEEN")
        assertThat(steps["RESTORE_WINDOW"]!!["lines"].map { it.asText() }).contains("Google lets you restore a deleted user for 20 days.")
        assertThat(steps).doesNotContainKeys("SUSPENDED", "STORAGE")
        assertThat(steps["NOT_VISIBLE"]!!["links"].single()["url"].asText()).isEqualTo("https://admin.google.com/ac/users")

        val review = proposals.openForSeat(tenant.id, seatIdByEmailPrefix(tenant.id, "bs-dormant-0@")).single { it.kind == ProposalKind.REVIEW }
        val dto = json(tenant.id, "/api/v1/agent/proposals/${review.id}")
        assertThat(dto["leaver"]["seen"].asInt()).isEqualTo(1)
        assertThat(dto["leaver"]["total"].asInt()).isEqualTo(4)
        assertThat(dto["leaver"]["logRead"].asBoolean()).isTrue()
    }

    private fun suspendedScan(tag: String, forwardingFrom: String? = null): Pair<java.util.UUID, java.util.UUID> {
        seedPrices()
        val tenant = tenants.create("C-leaver-$tag", "leaver-$tag.test")
        val at = Instant.now().minus(Duration.ofDays(30))
        val client = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = AdminLogListing.allRead(emptyList())
            override fun getMailForwardingEvents(start: Instant, end: Instant) =
                ForwardingActivity(listOfNotNull(forwardingFrom?.let { ForwardingEvent(it, "agency.example", at) }), true, start, end)
        }
        return tenant.id to orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY).id
    }

    private fun leaver(tenantId: java.util.UUID, jobId: java.util.UUID, prefix: String): JsonNode =
        json(tenantId, "/api/v1/scans/$jobId/seats?size=1")["leavers"].single { it["email"].asText().startsWith(prefix) }

    private fun JsonNode.step(name: String): JsonNode = this["steps"].single { it["step"].asText() == name }

    @Test
    fun `forwarding is matched to the leaver by address whatever its case, and only from a forwarding read that ran`() {
        val email = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-suspended-0@") }.primaryEmail
        val (tenantId, jobId) = suspendedScan("fwd", forwardingFrom = email.uppercase())
        val mail = leaver(tenantId, jobId, "bs-suspended-0@").step("MAIL")
        assertThat(mail["status"].asText()).isEqualTo("SEEN")
        assertThat(mail["lines"].single().asText()).startsWith("Forwarding to agency.example turned on ").endsWith(" by the account itself.")
        assertThat(leaver(tenantId, jobId, "bs-suspended-1@").step("MAIL")["status"].asText()).isEqualTo("NOT_SEEN")

        // The stored rows stay, but a read that did not run is no evidence of anything.
        jdbc.sql("update forwarding_scan set fetched = false where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        assertThat(leaver(tenantId, jobId, "bs-suspended-0@").step("MAIL")["status"].asText()).isEqualTo("NOT_SEEN")
    }

    @Test
    fun `a scan still running sends no leavers, and a failed one answers 409`() {
        val (tenantId, jobId) = suspendedScan("running")
        assertThat(json(tenantId, "/api/v1/scans/$jobId/seats?size=1")["leavers"]).hasSize(5)
        jdbc.sql("update scan_job set status = 'ROSTER_READY' where tenant_id = ? and id = ?").params(tenantId, jobId).update()
        assertThat(json(tenantId, "/api/v1/scans/$jobId/seats?size=1")["leavers"]).isEmpty()
        jdbc.sql("update scan_job set status = 'FAILED' where tenant_id = ? and id = ?").params(tenantId, jobId).update()
        mockMvc.get("/api/v1/scans/$jobId/seats?size=1") { signedIn(tenantId) }.andExpect { status { isConflict() } }
    }

    @Test
    fun `a leaver summary that cannot be built leaves the proposal without it, never fails the answer`() {
        val (tenantId, _) = suspendedScan("broken")
        val seat = seatIdByEmailPrefix(tenantId, "bs-suspended-0@")
        val release = proposals.openForSeat(tenantId, seat).first { it.kind == ProposalKind.RELEASE_LICENCE }.id
        assertThat(json(tenantId, "/api/v1/agent/proposals/$release")["leaver"]["total"].asInt()).isEqualTo(4)
        // Forced failure: a stored row the reader cannot map (details must be an object).
        val at = Instant.now().minus(Duration.ofDays(3))
        val job = jobs.latestFinished(tenantId)!!.id
        jdbc.sql(
            """insert into admin_log_event (tenant_id, event_key, event_name, event_group, occurred_at, actor_kind, target_seat_id, target_kind, details, first_scan_job_id, first_seen_at)
               values (?, 'broken', 'REVOKE_ASP', 'OFFBOARDING', ?, 'SYSTEM', ?, 'SEAT', '[1]'::jsonb, ?, ?)""",
        ).params(tenantId, java.sql.Timestamp.from(at), seat, job, java.sql.Timestamp.from(at)).update()
        val dto = json(tenantId, "/api/v1/agent/proposals/$release")
        assertThat(dto["id"].asText()).isEqualTo(release.toString())
        assertThat(dto["leaver"]?.isNull ?: true).isTrue()
    }

    @Test
    fun `a scan with no admin log read, as every scan before the admin log, has no leavers and no leaver summary`() {
        val (tenantId, jobId) = suspendedScan("pre-log")
        val seat = seatIdByEmailPrefix(tenantId, "bs-suspended-0@")
        val release = proposals.openForSeat(tenantId, seat).first { it.kind == ProposalKind.RELEASE_LICENCE }.id
        assertThat(json(tenantId, "/api/v1/agent/proposals/$release")["leaver"]["total"].asInt()).isEqualTo(4)
        // A scan that finished before V43 (or whose stage recorded nothing) has no admin_log_scan row: the read was never tried.
        jdbc.sql("delete from admin_log_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()

        val page = json(tenantId, "/api/v1/scans/$jobId/seats?size=1")
        assertThat(page["leavers"]).describedAs("never \"Could not check on this scan.\" for a read never attempted").isEmpty()
        assertThat(page["leaversUnavailable"].asBoolean()).isFalse()
        assertThat(page["seats"]).isNotEmpty()
        val dto = json(tenantId, "/api/v1/agent/proposals/$release")
        assertThat(dto["id"].asText()).isEqualTo(release.toString())
        assertThat(dto["leaver"]?.isNull ?: true).describedAs("never \"Google's admin log could not be read on this scan\"").isTrue()
    }

    @Test
    fun `a leaver checklist that cannot be built leaves the People page up, with leaversUnavailable`() {
        val (tenantId, jobId) = suspendedScan("unavailable")
        assertThat(json(tenantId, "/api/v1/scans/$jobId/seats?size=1")["leaversUnavailable"].asBoolean()).isFalse()
        val seat = seatIdByEmailPrefix(tenantId, "bs-suspended-0@")
        val at = Instant.now().minus(Duration.ofDays(3))
        jdbc.sql(
            """insert into admin_log_event (tenant_id, event_key, event_name, event_group, occurred_at, actor_kind, target_seat_id, target_kind, details, first_scan_job_id, first_seen_at)
               values (?, 'broken', 'REVOKE_ASP', 'OFFBOARDING', ?, 'SYSTEM', ?, 'SEAT', '[1]'::jsonb, ?, ?)""",
        ).params(tenantId, java.sql.Timestamp.from(at), seat, jobId, java.sql.Timestamp.from(at)).update()
        val page = json(tenantId, "/api/v1/scans/$jobId/seats?size=1")
        assertThat(page["leavers"]).isEmpty()
        assertThat(page["leaversUnavailable"].asBoolean()).isTrue()
        assertThat(page["seats"]).isNotEmpty()
    }
}
