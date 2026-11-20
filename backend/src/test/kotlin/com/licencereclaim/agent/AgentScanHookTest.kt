package com.licencereclaim.agent

import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class AgentScanHookTest : AgentTestBase() {
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var composer: BriefingComposer

    private fun scan(tenantId: java.util.UUID, client: com.licencereclaim.google.GoogleWorkspaceClient) =
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    private fun openProposals(tenantId: java.util.UUID) = proposals.open(tenantId, java.time.Instant.now(), FixtureDomain.TODAY)

    private fun facts(tenantId: java.util.UUID, job: com.licencereclaim.persistence.ScanJob) =
        composer.factsFor(tenants.find(tenantId)!!, job, sample = false)!!

    @Test
    fun `with the hygiene report unreadable a dormant admin still gets no release or suspension, on the Directory's own flag`() {
        seedPrices()
        val tenant = tenants.create("C-hook-adminflag", "hook-adminflag.test")
        scan(tenant.id, FixtureDomain.clientWith(admins = setOf("bs-dormant-0"), hygieneReadable = false))
        val seat = seatIdByEmailPrefix(tenant.id, "bs-dormant-0@")
        assertThat(openProposals(tenant.id).filter { it.subjectId == seat && it.kind != ProposalKind.REVIEW }).isEmpty()
        assertThat(openProposals(tenant.id).any { it.kind == ProposalKind.RELEASE_LICENCE }).describedAs("others still get one").isTrue()
    }

    @Autowired lateinit var calendar: com.licencereclaim.config.BusinessCalendar

    /**
     * Snoozes wake on the tenant's own date, the one the proposal rules judge by, not the business calendar's.
     * The tenant's zone is picked so that the two dates differ at this very moment: far ahead of UTC when the
     * calendar's day is still young, far behind it otherwise.
     */
    @Test
    fun `a snooze wakes on the tenant's local date, not the business calendar's`() {
        val (tenantId, _) = runFixtureScan("hook-snooze-zone")
        val utcHour = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).hour
        val zone = java.time.ZoneId.of(if (utcHour in 10..22) "Pacific/Kiritimati" else "Pacific/Pago_Pago")
        tenants.setTimeZone(tenantId, zone)
        val tenantToday = java.time.LocalDate.now(zone)
        val calendarToday = calendar.today()
        assertThat(tenantToday).describedAs("the zone is chosen so the dates differ now").isNotEqualTo(calendarToday)
        val finding = findings.open(tenantId).first { it.kind == FindingKind.DORMANT_SEAT }

        if (tenantToday.isAfter(calendarToday)) {
            // The tenant's day has come: the snooze set for it is over there, though not yet on the calendar.
            findings.setAdminState(tenantId, finding.id, AdminState.SNOOZED, tenantToday, null)
            scan(tenantId, FixtureDomain.client)
            assertThat(findings.find(tenantId, finding.id)!!.adminState).isEqualTo(AdminState.OPEN)
        } else {
            // The calendar's day has come, but not the tenant's: the snooze set for it still holds there.
            findings.setAdminState(tenantId, finding.id, AdminState.SNOOZED, calendarToday, null)
            scan(tenantId, FixtureDomain.client)
            assertThat(findings.find(tenantId, finding.id)!!.adminState).isEqualTo(AdminState.SNOOZED)
        }
    }

    @Test
    fun `the fixture domain yields its 60 dormant seats as findings and priced releases as proposals`() {
        val (tenantId, _) = runFixtureScan("hook")
        val open = findings.open(tenantId)
        assertThat(open.count { it.kind == FindingKind.DORMANT_SEAT }).isEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS - 5)
        assertThat(open.count { it.kind == FindingKind.SUSPENDED_STILL_LICENSED }).isEqualTo(5)
        assertThat(open.filter { it.kind in FindingKind.IDLE_KINDS }.sumOf { it.monthlyMinor ?: 0 }).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        assertThat(open.filter { it.kind == FindingKind.DORMANT_SEAT && it.monthlyMinor == null }).hasSize(FixtureDomain.EXPECTED_UNPRICED_DORMANT_SEATS)
        assertThat(open.map { it.kind }).doesNotContain(FindingKind.NEW_USER, FindingKind.USER_GONE)
        val props = proposals.open(tenantId, java.time.Instant.now(), FixtureDomain.TODAY)
        assertThat(props.count { it.kind == ProposalKind.RELEASE_LICENCE }).isEqualTo(58)
        assertThat(props.count { it.kind == ProposalKind.SUSPEND_USER }).isEqualTo(55)
        assertThat(props.filter { it.kind == ProposalKind.RELEASE_LICENCE }.sumOf { it.monthlyMinor ?: 0 }).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
    }

    @Test
    fun `a second scan resolves what is gone and reports the departed user`() {
        val (tenantId, _) = runFixtureScan("hook2")
        val seatId = seatIdByEmailPrefix(tenantId, "bs-dormant-0@")
        val before = findings.open(tenantId).single { it.subjectId == seatId && it.kind == FindingKind.DORMANT_SEAT }
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        val after = findings.find(tenantId, before.id)!!
        assertThat(after.resolvedAt).isNotNull()
        val gone = findings.open(tenantId).single { it.kind == FindingKind.USER_GONE }
        assertThat(gone.subjectId).isEqualTo(seatId)
        assertThat(gone.monthlyMinor).isEqualTo(1380L)
        assertThat(proposals.open(tenantId, java.time.Instant.now(), FixtureDomain.TODAY).none { it.subjectId == seatId && it.kind == ProposalKind.RELEASE_LICENCE }).isTrue()
        val skipped = jdbc.sql("select count(*) from agent_proposal where tenant_id = ? and subject_id = ? and state = 'SKIPPED_CHANGED'").params(tenantId, seatId).query(Int::class.java).single()
        assertThat(skipped).isGreaterThan(0)
        val review = openProposals(tenantId).single { it.kind == ProposalKind.REVIEW && it.subjectId == seatId }

        // The next scan finds the user still gone: the USER_GONE finding resolves, its review stays to its expiry.
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        assertThat(findings.find(tenantId, gone.id)!!.resolvedAt).isNotNull()
        assertThat(proposals.find(tenantId, review.id)!!.state).isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `a first scan claims no new admin role or forwarding, the next one claims only what it did not see before`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-new", "hook-new.test").id
        val first = scan(tenantId, FixtureDomain.clientWith(admins = setOf("bs-active-0"), forwarding = mapOf("bs-active-1" to "gmail.com")))
        val admin0 = seatIdByEmailPrefix(tenantId, "bs-active-0@")
        val firstRole = findings.open(tenantId).single { it.kind == FindingKind.ADMIN_ROLE }
        assertThat(firstRole.subjectId).isEqualTo(admin0)
        assertThat(firstRole.details["newSinceLastScan"]).isEqualTo(false)
        assertThat(findings.open(tenantId).single { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }.details["newSinceLastScan"]).isEqualTo(false)
        assertThat(openProposals(tenantId).filter { it.kind == ProposalKind.REVIEW && it.key.endsWith("|ADMIN_ROLE") }).isEmpty()
        assertThat(facts(tenantId, first).changes.newAdminRoles).isZero()
        assertThat(facts(tenantId, first).changes.newOutsideForwarding).isZero()

        val second = scan(tenantId, FixtureDomain.clientWith(
            admins = setOf("bs-active-0", "bs-active-2"),
            forwarding = mapOf("bs-active-1" to "gmail.com", "bs-active-3" to "outside.example"),
        ))
        val admin2 = seatIdByEmailPrefix(tenantId, "bs-active-2@")
        val reviews = openProposals(tenantId).filter { it.kind == ProposalKind.REVIEW && it.key.endsWith("|ADMIN_ROLE") }
        assertThat(reviews.map { it.subjectId }).containsExactly(admin2)
        assertThat(facts(tenantId, second).changes.newAdminRoles).isEqualTo(1)
        assertThat(facts(tenantId, second).changes.newOutsideForwarding).isEqualTo(1)
        assertThat(findings.open(tenantId).single { it.kind == FindingKind.ADMIN_ROLE && it.subjectId == admin0 }.details["newSinceLastScan"]).isEqualTo(false)

        // The admin checks it and marks it done. A scan that cannot read the hygiene report keeps the
        // finding open with its old flag: the role is not new, and the review is not raised again.
        assertThat(proposals.markDone(tenantId, reviews.single().id, java.time.Instant.now())).isTrue()
        val blind = scan(tenantId, FixtureDomain.clientWith(admins = setOf("bs-active-0", "bs-active-2"), hygieneReadable = false))
        val kept = findings.open(tenantId).single { it.kind == FindingKind.ADMIN_ROLE && it.subjectId == admin2 }
        assertThat(kept.details["newSinceLastScan"]).describedAs("kept open untouched").isEqualTo(true)
        assertThat(kept.lastScanJobId).isNotEqualTo(blind.id)
        assertThat(openProposals(tenantId).filter { it.kind == ProposalKind.REVIEW && it.key.endsWith("|ADMIN_ROLE") }).isEmpty()
        assertThat(facts(tenantId, blind).changes.newAdminRoles).isZero()
    }

    @Test
    fun `a scan that could not read the forwarding log keeps its findings and their reviews open`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-blind", "hook-blind.test").id
        scan(tenantId, FixtureDomain.clientWith(forwarding = mapOf("bs-active-1" to "gmail.com")))
        val forwarded = findings.open(tenantId).single { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }
        val review = openProposals(tenantId).single { it.kind == ProposalKind.REVIEW && it.key.endsWith("|MAIL_FORWARDED_OUTSIDE") }

        scan(tenantId, FixtureDomain.clientWith(forwardingReadable = false))
        assertThat(findings.find(tenantId, forwarded.id)!!.resolvedAt).describedAs("not seen is not gone").isNull()
        assertThat(proposals.find(tenantId, review.id)!!.state).isNotEqualTo(ProposalState.SKIPPED_CHANGED).isEqualTo(ProposalState.PROPOSED)

        // After a blind scan, the next readable one cannot call anything new: it had nothing to compare with.
        scan(tenantId, FixtureDomain.clientWith(forwarding = mapOf("bs-active-1" to "gmail.com", "bs-active-3" to "outside.example")))
        assertThat(findings.open(tenantId).filter { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }.map { it.details["newSinceLastScan"] }).containsOnly(false)

        // And a readable log without the forwarding does resolve it.
        scan(tenantId, FixtureDomain.client)
        assertThat(findings.find(tenantId, forwarded.id)!!.resolvedAt).isNotNull()
    }

    @Test
    fun `a degraded verdict leaves the finding open`() {
        val (tenantId, firstJobId) = runFixtureScan("hook3")
        val openBefore = findings.open(tenantId).filter { it.kind == FindingKind.DORMANT_SEAT }.map { it.id }.toSet()
        val partial = FixtureDomain.clientWithPartialDates(FixtureDomain.sampleDates.toSet())
        val second = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, partial, FixtureDomain.TODAY)
        assertThat(second.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        assertThat(results.verdicts(tenantId, second.id).count { it.confidence == Confidence.DEGRADED }).isGreaterThan(0)
        val after = findings.open(tenantId).filter { it.kind == FindingKind.DORMANT_SEAT }
        assertThat(after.map { it.id }.toSet()).isEqualTo(openBefore)
        assertThat(after.map { it.lastScanJobId }.toSet()).containsExactly(firstJobId)
    }

    @Test
    fun `seats that have no savings line are priced, never-used licences carry their list price`() {
        val (tenantId, firstJobId) = runFixtureScan("hook5")
        // The three ent-new seats are ACTIVE with no activity; once their licences are 30 days old they are never-used.
        jobs.backdateStartedAt(firstJobId, java.time.Instant.now().minus(java.time.Duration.ofDays(31)))
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val neverUsed = findings.open(tenantId).filter { it.kind == FindingKind.NEVER_USED_LICENCE }
        assertThat(neverUsed).hasSize(3)
        assertThat(neverUsed).allSatisfy {
            assertThat(it.monthlyMinor).isEqualTo(2530L)
            assertThat(it.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        }
    }

    @Test
    fun `a failed scan leaves findings untouched`() {
        val (tenantId, _) = runFixtureScan("hook4")
        val before = findings.open(tenantId).map { it.id to it.lastScanJobId }
        val empty = FakeGoogleWorkspaceClient(users = emptyList(), licences = emptyList(), usageByDate = emptyMap())
        runCatching { orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, empty, FixtureDomain.TODAY) }
        assertThat(findings.open(tenantId).map { it.id to it.lastScanJobId }).isEqualTo(before)
    }

    // ---- Ruling 570: the marker that the hook reconciled a scan ----

    @Autowired lateinit var hook: AgentScanHook
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var actionRepo: com.licencereclaim.persistence.ActionRepository
    @Autowired lateinit var contexts: ProposalContexts
    @Autowired lateinit var runner: ActionRunner
    @Autowired lateinit var figures: OpenProposalFigures

    @Test
    fun `a reconciled scan carries the hook's marker, set after the scan finished (ruling 570)`() {
        val (tenantId, jobId) = runFixtureScan("hook-marker")
        val job = jobs.find(tenantId, jobId)!!
        assertThat(job.finishedAt).isNotNull()
        assertThat(job.agentReconciledAt).describedAs("the hook's marker").isNotNull().isAfterOrEqualTo(job.finishedAt)
    }

    @Test
    fun `a hook that fails leaves the scan without its marker, and one that succeeds on it sets it (ruling 570)`() {
        val (tenantId, jobId) = runFixtureScan("hook-marker-fail")
        jdbc.sql("update scan_job set agent_reconciled_at = null where id = ?").param(jobId).update()
        val job = jobs.find(tenantId, jobId)!!
        val broken = object : FindingRepository(jdbc, objectMapper) {
            override fun reconcile(tenantId: java.util.UUID, jobId: java.util.UUID, now: java.time.Instant, candidates: List<FindingCandidate>, keepOpenKeys: Set<String>) =
                throw IllegalStateException("reconcile failed")
        }
        val failing = AgentScanHook(agentProps, tenants, jobs, loader, broken, proposals, actionRepo, contexts, runner, figures)
        assertThat(failing.afterScan(tenantId, job)).describedAs("a failure is swallowed").isNull()
        assertThat(jobs.find(tenantId, jobId)!!.agentReconciledAt).describedAs("no marker after a failed hook").isNull()

        assertThat(hook.afterScan(tenantId, job)).isNotNull()
        assertThat(jobs.find(tenantId, jobId)!!.agentReconciledAt).describedAs("set once the hook reconciles").isNotNull()
    }

    @Autowired lateinit var txManager: org.springframework.transaction.PlatformTransactionManager

    @Test
    fun `the marker rolls back with the reconcile when the transaction fails after it is written (ruling 570)`() {
        val (tenantId, jobId) = runFixtureScan("hook-marker-rollback")
        jdbc.sql("update scan_job set agent_reconciled_at = null where id = ?").param(jobId).update()
        val job = jobs.find(tenantId, jobId)!!
        // A finding the reconcile would resolve (its key is not produced by the fixture): it stays open if the reconcile rolls back.
        findings.reconcile(
            tenantId, jobId, java.time.Instant.now(),
            listOf(FindingCandidate(FindingKind.NEVER_USED_LICENCE, SubjectType.SEAT, anySeatId(tenantId), "rollback-sku", null, null, null, Confidence.HIGH)),
            findings.open(tenantId).map { it.key }.toSet(),
        )
        val before = findings.open(tenantId).map { it.id }.toSet()
        val tx = org.springframework.transaction.support.TransactionTemplate(txManager)
        // Not a Spring proxy, so the lock's transaction is opened here as `@Transactional` opens it; the marker is written, then
        // the transaction fails before it commits.
        val failingAfterMarker = object : com.licencereclaim.persistence.ScanJobRepository(jdbc) {
            override fun <T> inTenantLock(tenantId: java.util.UUID, block: () -> T): T {
                @Suppress("UNCHECKED_CAST")
                return tx.execute { super.inTenantLock(tenantId, block) } as T
            }
            override fun markAgentReconciled(tenantId: java.util.UUID, jobId: java.util.UUID) {
                super.markAgentReconciled(tenantId, jobId)
                assertThat(jdbc.sql("select agent_reconciled_at is not null from scan_job where id = ?").param(jobId).query(Boolean::class.java).single())
                    .describedAs("written inside the transaction").isTrue()
                throw IllegalStateException("after the marker")
            }
        }
        val failing = AgentScanHook(agentProps, tenants, failingAfterMarker, loader, findings, proposals, actionRepo, contexts, runner, figures)
        assertThat(failing.afterScan(tenantId, job)).isNull()
        assertThat(jobs.find(tenantId, jobId)!!.agentReconciledAt).describedAs("the marker rolled back").isNull()
        assertThat(findings.open(tenantId).map { it.id }.toSet()).describedAs("and the reconcile with it").isEqualTo(before)
    }

    // ---- Super admin continuity, through a real scan and the stored columns ----

    /** The fixture with every flag known: [supers] (seat id prefixes) are super admins, one of them last seen [lastSeen] ago. */
    private fun withSupers(vararg supers: String, lastSeen: java.time.Duration? = null, hygieneReadable: Boolean = true): com.licencereclaim.google.GoogleWorkspaceClient =
        object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.clientWith(hygieneReadable = hygieneReadable) {
            override fun listUsers() = FixtureDomain.client.listUsers().map { u ->
                val isSuper = supers.any { u.primaryEmail.startsWith("$it@") }
                u.copy(isSuperAdmin = isSuper, lastLoginTime = if (isSuper) lastSeen?.let { java.time.Instant.now().minus(it) } else u.lastLoginTime)
            }
        }

    private fun open(tenantId: java.util.UUID, kind: FindingKind) = findings.open(tenantId).filter { it.kind == kind }
    private fun reviews(tenantId: java.util.UUID, about: FindingKind) = openProposals(tenantId).filter { it.kind == ProposalKind.REVIEW && about.name in it.key }

    @Test
    fun `a sole super admin and a stale sign-in reach findings and reviews, and go when the facts change`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-super", "hook-super.test").id
        scan(tenantId, withSupers("bs-active-0", lastSeen = java.time.Duration.ofDays(120).plusHours(1)))

        val seat = seatIdByEmailPrefix(tenantId, "bs-active-0@")
        assertThat(open(tenantId, FindingKind.SOLE_SUPER_ADMIN).single().subjectId).isNull()
        assertThat(reviews(tenantId, FindingKind.SOLE_SUPER_ADMIN).single().reviewUrl).isEqualTo(ProposalRules.CONSOLE_ROLES)
        val quiet = open(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN).single()
        assertThat(quiet.subjectId).isEqualTo(seat)
        val on = java.time.Instant.now().minus(java.time.Duration.ofDays(120).plusHours(1)).atZone(tenants.find(tenantId)!!.timeZone).toLocalDate()
        assertThat(quiet.details["lastSignInOn"]).isEqualTo(on.toString())
        val review = reviews(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN).single()
        assertThat(review.subjectId).isEqualTo(seat)
        assertThat(review.explanation).contains("has not signed in since ${on.format(com.licencereclaim.savings.SavingsLabels.longDate)}.")

        // A blind scan neither finds nor resolves them, and the review stays.
        scan(tenantId, withSupers("bs-active-0", "bs-active-1", hygieneReadable = false))
        assertThat(open(tenantId, FindingKind.SOLE_SUPER_ADMIN)).hasSize(1)
        assertThat(open(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)).hasSize(1)
        assertThat(reviews(tenantId, FindingKind.SOLE_SUPER_ADMIN)).hasSize(1)

        // A second super admin, and a recent sign-in: both resolve on the next scan that can see, and their reviews go.
        scan(tenantId, withSupers("bs-active-0", "bs-active-1", lastSeen = java.time.Duration.ofDays(1)))
        assertThat(open(tenantId, FindingKind.SOLE_SUPER_ADMIN)).isEmpty()
        assertThat(open(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)).isEmpty()
        assertThat(reviews(tenantId, FindingKind.SOLE_SUPER_ADMIN)).isEmpty()
        assertThat(reviews(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)).isEmpty()
    }

    @Test
    fun `a review marked done stays done while its finding stays open, and a new finding after a resolved one raises it again`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-super-once", "hook-super-once.test").id
        val quiet = java.time.Duration.ofDays(120).plusHours(1)
        scan(tenantId, withSupers("bs-active-0", lastSeen = quiet))
        for (about in listOf(FindingKind.SOLE_SUPER_ADMIN, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)) {
            assertThat(proposals.markDone(tenantId, reviews(tenantId, about).single().id, java.time.Instant.now())).isTrue()
        }

        scan(tenantId, withSupers("bs-active-0", lastSeen = quiet))
        assertThat(open(tenantId, FindingKind.SOLE_SUPER_ADMIN)).hasSize(1)
        assertThat(open(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)).hasSize(1)
        assertThat(reviews(tenantId, FindingKind.SOLE_SUPER_ADMIN)).describedAs("the same finding, done").isEmpty()
        assertThat(reviews(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)).describedAs("the same finding, done").isEmpty()

        // Fixed, then the same again: a new finding, which may ask again.
        scan(tenantId, withSupers("bs-active-0", "bs-active-1", lastSeen = java.time.Duration.ofDays(1)))
        assertThat(open(tenantId, FindingKind.SOLE_SUPER_ADMIN)).isEmpty()
        scan(tenantId, withSupers("bs-active-0", lastSeen = quiet))
        assertThat(reviews(tenantId, FindingKind.SOLE_SUPER_ADMIN)).hasSize(1)
        assertThat(reviews(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)).hasSize(1)
    }

    /** The fixture's directory with [edit] applied to each user. */
    private fun directory(edit: (com.licencereclaim.google.GoogleUser) -> com.licencereclaim.google.GoogleUser): com.licencereclaim.google.GoogleWorkspaceClient =
        object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.clientWith() {
            override fun listUsers() = FixtureDomain.client.listUsers().map(edit)
        }

    @Test
    fun `an unknown flag on an active seat keeps the sole super admin finding open, until two known ones settle it`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-super-flag", "hook-super-flag.test").id
        scan(tenantId, withSupers("bs-active-0"))
        val sole = open(tenantId, FindingKind.SOLE_SUPER_ADMIN).single()
        val review = reviews(tenantId, FindingKind.SOLE_SUPER_ADMIN).single()

        // Every flag unknown: not seen is not gone.
        scan(tenantId, directory { it.copy(isSuperAdmin = null) })
        assertThat(open(tenantId, FindingKind.SOLE_SUPER_ADMIN).single().id).isEqualTo(sole.id)
        assertThat(reviews(tenantId, FindingKind.SOLE_SUPER_ADMIN).single().id).isEqualTo(review.id)

        // One known super admin and one unknown flag: still unknown, and still open.
        scan(tenantId, directory { it.copy(isSuperAdmin = if (it.primaryEmail.startsWith("bs-active-0@")) true else if (it.primaryEmail.startsWith("bs-active-1@")) null else false) })
        assertThat(open(tenantId, FindingKind.SOLE_SUPER_ADMIN).single().id).isEqualTo(sole.id)

        // Two known ones: whatever the unknown flag is, the domain has more than one, so this is seen and gone.
        scan(tenantId, directory { it.copy(isSuperAdmin = if (it.primaryEmail.startsWith("bs-active-0@") || it.primaryEmail.startsWith("bs-active-1@")) true else if (it.primaryEmail.startsWith("bs-active-2@")) null else false) })
        assertThat(open(tenantId, FindingKind.SOLE_SUPER_ADMIN)).isEmpty()
    }

    @Test
    fun `an unknown sign-in keeps only that seat's finding open, and a known one still resolves its own`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-super-date", "hook-super-date.test").id
        val long = java.time.Instant.now().minus(java.time.Duration.ofDays(120).plusHours(1))
        val zero = "bs-active-0@"
        val one = "bs-active-1@"
        fun supers(a: java.time.Instant?, b: java.time.Instant?, aFlag: Boolean? = true) = directory { u ->
            when {
                u.primaryEmail.startsWith(zero) -> u.copy(isSuperAdmin = aFlag, lastLoginTime = a)
                u.primaryEmail.startsWith(one) -> u.copy(isSuperAdmin = true, lastLoginTime = b)
                else -> u.copy(isSuperAdmin = false)
            }
        }
        scan(tenantId, supers(long, long))
        val quiet = open(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN).associateBy { it.subjectId }
        assertThat(quiet).hasSize(2)
        val first = seatIdByEmailPrefix(tenantId, zero)

        // Google gives no date for the first and a recent one for the second.
        scan(tenantId, supers(null, java.time.Instant.now()))
        assertThat(open(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN).single().id).isEqualTo(quiet[first]!!.id)

        // A flag gone unknown is the same gap for that seat.
        scan(tenantId, supers(java.time.Instant.now(), java.time.Instant.now(), aFlag = null))
        assertThat(open(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN).single().id).isEqualTo(quiet[first]!!.id)

        // Seen recent: gone.
        scan(tenantId, supers(java.time.Instant.now(), java.time.Instant.now()))
        assertThat(open(tenantId, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)).isEmpty()
    }

    @Test
    fun `the sign-in is stored only for a super admin, and a domain whose flags are unknown gets no claim`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-super-store", "hook-super-store.test").id
        val job = scan(tenantId, withSupers("bs-active-0", lastSeen = java.time.Duration.ofDays(120).plusHours(1)))
        val stored = jdbc.sql("select count(*) filter (where super_admin) supers, count(*) filter (where last_sign_in_at is not null) signed_in from seat_hygiene where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, job.id).query().singleRow()
        assertThat(stored["supers"]).isEqualTo(1L)
        assertThat(stored["signed_in"]).isEqualTo(1L)

        val silent = tenants.create("C-hook-super-silent", "hook-super-silent.test").id
        scan(silent, FixtureDomain.clientWith())
        assertThat(open(silent, FindingKind.SOLE_SUPER_ADMIN)).isEmpty()
        assertThat(open(silent, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)).isEmpty()
    }

    @Test
    fun `an add-on finding of a product the next scan could not read stays open, and one read again without it resolves`() {
        seedPrices()
        val tenant = tenants.create("C-hook-addon", "hook-addon.test")
        val holder = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-dormant-0@") }
        val full = ActivitySignalMapper().parameterNames()
        fun scan(assignments: List<LicenceAssignment>, unread: Set<String> = emptySet()) = orchestrator.runNow(
            tenant.id, FixtureDomain.THRESHOLD_DAYS,
            FakeGoogleWorkspaceClient(
                FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
                usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
                addOns = AddOnListing(assignments, AddOnProducts.IDS.associateWith { if (it in unread) AddOnRead.UNREAD else AddOnRead.READ }),
            ),
            FixtureDomain.TODAY,
        )
        val appSheet = LicenceAssignment(holder.primaryEmail, "101038", "1010380002", "AppSheet Enterprise Standard")
        scan(listOf(appSheet))
        val key = "ADDON_ON_IDLE_SEAT|${ReclamationCalculator.seatIdFor(tenant.id, holder.id)}|1010380002"
        assertThat(findings.open(tenant.id).map { it.key }).contains(key)

        scan(emptyList(), unread = setOf("101038"))
        assertThat(findings.open(tenant.id).map { it.key }).describedAs("not seen is not gone").contains(key)

        scan(emptyList())
        assertThat(findings.open(tenant.id).map { it.key }).doesNotContain(key)
    }

    @Test
    fun `an open mail DNS review is reworded on every scan from what that scan saw, and never states an old fact as current`() {
        val domain = "hook-dns.test"
        var spf: com.licencereclaim.dns.DnsAnswer = com.licencereclaim.dns.DnsAnswer.None("NOERROR")
        var dmarc: com.licencereclaim.dns.DnsAnswer = com.licencereclaim.dns.DnsAnswer.None("NXDOMAIN")
        var mx: com.licencereclaim.dns.DnsAnswer = com.licencereclaim.dns.DnsAnswer.Records("NOERROR", listOf("1 smtp.google.com."))
        com.licencereclaim.dns.OfflineDnsResolverConfig.answersFor[domain] = { name, type ->
            when {
                name == domain && type == com.licencereclaim.dns.DnsType.MX -> mx
                name == domain -> spf
                name == "_dmarc.$domain" -> dmarc
                else -> com.licencereclaim.dns.DnsAnswer.None("NXDOMAIN")
            }
        }
        try {
            seedPrices()
            val tenant = tenants.create("C-hook-dns", domain)
            fun review() = reviews(tenant.id, FindingKind.MAIL_DNS_GAP).single()
            val closing = "These are public DNS records, set where your domain's DNS is hosted, not in the Admin console."
            scan(tenant.id, FixtureDomain.client)
            val first = review()
            val firstOn = findings.open(tenant.id).single { it.kind == FindingKind.MAIL_DNS_GAP }.lastSeenAt.atZone(tenants.find(tenant.id)!!.timeZone).toLocalDate()
            assertThat(first.explanation).startsWith("$domain publishes no SPF record").contains("$domain publishes no DMARC policy.")
            assertThat(first.reviewUrl).isEqualTo(ProposalRules.HELP_SPF)

            // SPF fixed, DMARC still missing: the same review, its words and link now the one gap left.
            spf = com.licencereclaim.dns.DnsAnswer.Records("NOERROR", listOf("v=spf1 include:_spf.google.com ~all"))
            scan(tenant.id, FixtureDomain.client)
            val second = review()
            assertThat(second.id).isEqualTo(first.id)
            assertThat(second.explanation).isEqualTo("$domain publishes no DMARC policy. $closing")
            assertThat(second.reviewUrl).isEqualTo(ProposalRules.HELP_DMARC)

            // Nothing answers: the finding stays open (ruling 419) and the review says the gap could not be looked up.
            mx = com.licencereclaim.dns.DnsAnswer.Unknown("TIMEOUT")
            spf = com.licencereclaim.dns.DnsAnswer.Unknown("TIMEOUT")
            dmarc = com.licencereclaim.dns.DnsAnswer.Unknown("TIMEOUT")
            scan(tenant.id, FixtureDomain.client)
            val third = review()
            val thirdOn = java.time.LocalDate.now(tenants.find(tenant.id)!!.timeZone)
            assertThat(third.id).isEqualTo(first.id)
            assertThat(third.explanation).isEqualTo(
                "$domain's DMARC policy could not be looked up on the scan of ${thirdOn.format(com.licencereclaim.savings.SavingsLabels.longDate)}; " +
                    "it was last seen missing on ${firstOn.format(com.licencereclaim.savings.SavingsLabels.longDate)}. $closing",
            )
            assertThat(open(tenant.id, FindingKind.MAIL_DNS_GAP)).describedAs("unknown is never fixed").hasSize(1)
        } finally {
            com.licencereclaim.dns.OfflineDnsResolverConfig.answersFor.remove(domain)
        }
    }

    @Autowired lateinit var prices: com.licencereclaim.persistence.SkuPriceRepository

    @Test
    fun `an Archived User review is raised once per suspended seat, takes the admin's price on the next scan, and is not raised again once declined`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-archive", "hook-archive.test").id
        scan(tenantId, FixtureDomain.client)
        val first = reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED)
        assertThat(first).hasSize(5)
        assertThat(first).allSatisfy { assertThat(it.explanation).contains("Google publishes no Archived User price.") }

        prices.upsertOverride(tenantId, "1010340005", com.licencereclaim.money.Money(400, com.licencereclaim.money.Currency.EUR), "test")
        scan(tenantId, FixtureDomain.client)
        val second = reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED)
        assertThat(second.map { it.id }).containsExactlyInAnyOrderElementsOf(first.map { it.id })
        assertThat(second).allSatisfy { assertThat(it.explanation).contains("With the price you entered, that is 4.00 EUR a month instead of 13.80 EUR (list price).") }

        val declined = second.first()
        jdbc.sql("update agent_proposal set state = 'DECLINED', decided_at = now() - interval '100 days' where id = ?").param(declined.id).update()
        scan(tenantId, FixtureDomain.client)
        assertThat(reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED).map { it.id }).doesNotContain(declined.id).hasSize(4)
    }

    /** The fixture domain, with an add-on listing: [assignments] on it, [unread] products not read. */
    private fun addOnClient(assignments: List<LicenceAssignment>, unread: Set<String> = emptySet()) = FakeGoogleWorkspaceClient(
        FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
        usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, ActivitySignalMapper().parameterNames()).rows },
        addOns = AddOnListing(assignments, AddOnProducts.IDS.associateWith { if (it in unread) AddOnRead.UNREAD else AddOnRead.READ }),
    )

    @Test
    fun `an Archived User holder gets no review and loses an open one, the others count it, and an unread product claims nothing`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-archive-holder", "hook-archive-holder.test").id
        val holder = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-suspended-0@") }
        val holderSeat = ReclamationCalculator.seatIdFor(tenantId, holder.id)
        val archived = LicenceAssignment(holder.primaryEmail, AddOnProducts.ARCHIVED_USER, "1010340005", "Google Workspace Business Starter - Archived User")
        val buy = "You may need to buy an Archived User subscription first; the Admin console offers it when you archive."

        scan(tenantId, addOnClient(emptyList()))
        val first = reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED)
        assertThat(first).hasSize(5).allSatisfy { assertThat(it.explanation).contains(buy) }
        val holderReview = first.single { it.subjectId == holderSeat }

        // The seat now holds an Archived User licence: its open review is withdrawn, and the others say one account is on one.
        scan(tenantId, addOnClient(listOf(archived)))
        assertThat(proposals.find(tenantId, holderReview.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        val second = reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED)
        assertThat(second.map { it.subjectId }).hasSize(4).doesNotContain(holderSeat)
        assertThat(second).allSatisfy {
            assertThat(it.explanation).contains("Your domain already has 1 account on Archived User licences; check that one is free before archiving.")
        }

        // Archived User not read: no count is claimed, and the withdrawn review is not raised again on the same finding.
        scan(tenantId, addOnClient(emptyList(), unread = setOf(AddOnProducts.ARCHIVED_USER)))
        val third = reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED)
        assertThat(third.map { it.id }).containsExactlyInAnyOrderElementsOf(second.map { it.id })
        assertThat(third).allSatisfy { assertThat(it.explanation).contains(buy).doesNotContain("already has") }
    }

    @Autowired lateinit var loader: FindingInputsLoader

    @Test
    fun `an admin log the reader cannot map leaves the briefing without its part and the agent hook running`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-log-broken", "hook-log-broken.test").id
        val client = object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun getAdminLogEvents(since: Map<com.licencereclaim.google.AdminLogGroup, java.time.Instant>) =
                com.licencereclaim.google.AdminLogListing.allRead(emptyList())
        }
        val job = scan(tenantId, client)
        val raised = findings.open(tenantId).count { it.lastScanJobId == job.id }
        // Forced failure: a stored row the reader cannot map (details must be an object), inside every later view.
        val at = java.time.Instant.now().minus(java.time.Duration.ofDays(3))
        jdbc.sql(
            """insert into admin_log_event (tenant_id, event_key, event_name, event_group, occurred_at, actor_kind, target_kind, details, first_scan_job_id, first_seen_at)
               values (?, 'broken', 'DELETE_USER', 'ACCOUNTS', ?, 'SYSTEM', 'UNMATCHED', '[1]'::jsonb, ?, ?)""",
        ).params(tenantId, java.sql.Timestamp.from(at), job.id, java.sql.Timestamp.from(at)).update()

        val tenant = tenants.find(tenantId)!!
        assertThat(facts(tenantId, job).adminLog).describedAs("the briefing goes out without its admin-log part").isEqualTo(BriefingAdminLog.NONE)
        val inputs = loader.load(tenant, job)
        assertThat(inputs.adminGrantedOn).isEmpty()
        assertThat(inputs.deletedOn).isEmpty()

        // A rescan with the row in its view still reconciles the findings.
        val again = scan(tenantId, client)
        assertThat(jobs.find(tenantId, again.id)!!.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        assertThat(findings.open(tenantId).count { it.lastScanJobId == again.id }).isEqualTo(raised).isPositive()
    }

    @Test
    fun `an open Archived User review is withdrawn when its seat becomes an admin or the connected admin`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-archive-admin", "hook-archive-admin.test").id
        scan(tenantId, FixtureDomain.client)
        val first = reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED)
        val madeAdmin = first.single { it.subjectId == seatIdByEmailPrefix(tenantId, "bs-suspended-0@") }
        val connected = first.single { it.subjectId == seatIdByEmailPrefix(tenantId, "bs-suspended-1@") }
        val connectedEmail = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-suspended-1@") }.primaryEmail
        jdbc.sql(
            """insert into oauth_credential (tenant_id, admin_email, refresh_token_encrypted, granted_scopes)
               values (?, ?, ?, ARRAY['scope']::text[])""",
        ).params(tenantId, connectedEmail.uppercase(), ByteArray(16)).update()

        // Its words would otherwise go on suggesting to archive an admin's account (the rules no longer raise or rewrite it).
        scan(tenantId, object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
            override fun listUsers() = FixtureDomain.client.listUsers().map { u -> if (u.primaryEmail.startsWith("bs-suspended-0@")) u.copy(isAdmin = true) else u }
        })
        assertThat(proposals.find(tenantId, madeAdmin.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(proposals.find(tenantId, connected.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED).map { it.id })
            .describedAs("the other three stay open").hasSize(3).doesNotContain(madeAdmin.id, connected.id)
    }

    @Test
    fun `an Archived User review is raised again on a new finding of the seat, and a decided one keeps its words`() {
        seedPrices()
        val tenantId = tenants.create("C-hook-archive-again", "hook-archive-again.test").id
        scan(tenantId, FixtureDomain.client)
        val seat = seatIdByEmailPrefix(tenantId, "bs-suspended-0@")
        val first = reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED)
        val declined = first.single { it.subjectId == seat }
        val done = first.first { it.subjectId != seat }
        jdbc.sql("update agent_proposal set state = 'DECLINED', decided_at = now() - interval '100 days' where id = ?").param(declined.id).update()
        jdbc.sql("update agent_proposal set state = 'EXECUTED', decided_at = now() where id = ?").param(done.id).update()
        val oldFinding = findings.open(tenantId).single { it.subjectId == seat && it.kind == FindingKind.SUSPENDED_STILL_LICENSED }

        // The account leaves the directory (the finding resolves), then is back and suspended: a new finding, a new review.
        prices.upsertOverride(tenantId, "1010340005", com.licencereclaim.money.Money(400, com.licencereclaim.money.Currency.EUR), "test")
        scan(tenantId, FixtureDomain.clientWithout("bs-suspended-0"))
        assertThat(findings.find(tenantId, oldFinding.id)!!.resolvedAt).isNotNull()
        assertThat(reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED).map { it.subjectId }).doesNotContain(seat)
        scan(tenantId, FixtureDomain.client)
        val newFinding = findings.open(tenantId).single { it.subjectId == seat && it.kind == FindingKind.SUSPENDED_STILL_LICENSED }
        assertThat(newFinding.id).isNotEqualTo(oldFinding.id)
        val again = reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED).single { it.subjectId == seat }
        assertThat(again.id).isNotEqualTo(declined.id)
        assertThat(again.findingIds).containsExactly(newFinding.id)
        assertThat(again.explanation).contains("With the price you entered, that is 4.00 EUR a month instead of 13.80 EUR (list price).")

        // Only PROPOSED rows are rewritten: a declined or done review keeps the words it was decided on.
        assertThat(proposals.find(tenantId, declined.id)!!.explanation).isEqualTo(declined.explanation).contains("Google publishes no Archived User price.")
        assertThat(proposals.find(tenantId, done.id)!!.explanation).isEqualTo(done.explanation)
        assertThat(reviews(tenantId, FindingKind.SUSPENDED_STILL_LICENSED).map { it.id }).doesNotContain(done.id)
    }
}
