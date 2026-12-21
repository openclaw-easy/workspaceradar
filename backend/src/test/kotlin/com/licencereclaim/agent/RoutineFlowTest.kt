package com.licencereclaim.agent

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.ScanOrchestrator.StartOutcome
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * The agent's routines end to end with `agent.enabled=true`: real scans of the fixture domain,
 * the real scan hook, composer, outbox and sender. Only SES is replaced, by [RecordingMailSender].
 */
class RoutineFlowTest : AgentTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var messages: AgentMessageRepository
    @Autowired lateinit var proposalsRepo: com.licencereclaim.persistence.ProposalRepository
    @Autowired lateinit var actionsRepo: com.licencereclaim.persistence.ActionRepository
    @Autowired lateinit var scheduler: RoutineScheduler
    @Autowired lateinit var sender: AgentMessageSender
    @Autowired lateinit var changes: ChangesRoutine
    @Autowired lateinit var composer: BriefingComposer
    @Autowired lateinit var props: AgentProperties
    @Autowired lateinit var sampleBriefing: SampleBriefing
    @Autowired lateinit var monitoring: com.licencereclaim.scan.MonitoringScheduler

    private val tokens = AgentTokens(AGENT_TEST_KEY)

    /** 07:00 in Berlin (CET) on Monday 2 November 2026. */
    private val mondayAt0700InBerlin = Instant.parse("2026-11-02T06:00:00Z")

    /**
     * The sender as it runs on [at]. A renewal reminder is dropped once its renewal date has passed,
     * so a countdown queued by a sweep on a fixed date is sent on that date, not the machine's:
     * otherwise those tests stop passing once the fixtures' renewal (2 December 2026) is past.
     */
    private fun senderOn(at: Instant) = AgentMessageSender(
        props, messages, routines, composer, tenants, com.licencereclaim.scan.ObjectProviderOf(mail), Clock.fixed(at, ZoneOffset.UTC),
    )

    /** A tenant whose admin connected (mixed case, as Google may return it), before any scan. */
    private fun connected(tag: String): UUID {
        seedPrices()
        val tenant = tenants.create("C-routine-$tag", "routine-$tag.test")
        credentials.save(tenant.id, "Admin@routine-$tag.test", "refresh-$tag", listOf("scope"))
        return tenant.id
    }

    private fun admin(tenantId: UUID) = "admin@${tenants.find(tenantId)!!.primaryDomain}"

    private fun scan(tenantId: UUID, client: GoogleWorkspaceClient = FixtureDomain.client): ScanJob =
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    private fun switchOn(tenantId: UUID, kind: RoutineKind) =
        routines.set(tenantId, kind, true, admin(tenantId), admin(tenantId), Instant.now())

    private fun rows(tenantId: UUID, kind: RoutineKind? = null): List<Map<String, Any?>> =
        jdbc.sql("select * from agent_message where tenant_id = ? order by created_at").param(tenantId).query().listOfRows()
            .filter { kind == null || it["routine_kind"] == kind.name }

    @Test
    fun `the sample briefing is sent once`() {
        val tenantId = connected("sample")
        scan(tenantId)

        val row = rows(tenantId).single()
        assertThat(row["sample"]).isEqualTo(true)
        assertThat(row["routine_kind"]).isEqualTo("WEEKLY_BRIEFING")
        assertThat(row["recipient"]).isEqualTo("admin@routine-sample.test")
        assertThat(tenants.find(tenantId)!!.sampleBriefingSentAt).isNotNull()

        assertThat(sender.sendDue()).isEqualTo(1)
        val email = mail.sent.single()
        assertThat(email.to).isEqualTo("admin@routine-sample.test")
        assertThat(email.subject).startsWith("A first look at routine-sample.test: ")
        assertThat(email.from).isEqualTo("Radar <radar@app.test>")
        val link = email.headers["List-Unsubscribe"]!!.removeSurrounding("<", ">")
        assertThat(link).startsWith("https://app.test/agent/unsubscribe?t=")
        assertThat(email.text).contains(link)
        val token = URLDecoder.decode(link.substringAfter("t="), StandardCharsets.UTF_8)
        assertThat(tokens.verify(token, tenantId, "admin@routine-sample.test")).isTrue()
        assertThat(email.headers["List-Unsubscribe-Post"]).isEqualTo("List-Unsubscribe=One-Click")

        scan(tenantId)
        assertThat(rows(tenantId)).hasSize(1)
        assertThat(sender.sendDue()).isZero()
    }

    @Test
    fun `actions off - no confirm link and no hint, even with names on`() {
        val tenantId = connected("noactions")
        tenants.setNamesInEmail(tenantId, true, "admin@routine-noactions.test")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenantId).update()
        scan(tenantId)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenantId).update()
        composer.compose(tenants.find(tenantId)!!, jobs.latestFinished(tenantId)!!, RoutineKind.WEEKLY_BRIEFING, "2026-W45", admin(tenantId), sample = false)
        val text = rows(tenantId).single()["rendered_text"] as String
        assertThat(text).doesNotContain("agent/a?t=").doesNotContain("turn on names").contains("approve one in the app.")
    }

    @Test
    fun `the sample names no seat`() {
        val tenantId = connected("sample-names")
        // Even with names allowed: nobody asked for the sample.
        tenants.setNamesInEmail(tenantId, true, "admin@routine-sample-names.test")
        scan(tenantId)
        sender.sendDue()
        val email = mail.sent.single()
        assertThat(email.text).contains("/p/")
        assertThat(email.text).doesNotContain("@fixture.example")
        assertThat(email.html).doesNotContain("@fixture.example")
    }

    @Test
    fun `no sample for a tenant with a routine already on, nor for a scheduled scan, nor without a connected admin`() {
        val routineOn = connected("sample-routine")
        switchOn(routineOn, RoutineKind.CHANGES)
        scan(routineOn)
        assertThat(rows(routineOn)).isEmpty()

        val noAdmin = tenants.create("C-routine-noadmin", "routine-noadmin.test").id
        seedPrices()
        scan(noAdmin)
        assertThat(rows(noAdmin)).isEmpty()
        assertThat(tenants.find(noAdmin)!!.sampleBriefingSentAt).isNull()

        val scheduled = connected("sample-scheduled")
        val job = scan(scheduled)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(scheduled).update()
        jdbc.sql("update tenant set sample_briefing_sent_at = null where id = ?").param(scheduled).update()
        sampleBriefing.scanReconciled(tenants.find(scheduled)!!, job.copy(trigger = ScanTrigger.SCHEDULED), AfterScanResult(emptyList(), emptyList(), emptyList()))
        assertThat(rows(scheduled)).isEmpty()
    }

    @Test
    fun `a second sweep in the same week queues nothing`() {
        val tenantId = connected("week")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)

        assertThat(scheduler.runDue(mondayAt0700InBerlin.minusSeconds(60))).describedAs("06:59 in Berlin").isZero()
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        assertThat(scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofHours(1)))).isZero()
        // Even with the routine's own record of the run lost, the period's message is unique.
        jdbc.sql("update agent_routine set last_period = null where tenant_id = ?").param(tenantId).update()
        assertThat(scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofHours(2)))).isZero()
        assertThat(rows(tenantId, RoutineKind.WEEKLY_BRIEFING)).hasSize(1)
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.lastPeriod).isEqualTo("2026-W45")

        assertThat(scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofDays(7)))).isEqualTo(1)
        assertThat(rows(tenantId, RoutineKind.WEEKLY_BRIEFING).map { it["period_key"] }).containsExactly("2026-W45", "2026-W46")
    }

    /** A previous weekly briefing, composed at [composedAt] and sent at [sentAt]. */
    private fun previousWeekly(tenantId: UUID, composedAt: Instant, sentAt: Instant) {
        messages.enqueue(
            tenantId = tenantId, routineKind = RoutineKind.WEEKLY_BRIEFING, periodKey = "2026-W44", scanJobId = null, recipient = admin(tenantId),
            messageId = "<prev@${tenants.find(tenantId)!!.primaryDomain}>", subject = "Your weekly briefing", facts = BriefingFixtures.priced(), text = "t", html = "h",
            writtenBy = com.licencereclaim.insight.WrittenBy.TEMPLATE, proposalIds = emptyList(), sample = false, createdAt = composedAt,
        )?.let { messages.markSent(it, null) }
        jdbc.sql("update agent_message set sent_at = ? where tenant_id = ? and period_key = '2026-W44'")
            .params(java.sql.Timestamp.from(sentAt), tenantId).update()
    }

    @Test
    fun `the weekly briefing reports the release Radar made`() {
        val tenantId = connected("done")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        val release = proposalsRepo.open(tenantId, Instant.now(), FixtureDomain.TODAY).first { it.kind == ProposalKind.RELEASE_LICENCE }
        // A previous briefing was composed a week ago and sent an hour later; the release finished between the two, so the
        // previous briefing's DONE window (ending when it was composed) did not hold it, and this one's must.
        val composedAt = Instant.now().minus(Duration.ofDays(7))
        val sentAt = composedAt.plus(Duration.ofHours(1))
        previousWeekly(tenantId, composedAt, sentAt)
        val id = actionsRepo.claim(tenantId, release, "Google-Apps", admin(tenantId), composedAt, composedAt.plusSeconds(60))!!
        actionsRepo.finish(tenantId, id, null, null, ActionOutcome.DONE, null, composedAt.plus(Duration.ofMinutes(30)))

        scheduler.runDue(mondayAt0700InBerlin)
        assertThat(sender.sendDue()).isEqualTo(1)
        assertThat(mail.sent.single().text).containsPattern("Since \\d+ \\w+, I released 1 licence you approved")
    }

    @Test
    fun `a release an earlier briefing reported, still between this briefing's two scans, is not said again as released outside Radar`() {
        val tenantId = connected("twice")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        val first = scan(tenantId)
        val now = Instant.now()
        // The first scan three days ago; Radar released a licence two days ago; the previous briefing, composed and sent a day
        // ago, reported it. The rescan (its rolling week, not Monday's) now sees the licence gone.
        jobs.backdateStartedAt(first.id, now.minus(Duration.ofDays(3)))
        val seat = seats.emails(tenantId).entries.first { it.value.startsWith("bs-dormant-0@") }.key
        val release = proposalsRepo.open(tenantId, now, FixtureDomain.TODAY)
            .first { it.kind == ProposalKind.RELEASE_LICENCE && it.subjectId == seat && it.skuId == FixtureDomain.SKU_STANDARD }
        val id = actionsRepo.claim(tenantId, release, "Google-Apps", admin(tenantId), now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(2)))!!
        actionsRepo.finish(tenantId, id, null, null, ActionOutcome.DONE, null, now.minus(Duration.ofDays(2)).plusSeconds(5))
        previousWeekly(tenantId, now.minus(Duration.ofDays(1)), now.minus(Duration.ofDays(1)).plusSeconds(60))
        scan(tenantId, FixtureDomain.clientWithLicences(withoutLicence = setOf("bs-dormant-0" to FixtureDomain.SKU_STANDARD)))

        val job = jobs.latestFinished(tenantId)!!
        val queued = composer.compose(tenants.find(tenantId)!!, job, RoutineKind.WEEKLY_BRIEFING, "2026-W45", admin(tenantId), sample = false)
        val text = jdbc.sql("select rendered_text from agent_message where id = ?").param((queued as ComposeResult.Queued).id).query(String::class.java).single()
        assertThat(text).doesNotContain("licence released").doesNotContain("licences released").doesNotContain("I released")
    }

    @Test
    fun `the first weekly reports a Radar release older than a week that its change set leaves out`() {
        val tenantId = connected("first-old")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        val first = scan(tenantId)
        val now = Instant.now()
        // No briefing yet. The first scan ten days ago; Radar released a licence nine days ago; the rescan now sees it gone.
        // The change set leaves the release to the DONE part, so the DONE window must reach back to the change's first scan.
        jobs.backdateStartedAt(first.id, now.minus(Duration.ofDays(10)))
        val seat = seats.emails(tenantId).entries.first { it.value.startsWith("bs-dormant-0@") }.key
        val release = proposalsRepo.open(tenantId, now, FixtureDomain.TODAY)
            .first { it.kind == ProposalKind.RELEASE_LICENCE && it.subjectId == seat && it.skuId == FixtureDomain.SKU_STANDARD }
        val at = now.minus(Duration.ofDays(9))
        val id = actionsRepo.claim(tenantId, release, "Google-Apps", admin(tenantId), at, at)!!
        actionsRepo.finish(tenantId, id, null, null, ActionOutcome.DONE, null, at.plusSeconds(5))
        scan(tenantId, FixtureDomain.clientWithLicences(withoutLicence = setOf("bs-dormant-0" to FixtureDomain.SKU_STANDARD)))

        val job = jobs.latestFinished(tenantId)!!
        val queued = composer.compose(tenants.find(tenantId)!!, job, RoutineKind.WEEKLY_BRIEFING, "2026-W45", admin(tenantId), sample = false)
        val text = jdbc.sql("select rendered_text from agent_message where id = ?").param((queued as ComposeResult.Queued).id).query(String::class.java).single()
        assertThat(text).containsPattern("Since \\d+ \\w+, I released 1 licence you approved")
    }

    @Test
    fun `two Mondays with nothing new - the second briefing is quiet`() {
        val tenantId = connected("quiet")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        scheduler.runDue(mondayAt0700InBerlin)
        assertThat(sender.sendDue()).isEqualTo(1)
        assertThat(mail.sent.single().subject).startsWith("Your weekly briefing for ")

        scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofDays(7)))
        assertThat(sender.sendDue()).isEqualTo(1)
        val second = mail.sent.last()
        assertThat(second.subject).isEqualTo("A quiet week on routine-quiet.test")
        assertThat(second.text).contains("Nothing changed since ").doesNotContain("You're paying")
        assertThat(rows(tenantId, RoutineKind.WEEKLY_BRIEFING).last()["written_by"]).isEqualTo("TEMPLATE")
    }

    @Test
    fun `the weekly briefing follows the tenant's own time zone`() {
        val tenantId = connected("zone")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        tenants.setTimeZone(tenantId, java.time.ZoneId.of("America/New_York"))
        scan(tenantId)
        // 07:00 in Berlin is 01:00 in New York: not yet.
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isZero()
        assertThat(scheduler.runDue(Instant.parse("2026-11-02T12:00:00Z"))).isEqualTo(1)
    }

    @Test
    fun `the weekly briefing carries the fixture's number`() {
        val tenantId = connected("number")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        scheduler.runDue(mondayAt0700InBerlin)
        assertThat(sender.sendDue()).isEqualTo(1)

        val email = mail.sent.single()
        assertThat(email.subject).startsWith("Your weekly briefing for routine-number.test: ")
            .contains("916.90 EUR a month on 60 seats: 55 unused in 90 days, 5 suspended")
        val proposalLines = email.text.lines().filter { "https://app.test/p/" in it }
        assertThat(proposalLines).hasSize(BriefingFactsBuilder.MAX_PROPOSALS)
        // 58 releases, 55 suspensions and 5 Archived User reviews are open; the email lists the five biggest and says so.
        assertThat(email.text).contains("118 proposals are waiting for your decision; here are the 5 biggest. Nothing happens until you approve one in the app.")
        assertThat(email.text).doesNotContain("@fixture.example")
        assertThat(email.html).doesNotContain("@fixture.example")

        tenants.setNamesInEmail(tenantId, true, admin(tenantId))
        // Say the first briefing was composed and went out before these proposals existed, so the second is not a quiet week.
        jdbc.sql("update agent_message set created_at = ?, sent_at = ? where tenant_id = ? and period_key = '2026-W45'")
            .params(java.sql.Timestamp.from(mondayAt0700InBerlin.minus(Duration.ofDays(30))), java.sql.Timestamp.from(mondayAt0700InBerlin.minus(Duration.ofDays(30))), tenantId).update()
        scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofDays(7)))
        assertThat(sender.sendDue()).isEqualTo(1)
        assertThat(mail.sent.last().text).contains("@fixture.example")
    }

    @Test
    fun `a free tenant gets no routine`() {
        val tenantId = connected("free")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        val unpaid = RoutineScheduler(props, routines, tenants, jobs, composer, Entitlement { false })
        assertThat(unpaid.runDue(mondayAt0700InBerlin)).isZero()
        assertThat(rows(tenantId, RoutineKind.WEEKLY_BRIEFING)).isEmpty()
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.lastPeriod).isNull()
    }

    @Test
    fun `no routine runs before the tenant's first finished scan`() {
        val tenantId = connected("unscanned")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isZero()
        assertThat(rows(tenantId)).isEmpty()
    }

    @Test
    fun `the changes routine sends after a scheduled scan that found something`() {
        val tenantId = connected("changes")
        scan(tenantId)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenantId).update()
        switchOn(tenantId, RoutineKind.CHANGES)

        // The real path: the monitoring sweep's entry point, on its own executor.
        val started = orchestrator.startIfIdle(
            tenantId, FixtureDomain.THRESHOLD_DAYS, ScanTrigger.SCHEDULED, { FixtureDomain.clientWithout("bs-dormant-0") }, FixtureDomain.TODAY,
        )
        val jobId = (started as StartOutcome.Started).job.id
        awaitTerminal(tenantId, jobId)
        val deadline = System.currentTimeMillis() + 10_000
        while (rows(tenantId, RoutineKind.CHANGES).isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)

        val row = rows(tenantId, RoutineKind.CHANGES).single()
        assertThat(row["period_key"]).isEqualTo(jobId.toString())
        assertThat(row["scan_job_id"]).isEqualTo(jobId)
        assertThat(row["subject"] as String).startsWith("What changed on routine-changes.test")
        assertThat(sender.sendDue()).isEqualTo(1)
        assertThat(mail.sent.single().text).contains("You're getting this because change emails are on for routine-changes.test.")
    }

    @Test
    fun `the changes routine stays quiet for nothing new, a manual scan, a routine off, or a weekly briefing about to go`() {
        val tenantId = connected("changes-quiet")
        scan(tenantId)
        // A second scan with a user gone: its briefing has a changes part to send.
        val job = scan(tenantId, FixtureDomain.clientWithout("bs-dormant-0"))
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenantId).update()
        val tenant = tenants.find(tenantId)!!
        val scheduled = job.copy(trigger = ScanTrigger.SCHEDULED)
        val something = AfterScanResult(listOf(UUID.randomUUID()), emptyList(), emptyList())
        // Sunday 1 November 2026, 10:00 and 08:00 in Berlin: the weekly briefing opens Monday 07:00.
        fun at(instant: String) = ChangesRoutine(routines, composer, Entitlement.EVERYONE, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC))
        val sundayMorning = at("2026-11-01T07:00:00Z") // 21 hours before
        val saturday = at("2026-10-31T09:00:00Z")      // 46 hours before

        sundayMorning.scanReconciled(tenant, scheduled, something)
        assertThat(rows(tenantId)).describedAs("routine not on").isEmpty()

        switchOn(tenantId, RoutineKind.CHANGES)
        sundayMorning.scanReconciled(tenant, scheduled, AfterScanResult(emptyList(), emptyList(), listOf(UUID.randomUUID())))
        sundayMorning.scanReconciled(tenant, job, something)
        assertThat(rows(tenantId)).describedAs("nothing created or resolved; a manual scan").isEmpty()

        // Weekly off: a change on Sunday morning is news.
        sundayMorning.scanReconciled(tenant, scheduled, something)
        assertThat(rows(tenantId, RoutineKind.CHANGES)).hasSize(1)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenantId).update()

        // Weekly on: within 24 hours of it the briefing says it; earlier, the change email does.
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        sundayMorning.scanReconciled(tenant, scheduled, something)
        assertThat(rows(tenantId, RoutineKind.CHANGES)).describedAs("the weekly briefing opens within 24 hours").isEmpty()
        saturday.scanReconciled(tenant, scheduled, something)
        assertThat(rows(tenantId, RoutineKind.CHANGES)).hasSize(1)
    }

    @Test
    fun `a scan whose findings changed nothing the changes part says sends no change email`() {
        val tenantId = connected("changes-nothing")
        // A first scan opens many findings, but has no earlier scan to differ from: no changes part.
        val job = scan(tenantId)
        jdbc.sql("delete from agent_message where tenant_id = ?").param(tenantId).update()
        switchOn(tenantId, RoutineKind.CHANGES)
        val tenant = tenants.find(tenantId)!!
        assertThat(composer.factsFor(tenant, job, sample = false)!!.changes.empty).isTrue()

        val saturday = ChangesRoutine(routines, composer, Entitlement.EVERYONE, Clock.fixed(Instant.parse("2026-10-31T09:00:00Z"), ZoneOffset.UTC))
        saturday.scanReconciled(tenant, job.copy(trigger = ScanTrigger.SCHEDULED), AfterScanResult(listOf(UUID.randomUUID()), listOf(UUID.randomUUID()), emptyList()))
        assertThat(rows(tenantId, RoutineKind.CHANGES)).isEmpty()
    }

    @Test
    fun `a stale scan pauses the weekly briefing with one notice, and a fresh scan restores it`() {
        val tenantId = connected("stale-scan")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        val old = scan(tenantId)
        jobs.backdateStartedAt(old.id, mondayAt0700InBerlin.minus(Duration.ofDays(20)))
        tenants.setMonitoring(tenantId, false) // or no notice: a rescan would be on its way

        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        val notice = rows(tenantId).single()
        assertThat(notice["period_key"]).isEqualTo("paused|${old.id}")
        assertThat(notice["written_by"]).isEqualTo("TEMPLATE")
        assertThat(notice["subject"]).isEqualTo("Weekly rescans are paused for routine-stale-scan.test")
        assertThat(notice["rendered_text"] as String)
            .contains("The latest scan of routine-stale-scan.test is from ")
            .contains("Open the app to run a scan, and I'll pick the weekly briefing up from the next one.")
            .contains("https://app.test/agent/unsubscribe?t=")
            .doesNotContain("EUR")
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.lastPeriod).isEqualTo("2026-W45")

        assertThat(scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofDays(7)))).isZero()
        assertThat(rows(tenantId)).hasSize(1)
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.lastPeriod).isEqualTo("2026-W46")

        // A fresh scan, a day before the next Monday (dated against the sweep's clock, not the test machine's).
        jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.plus(Duration.ofDays(13)))
        assertThat(scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofDays(14)))).isEqualTo(1)
        assertThat(rows(tenantId).last()["period_key"]).isEqualTo("2026-W47")
        assertThat(rows(tenantId).last()["subject"] as String).startsWith("Your weekly briefing for ")
    }

    @Test
    fun `a stale scan with a rescan coming sends no paused notice, and the briefing follows the fresh scan`() {
        val tenantId = connected("renewed")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.minus(Duration.ofDays(60)))

        // The plan just came back: monitoring has it due at its next sweep. Nothing goes, and the period stays due.
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isZero()
        assertThat(rows(tenantId)).isEmpty()
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.lastPeriod).isNull()

        jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.minus(Duration.ofHours(1)))
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        assertThat(rows(tenantId).single()["subject"] as String).startsWith("Your weekly briefing for ")
    }

    @Test
    fun `a monthly statement speaks no money from an old scan, and waits for a fresh one`() {
        val tenantId = connected("stale-month")
        switchOn(tenantId, RoutineKind.MONTHLY_SAVINGS_STATEMENT)
        jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.minus(Duration.ofDays(200)))

        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isZero()
        assertThat(rows(tenantId)).isEmpty()

        jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.minus(Duration.ofHours(1)))
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
    }

    @Test
    fun `the renewal countdown sends once per threshold, with its own lead`() {
        val tenantId = connected("countdown")
        // The full email takes "today" from the composer's clock, which is the machine's, so this test
        // runs on the latest 07:00 in Berlin with a renewal 30 days after it, not on fixed dates.
        val berlin = tenants.find(tenantId)!!.timeZone
        val sweep = java.time.ZonedDateTime.now(berlin).let { now ->
            now.toLocalDate().atTime(RoutineClock.SEND_FROM).atZone(berlin).let { if (it.isAfter(now)) it.minusDays(1) else it }
        }.toInstant()
        val renewal = sweep.atZone(berlin).toLocalDate().plusDays(30)
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, renewal)
        switchOn(tenantId, RoutineKind.RENEWAL_COUNTDOWN)
        jobs.backdateStartedAt(scan(tenantId).id, sweep.minus(Duration.ofHours(1)))
        assertThat(scheduler.runDue(sweep)).isEqualTo(1)
        assertThat(scheduler.runDue(sweep)).describedAs("once per threshold").isZero()
        assertThat(rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN).single()["period_key"]).isEqualTo("R30|$renewal")
        sender.sendDue()
        val email = mail.sent.last()
        assertThat(email.subject).startsWith("Your renewal countdown for routine-countdown.test")
        assertThat(email.text).contains("Your annual plan renews on ${renewal.format(com.licencereclaim.savings.SavingsLabels.longDate)}.")
            .contains("under Billing and bring your user count down before it renews.")
            .contains("because the renewal countdown is on for routine-countdown.test.")
            .doesNotContain("@fixture.example")
    }

    @Test
    fun `a stale scan sends the countdown as a fixed notice with no figure, once per threshold, and does not wait for a rescan`() {
        val tenantId = connected("countdown-stale")
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 12, 2))
        switchOn(tenantId, RoutineKind.RENEWAL_COUNTDOWN)
        val old = scan(tenantId)
        jobs.backdateStartedAt(old.id, mondayAt0700InBerlin.minus(Duration.ofDays(200)))
        assertThat(monitoring.rescanIsComing(tenantId, mondayAt0700InBerlin)).describedAs("a reminder need not wait for one").isTrue()

        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).describedAs("once per threshold").isZero()
        val row = rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN).single()
        assertThat(row["period_key"]).isEqualTo("R30|2026-12-02")
        assertThat(row["written_by"]).isEqualTo("TEMPLATE")
        assertThat(routines.find(tenantId, RoutineKind.RENEWAL_COUNTDOWN)!!.lastPeriod).isEqualTo("R30|2026-12-02")
        assertThat(row["facts"].toString()).describedAs("no figure kept either").doesNotContain("monthlyMinor\":1")

        assertThat(senderOn(mondayAt0700InBerlin).sendDue()).isEqualTo(1)
        val email = mail.sent.last()
        assertThat(email.subject).isEqualTo("Your renewal countdown for routine-countdown-stale.test")
        val scanOn = mondayAt0700InBerlin.minus(Duration.ofDays(200)).atZone(tenants.find(tenantId)!!.timeZone).toLocalDate().format(com.licencereclaim.savings.SavingsLabels.longDate)
        assertThat(email.text)
            .contains("Your annual plan renews on 2 December 2026, 30 days after 2 November 2026, the date of this reminder.")
            .contains("To lower the bill, choose \"Auto-renew my contract with fewer licenses\" under Billing and bring your user count down before it renews.")
            .contains("The latest scan of routine-countdown-stale.test is from $scanOn, too old to quote figures from, so this reminder has none. Open the app to run a scan.")
            .contains("because the renewal countdown is on for routine-countdown-stale.test.")
            .contains("https://app.test/agent/unsubscribe?t=")
            .doesNotContain("EUR").doesNotContain("could save").doesNotContain("@fixture.example").doesNotContain("tomorrow")

        // A fresh scan within the same threshold owes nothing more; the next threshold speaks again, stale or not.
        assertThat(scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofDays(1)))).isZero()
        val sixteenDaysOut = Instant.parse("2026-11-16T06:00:00Z")
        assertThat(scheduler.runDue(sixteenDaysOut)).isEqualTo(1)
        assertThat(rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN).last()["period_key"]).isEqualTo("R16|2026-12-02")
    }

    @Test
    fun `on the renewal day itself a stale scan's notice states the day and no count`() {
        val tenantId = connected("countdown-day")
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 11, 2))
        switchOn(tenantId, RoutineKind.RENEWAL_COUNTDOWN)
        jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.minus(Duration.ofDays(200)))
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        assertThat(rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN).single()["rendered_text"] as String)
            .contains("Your annual plan renews on 2 November 2026, the date of this reminder.").doesNotContain("days after")
    }

    /** Weekly briefing and countdown both on, for a renewal on [renewal], with a fresh scan; [stale] ages it instead. */
    private fun weeklyAndCountdown(tag: String, renewal: LocalDate, stale: Boolean = false): UUID {
        val tenantId = connected(tag)
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, renewal)
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        switchOn(tenantId, RoutineKind.RENEWAL_COUNTDOWN)
        val startedAt = if (stale) mondayAt0700InBerlin.minus(Duration.ofDays(200)) else mondayAt0700InBerlin.minus(Duration.ofHours(1))
        jobs.backdateStartedAt(scan(tenantId).id, startedAt)
        return tenantId
    }

    private val tuesdayAt0700InBerlin = Instant.parse("2026-11-03T06:00:00Z")

    @Test
    fun `on a Monday the countdown waits a day for the weekly briefing, stays due, and goes on Tuesday`() {
        val tenantId = weeklyAndCountdown("hold", LocalDate.of(2026, 12, 2))

        assertThat(scheduler.runDue(mondayAt0700InBerlin)).describedAs("the weekly alone").isEqualTo(1)
        assertThat(rows(tenantId, RoutineKind.WEEKLY_BRIEFING)).hasSize(1)
        assertThat(rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN)).isEmpty()
        assertThat(routines.find(tenantId, RoutineKind.RENEWAL_COUNTDOWN)!!.lastPeriod).describedAs("not marked run").isNull()

        assertThat(scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofMinutes(15)))).describedAs("the next sweep that day, too").isZero()

        assertThat(scheduler.runDue(tuesdayAt0700InBerlin)).isEqualTo(1)
        assertThat(rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN).single()["period_key"]).isEqualTo("R30|2026-12-02")
        assertThat(scheduler.runDue(tuesdayAt0700InBerlin.plus(Duration.ofMinutes(15)))).isZero()
    }

    @Test
    fun `a countdown held across a threshold goes under the next one, so one reminder goes and none is lost`() {
        // Monday is 31 days out, the 90-day period; Tuesday is 30 days out, the next one.
        val thirty = weeklyAndCountdown("hold-30", LocalDate.of(2026, 12, 3))
        assertThat(RoutineClock.periodKey(RoutineKind.RENEWAL_COUNTDOWN, mondayAt0700InBerlin.atZone(java.time.ZoneId.of("Europe/Berlin")).toLocalDateTime(), LocalDate.of(2026, 12, 3))).isEqualTo("R90|2026-12-03")
        scheduler.runDue(mondayAt0700InBerlin)
        assertThat(rows(thirty, RoutineKind.RENEWAL_COUNTDOWN)).isEmpty()
        scheduler.runDue(tuesdayAt0700InBerlin)
        assertThat(rows(thirty, RoutineKind.RENEWAL_COUNTDOWN).single()["period_key"]).isEqualTo("R30|2026-12-03")
        assertThat(routines.find(thirty, RoutineKind.RENEWAL_COUNTDOWN)!!.lastPeriod).isEqualTo("R30|2026-12-03")

        // The same at the last threshold.
        val sixteen = weeklyAndCountdown("hold-16", LocalDate.of(2026, 11, 19))
        scheduler.runDue(mondayAt0700InBerlin)
        assertThat(rows(sixteen, RoutineKind.RENEWAL_COUNTDOWN)).isEmpty()
        scheduler.runDue(tuesdayAt0700InBerlin)
        assertThat(rows(sixteen, RoutineKind.RENEWAL_COUNTDOWN).single()["period_key"]).isEqualTo("R16|2026-11-19")
    }

    @Test
    fun `the renewal day has no tomorrow, so the countdown is not held then, and the day before it holds to the day itself`() {
        val onTheDay = weeklyAndCountdown("hold-day", LocalDate.of(2026, 11, 2))
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).describedAs("both").isEqualTo(2)
        assertThat(rows(onTheDay, RoutineKind.RENEWAL_COUNTDOWN).single()["period_key"]).isEqualTo("R16|2026-11-02")

        val dayBefore = weeklyAndCountdown("hold-eve", LocalDate.of(2026, 11, 3))
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        assertThat(rows(dayBefore, RoutineKind.RENEWAL_COUNTDOWN)).isEmpty()
        assertThat(scheduler.runDue(tuesdayAt0700InBerlin)).isEqualTo(1)
        assertThat(rows(dayBefore, RoutineKind.RENEWAL_COUNTDOWN).single()["period_key"]).isEqualTo("R16|2026-11-03")
    }

    @Test
    fun `no weekly briefing means no hold, and a stale scan's notice is never held`() {
        val noWeekly = connected("hold-none")
        tenants.updatePlan(noWeekly, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 12, 2))
        switchOn(noWeekly, RoutineKind.RENEWAL_COUNTDOWN)
        routines.set(noWeekly, RoutineKind.WEEKLY_BRIEFING, false, admin(noWeekly), admin(noWeekly), Instant.now())
        jobs.backdateStartedAt(scan(noWeekly).id, mondayAt0700InBerlin.minus(Duration.ofHours(1)))
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        assertThat(rows(noWeekly, RoutineKind.RENEWAL_COUNTDOWN)).hasSize(1)

        // A rescan is coming, so no weekly goes at all; the notice has nothing to wait for.
        val waiting = weeklyAndCountdown("hold-stale", LocalDate.of(2026, 12, 2), stale = true)
        assertThat(monitoring.rescanIsComing(waiting, mondayAt0700InBerlin)).isTrue()
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        assertThat(rows(waiting, RoutineKind.WEEKLY_BRIEFING)).isEmpty()
        assertThat(rows(waiting, RoutineKind.RENEWAL_COUNTDOWN)).hasSize(1)
    }

    /** A countdown queued for this tenant, its period moved to a renewal on [renewal]. */
    private fun queuedCountdown(tag: String, renewal: LocalDate): UUID {
        val tenantId = connected(tag)
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 12, 2))
        switchOn(tenantId, RoutineKind.RENEWAL_COUNTDOWN)
        jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.minus(Duration.ofHours(1)))
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        jdbc.sql("update agent_message set period_key = ? where tenant_id = ? and routine_kind = 'RENEWAL_COUNTDOWN'").params("R16|$renewal", tenantId).update()
        return tenantId
    }

    @Test
    fun `a countdown still waiting when its renewal date has passed is dropped, and recorded, not sent`() {
        val berlinToday = LocalDate.now(java.time.ZoneId.of("Europe/Berlin"))
        val tenantId = queuedCountdown("past", berlinToday.minusDays(1))

        assertThat(sender.sendDue()).isZero()

        assertThat(mail.sent).isEmpty()
        val row = rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN).single()
        assertThat(row["last_error"]).isEqualTo("RENEWAL_DATE_PASSED")
        assertThat(row["sent_at"]).isNull()
        assertThat(sender.sendDue()).describedAs("closed for good").isZero()
    }

    @Test
    fun `a countdown sent on the renewal day itself still goes`() {
        val berlinToday = LocalDate.now(java.time.ZoneId.of("Europe/Berlin"))
        queuedCountdown("on-the-day", berlinToday)
        assertThat(sender.sendDue()).isEqualTo(1)
        assertThat(mail.sent).hasSize(1)
    }

    @Test
    fun `a countdown left on sends nothing once the plan is no longer annual`() {
        for (plan in listOf(PlanType.FLEXIBLE, PlanType.UNKNOWN)) {
            val tenantId = connected("countdown-$plan".lowercase())
            tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 12, 2))
            switchOn(tenantId, RoutineKind.RENEWAL_COUNTDOWN)
            tenants.updatePlan(tenantId, plan, LocalDate.of(2026, 12, 2))
            jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.minus(Duration.ofHours(1)))
            scheduler.runDue(mondayAt0700InBerlin)
            assertThat(rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN)).describedAs(plan.name).isEmpty()
        }
    }

    @Test
    fun `no sample to an address that stopped these emails`() {
        val tenantId = connected("opted-out")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        assertThat(rows(tenantId).filter { it["sample"] == true }).isEmpty()
        routines.disableAllFor(tenantId, admin(tenantId))

        scan(tenantId)
        sender.sendDue()

        assertThat(rows(tenantId).filter { it["sample"] == true }).isEmpty()
        assertThat(mail.sent).isEmpty()
        assertThat(tenants.find(tenantId)!!.sampleBriefingSentAt).isNull()
    }

    @Test
    fun `a sample waiting to go is stopped by a routine switched on meanwhile`() {
        val tenantId = connected("sample-then-on")
        scan(tenantId)
        assertThat(rows(tenantId).filter { it["sample"] == true }).hasSize(1)
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)

        sender.sendDue()

        assertThat(mail.sent).isEmpty()
        assertThat(rows(tenantId).single()["last_error"]).isEqualTo("RECIPIENT_CHANGED")
    }

    @Test
    fun `names switched off before the send are out of the email and of what the row keeps`() {
        val tenantId = connected("names-off")
        tenants.setNamesInEmail(tenantId, true, admin(tenantId))
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        scheduler.runDue(mondayAt0700InBerlin)
        val queued = rows(tenantId, RoutineKind.WEEKLY_BRIEFING).single()
        assertThat(queued["names_seats"]).isEqualTo(true)
        assertThat(queued["rendered_text"] as String).contains("@fixture.example")

        tenants.setNamesInEmail(tenantId, false, admin(tenantId))
        assertThat(sender.sendDue()).isEqualTo(1)

        val email = mail.sent.single()
        assertThat(email.text).doesNotContain("@fixture.example").contains("118 proposals are waiting")
        assertThat(email.html).doesNotContain("@fixture.example")
        val row = rows(tenantId, RoutineKind.WEEKLY_BRIEFING).single()
        assertThat(row["rendered_text"]).isEqualTo(email.text)
        assertThat(row["rendered_html"]).isEqualTo(email.html)
        assertThat(row["written_by"]).isEqualTo("TEMPLATE")
        assertThat(row["names_seats"]).isEqualTo(false)
        assertThat(row["sent_at"]).isNotNull()
    }

    @Test
    fun `a message queued with no names keeps its words whatever the setting says`() {
        val tenantId = connected("names-never")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        scheduler.runDue(mondayAt0700InBerlin)
        jdbc.sql("update agent_message set rendered_text = 'the words as queued' where tenant_id = ?").param(tenantId).update()

        assertThat(sender.sendDue()).isEqualTo(1)

        assertThat(mail.sent.single().text).isEqualTo("the words as queued")
    }

    @Test
    fun `a frozen subject with a line break goes out as the template's, never as it was`() {
        val tenantId = connected("bad-subject")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        scheduler.runDue(mondayAt0700InBerlin)
        jdbc.sql("update agent_message set subject = ? where tenant_id = ?").params("Your weekly briefing: Idle\r\nBcc: x", tenantId).update()

        assertThat(sender.sendDue()).isEqualTo(1)

        assertThat(mail.sent.single().subject).startsWith("Your weekly briefing for routine-bad-subject.test: ").doesNotContain("\n").doesNotContain("Bcc")
    }

    @Test
    fun `a renewal notice whose frozen subject no longer holds goes out as the notice, never as a briefing`() {
        val tenantId = connected("notice-subject")
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2026, 12, 2))
        switchOn(tenantId, RoutineKind.RENEWAL_COUNTDOWN)
        jobs.backdateStartedAt(scan(tenantId).id, mondayAt0700InBerlin.minus(Duration.ofDays(200)))
        assertThat(scheduler.runDue(mondayAt0700InBerlin)).isEqualTo(1)
        jdbc.sql("update agent_message set subject = ? where tenant_id = ?").params("Your renewal countdown\r\nBcc: x", tenantId).update()

        assertThat(senderOn(mondayAt0700InBerlin).sendDue()).isEqualTo(1)

        val email = mail.sent.single()
        assertThat(email.subject).isEqualTo("Your renewal countdown for routine-notice-subject.test")
        assertThat(email.text).contains("too old to quote figures from, so this reminder has none.").doesNotContain("From the scan of")
        val row = rows(tenantId, RoutineKind.RENEWAL_COUNTDOWN).single()
        assertThat(row["subject"]).isEqualTo(email.subject)
        assertThat(row["rendered_text"] as String).contains("too old to quote figures from")
    }

    @Test
    fun `send re-checks consent`() {
        val tenantId = connected("consent")
        switchOn(tenantId, RoutineKind.WEEKLY_BRIEFING)
        scan(tenantId)
        scheduler.runDue(mondayAt0700InBerlin)
        routines.set(tenantId, RoutineKind.WEEKLY_BRIEFING, false, admin(tenantId), admin(tenantId), Instant.now())

        assertThat(sender.sendDue()).isZero()
        assertThat(mail.sent).isEmpty()
        val row = rows(tenantId, RoutineKind.WEEKLY_BRIEFING).single()
        assertThat(row["last_error"]).isEqualTo("RECIPIENT_CHANGED")
        assertThat(row["sent_at"]).isNull()

        // On again, but for someone else: the queued message was for the first address.
        routines.set(tenantId, RoutineKind.WEEKLY_BRIEFING, true, "finance@routine-consent.test", "finance@routine-consent.test", Instant.now())
        scheduler.runDue(mondayAt0700InBerlin.plus(Duration.ofDays(7)))
        jdbc.sql("update agent_routine set recipient = ? where tenant_id = ?").params(admin(tenantId), tenantId).update()
        assertThat(sender.sendDue()).isZero()
        assertThat(rows(tenantId, RoutineKind.WEEKLY_BRIEFING).map { it["last_error"] }).containsOnly("RECIPIENT_CHANGED")
    }

    @Test
    fun `a failed send is retried with back-off, not at once`() {
        val tenantId = connected("retry")
        scan(tenantId)
        mail.failures += RecordingMailSender.throttled()

        assertThat(sender.sendDue()).isZero()
        assertThat(sender.sendDue()).isZero()
        val row = rows(tenantId).single()
        assertThat(row["attempts"]).isEqualTo(1)
        assertThat(row["last_error"]).isEqualTo("MailSendFailed: SES Throttling (HTTP 400)")

        jdbc.sql("update agent_message set last_attempt_at = now() - interval '31 minutes' where tenant_id = ?").param(tenantId).update()
        assertThat(sender.sendDue()).isEqualTo(1)
        assertThat(mail.sent).hasSize(1)
        assertThat(rows(tenantId).single()["attempts"]).isEqualTo(2)
    }

    @Test
    fun `a message older than a week is never sent`() {
        val tenantId = connected("stale")
        scan(tenantId)
        jdbc.sql("update agent_message set created_at = now() - interval '8 days' where tenant_id = ?").param(tenantId).update()
        assertThat(sender.sendDue()).isZero()
        assertThat(mail.sent).isEmpty()
    }

    /** DATA-INVENTORY gap 6: a failure whose message carries the address must not put it in the logs or in last_error. */
    @Test
    fun `an unexpected failure that names the recipient keeps the address out of the logs and the outbox`() {
        val tenantId = connected("leaky")
        scan(tenantId)
        mail.failures += IllegalStateException("could not deliver to admin@routine-leaky.test", RuntimeException("admin@routine-leaky.test"))
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val originalLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)
        try {
            assertThat(sender.sendDue()).isZero()
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }
        assertThat(rows(tenantId).single()["last_error"]).isEqualTo("IllegalStateException")
        val logged = appender.list.joinToString("\n") { event ->
            event.formattedMessage + generateSequence(event.throwableProxy) { it.cause }.joinToString { it.message.orEmpty() }
        }
        assertThat(logged).contains("IllegalStateException").doesNotContain("admin@routine-leaky.test")
    }
}
