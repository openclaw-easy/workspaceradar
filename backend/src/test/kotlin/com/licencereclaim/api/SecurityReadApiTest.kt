package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.ask.AskQuestion
import com.licencereclaim.ask.AskService
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.OrgUnitListing
import com.licencereclaim.google.PolicyListing
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.PolicyTypeRead
import com.licencereclaim.google.RoleListing
import com.licencereclaim.google.SettingPolicy
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.math.BigDecimal
import java.util.UUID

/**
 * Settings audit spec §1.5, §1.7, §2, through the real scan, hook, controllers and Ask: the settings findings raised, kept by a
 * scan that could not read them and resolved by one that read them fine; Security's states with the spec's sentences; the roles
 * on Security and in `WHO_ADMINS`. The same context as [SecurityReadGrantApiTest]: the preview list turns the reads on for
 * `C-sec-preview` only.
 */
@AutoConfigureMockMvc
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.actions-enabled=true", "agent.suspensions-enabled=true", "agent.from=radar@app.test",
        "agent.app-base-url=https://app.test", "agent.link-key=${com.licencereclaim.agent.AGENT_TEST_KEY}", "agent.name=Radar",
        "licencereclaim.security-reads.preview-customer-ids=C-sec-preview, C-sec-other-preview",
    ],
)
@org.springframework.context.annotation.Import(com.licencereclaim.agent.RecordingMailConfig::class)
class SecurityReadApiTest : PostgresTestBase() {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var orchestrator: ScanOrchestrator
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var ask: AskService
    @Autowired lateinit var jdbc: JdbcClient

    private val allScopes = OAuthScopes.SENSITIVE + OAuthScopes.SECURITY_READ

    private fun tenant(customerId: String = "C-sec-preview", scopes: List<String> = allScopes): UUID {
        val t = tenants.create(customerId, "${UUID.randomUUID()}.test")
        credentials.save(t.id, "admin@$customerId.test", "refresh", scopes)
        return t.id
    }

    private fun scan(t: UUID, client: GoogleWorkspaceClient = FixtureDomain.clientWithSecurityReads()): UUID =
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY).id

    private fun get(t: UUID?, path: String): org.springframework.test.web.servlet.ResultActionsDsl =
        mockMvc.get(path) { if (t != null) signedIn(t) }

    private fun json(t: UUID, path: String): JsonNode =
        objectMapper.readTree(get(t, path).andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private fun settingKinds(t: UUID) = findings.open(t).filter { it.kind in FindingKind.SETTINGS_KINDS }

    /** The fixture with forwarding limited, Drive closed and Marketplace on a list at the root: nothing risky; no group role. */
    private val fineClient = FixtureDomain.clientWithSecurityReads(
        policies = listOf(
            SettingPolicy("policies/f1", PolicySettings.AUTO_FORWARDING, "ADMIN", "root", null, null, BigDecimal("101"), mapOf("enable_auto_forwarding" to false)),
            SettingPolicy("policies/t1", PolicySettings.TWO_SV_ENFORCEMENT, "ADMIN", "root", null, null, BigDecimal("101"), mapOf("enforced_from" to "2026-01-01T00:00:00Z")),
            SettingPolicy("policies/d1", PolicySettings.DRIVE_SHARING, "ADMIN", "root", null, null, BigDecimal("101"), mapOf("external_sharing_mode" to "DISALLOWED")),
            SettingPolicy("policies/m1", PolicySettings.MARKETPLACE_ACCESS, "ADMIN", "root", null, null, BigDecimal("101"), mapOf("access_level" to "ALLOW_LISTED_APPS")),
        ),
        roles = RoleListing(true, FixtureDomain.securityRoles.roles, FixtureDomain.securityRoles.assignments.filter { it.assigneeType != "GROUP" }),
    )

    @Test
    fun `settings findings are raised with their reviews, kept by a scan that could not read them, and resolved by one that read them`() {
        val t = tenant()
        val first = scan(t)
        val raised = settingKinds(t)
        assertThat(raised.map { it.kind }).containsExactlyInAnyOrder(
            FindingKind.SETTING_FORWARDING_OUTSIDE, FindingKind.SETTING_DRIVE_PUBLIC_LINKS, FindingKind.SETTING_MARKETPLACE_ANY_APP, FindingKind.ADMIN_ROLE_VIA_GROUP,
        )
        assertThat(raised).allSatisfy { assertThat(it.monthlyMinor).isNull() }
        val reviews = proposals.open(t, java.time.Instant.now(), java.time.LocalDate.now()).filter { p -> p.findingIds.any { id -> id in raised.map { it.id } } }
        assertThat(reviews).hasSize(4).allSatisfy {
            assertThat(it.kind).isEqualTo(ProposalKind.REVIEW)
            assertThat(it.monthlyMinor).isNull()
            assertThat(it.reviewUrl).isIn("https://admin.google.com/", "https://admin.google.com/ac/roles")
        }
        assertThat(reviews.single { it.findingIds.single() == raised.single { f -> f.kind == FindingKind.SETTING_FORWARDING_OUTSIDE }.id }.explanation)
            .startsWith("People in the top-level organisational unit can forward their mail automatically")

        // A scan that read neither the settings nor the roles: not seen is not gone, and nothing is raised again.
        val blind = FixtureDomain.clientWithSecurityReads(policies = null, roles = RoleListing.unavailable("TRANSIENT_ERROR"))
        scan(t, blind)
        assertThat(settingKinds(t).map { it.id }).containsExactlyInAnyOrderElementsOf(raised.map { it.id })
        assertThat(settingKinds(t)).allSatisfy { assertThat(it.lastScanJobId).isEqualTo(first) }
        assertThat(proposals.open(t, java.time.Instant.now(), java.time.LocalDate.now()).count { it.kind == ProposalKind.REVIEW && it.findingIds.any { id -> id in raised.map { f -> f.id } } }).isEqualTo(4)

        scan(t, fineClient)
        assertThat(settingKinds(t)).isEmpty()
        val after = reviews.map { proposals.find(t, it.id)!!.state }
        assertThat(after).containsOnly(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `Security's settings table, the roles list, the hygiene role names and Ask's group note come from the same scan`() {
        val t = tenant()
        val job = scan(t, FixtureDomain.clientWithSecurityReads(forwarding = mapOf(FixtureDomain.securityRoles.assignments.first().assignedTo to "outside.example")))
        val dto = json(t, "/api/v1/security/settings?jobId=$job")
        assertThat(dto["state"].asText()).isEqualTo("READ")
        assertThat(dto["message"].isNull).isTrue()
        assertThat(dto["grantUrl"].isNull).isTrue()
        assertThat(dto["missingScopes"]).isEmpty()
        val checks = dto["checks"].associateBy { it["id"].asText() }
        assertThat(checks.keys).containsExactly("TWO_SV", "AUTO_FORWARDING", "MAIL_APPS", "THIRD_PARTY_APPS", "DRIVE_SHARING", "MARKETPLACE")
        val forwarding = checks.getValue("AUTO_FORWARDING")
        assertThat(forwarding["name"].asText()).isEqualTo("Automatic forwarding")
        assertThat(forwarding["consoleUrl"].asText()).isEqualTo("https://admin.google.com/")
        assertThat(forwarding["rows"].map { it["path"].asText() to it["verdict"].asText() }).containsExactly("/" to "RISKY")
        assertThat(forwarding["rows"][0]["activeUsers"].asInt()).isGreaterThan(0)
        assertThat(forwarding["emptyUnits"].asInt()).describedAs("/Sales holds nobody").isEqualTo(1)
        val review = proposals.open(t, java.time.Instant.now(), java.time.LocalDate.now()).single { it.about() == FindingKind.SETTING_FORWARDING_OUTSIDE }
        assertThat(forwarding["proposalId"].asText()).isEqualTo(review.id.toString())
        assertThat(checks.getValue("THIRD_PARTY_APPS")["rows"][0]["verdict"].asText()).describedAs("shown, never judged").isEqualTo("UNKNOWN")
        assertThat(checks.getValue("THIRD_PARTY_APPS")["proposalId"].isNull).isTrue()

        val roles = json(t, "/api/v1/security/roles?jobId=$job")
        assertThat(roles["state"].asText()).isEqualTo("READ")
        assertThat(roles["groupCount"].asInt()).isEqualTo(1)
        assertThat(roles["assignments"].map { it["description"].asText() to it["assignee"].asText() }).containsExactly(
            "Super Admin" to "${FixtureDomain.securityRoles.assignments.first().assignedTo}@fixture.example",
            "User Management Admin for /Sales" to "a group",
            "User Management Admin" to "an account Radar has no record of",
        )

        val hygiene = json(t, "/api/v1/scans/$job/hygiene")
        val first = hygiene["seats"].single { it["primaryEmail"].asText().startsWith(FixtureDomain.securityRoles.assignments.first().assignedTo + "@") }
        assertThat(first["roleNames"].map { it.asText() }).containsExactly("Super Admin")

        val who = ask.answer(tenants.find(t)!!, jobs.find(t, job)!!, AskQuestion.WHO_ADMINS)
        assertThat(who.notes).contains("1 group holds an admin role: everyone in it is an admin, and Radar cannot see who that is.")
    }

    @Test
    fun `after a partial grant without the roles scope, the roles list says so, never the six-settings offer (final review 4)`() {
        val t = tenant(scopes = OAuthScopes.SENSITIVE + OAuthScopes.POLICIES_READ + OAuthScopes.ORG_UNITS_READ)
        val job = scan(t, FixtureDomain.clientWithSecurityReads())
        assertThat(json(t, "/api/v1/security/settings?jobId=$job")["state"].asText()).isEqualTo("READ")
        val roles = json(t, "/api/v1/security/roles?jobId=$job")
        assertThat(roles["state"].asText() to roles["message"].asText()).isEqualTo("NOT_ALLOWED" to "Radar was not allowed to see admin roles.")
        assertThat(roles["grantUrl"].asText()).isEqualTo("/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity%23settings-audit")
        assertThat(roles["assignments"]).isEmpty()
    }

    @Test
    fun `the states Security shows, each with the spec's sentence`() {
        // Offer: the scopes not held, the scan read nothing.
        val offer = tenant(scopes = OAuthScopes.SENSITIVE)
        val offerJob = scan(offer)
        val o = json(offer, "/api/v1/security/settings")
        assertThat(o["state"].asText()).isEqualTo("OFFER")
        assertThat(o["jobId"].asText()).isEqualTo(offerJob.toString())
        assertThat(o["message"].asText()).startsWith("Radar can check six settings that decide how exposed your domain is: 2-step verification")
            .endsWith("Radar only reads them and changes nothing.")
        assertThat(o["grantUrl"].asText()).isEqualTo("/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity%23settings-audit")
        assertThat(o["missingScopes"].map { it["sentence"].asText() }).containsExactly(
            "Radar was not allowed to see settings.", "Radar was not allowed to see org units.", "Radar was not allowed to see admin roles.",
        )
        assertThat(json(offer, "/api/v1/security/roles")["state"].asText()).isEqualTo("OFFER")

        // Waiting: granted since that scan, and no scan running.
        credentials.addScopes(offer, OAuthScopes.SECURITY_READ)
        val w = json(offer, "/api/v1/security/settings")
        assertThat(w["state"].asText() to w["message"].asText()).isEqualTo("WAITING" to "Radar reads your settings on your next scan.")
        assertThat(w["grantUrl"].isNull).isTrue()
        // A scan that began before the grant cannot read it; the one it asks for afterwards will (billing off here: no free-scan limit).
        val early = UUID.randomUUID()
        jdbc.sql("insert into scan_job (id, tenant_id, status, threshold_days, started_at) values (?, ?, 'QUEUED', 90, now() - interval '1 hour')").params(early, offer).update()
        assertThat(json(offer, "/api/v1/security/settings?jobId=$offerJob")["message"].asText()).isEqualTo("Radar reads your settings once this scan has finished.")
        assertThat(json(offer, "/api/v1/security/roles?jobId=$offerJob")["message"].asText()).isEqualTo("Radar reads your admin roles once this scan has finished.")
        // One that began after the scopes were stored reads them itself.
        jdbc.sql("update scan_job set started_at = now() + interval '1 hour' where id = ?").param(early).update()
        assertThat(json(offer, "/api/v1/security/settings?jobId=$offerJob")["message"].asText()).isEqualTo("Radar reads your settings on the scan now running.")

        fun stateOf(client: GoogleWorkspaceClient, scopes: List<String> = allScopes): JsonNode {
            val t = tenant(scopes = scopes)
            return json(t, "/api/v1/security/settings?jobId=${scan(t, client)}")
        }
        val fixture = FixtureDomain.clientWithSecurityReads()
        val refused = stateOf(object : GoogleWorkspaceClient by fixture {
            override fun getPolicies(types: List<String>, budget: java.time.Duration) = PolicyListing.unavailable(types, "PERMISSION_DENIED")
        })
        assertThat(refused["state"].asText() to refused["message"].asText()).isEqualTo(
            "REFUSED" to "Google refused to show Radar your settings. Only a super administrator can read them: admin@C-sec-preview.test may no longer be one. Nothing is shown as fine.",
        )
        val failed = stateOf(object : GoogleWorkspaceClient by fixture {
            override fun getPolicies(types: List<String>, budget: java.time.Duration) = PolicyListing.unavailable(types, "TRANSIENT_ERROR")
        })
        assertThat(failed["state"].asText() to failed["message"].asText())
            .isEqualTo("FAILED" to "Radar could not read your settings on this scan. That does not mean they are fine.")
        assertThat(failed["checks"]).isEmpty()
        val noUnits = stateOf(fixture, OAuthScopes.SENSITIVE + OAuthScopes.POLICIES_READ + OAuthScopes.ROLES_READ)
        assertThat(noUnits["state"].asText() to noUnits["message"].asText())
            .isEqualTo("NO_OU_ACCESS" to "Radar needs to see your organisational units to tell which setting applies where.")
        assertThat(noUnits["grantUrl"].asText()).describedAs("grant again").contains("feature=SECURITY_READ")
        // Review fix 3: org units refused or failed are said as such, with no grant to offer.
        val unitsRefused = stateOf(FixtureDomain.clientWithSecurityReads(orgUnits = OrgUnitListing.unavailable("PERMISSION_DENIED")))
        assertThat(unitsRefused["state"].asText()).isEqualTo("REFUSED")
        assertThat(unitsRefused["grantUrl"].isNull).isTrue()
        val unitsFailed = stateOf(FixtureDomain.clientWithSecurityReads(orgUnits = OrgUnitListing.unavailable("TRANSIENT_ERROR")))
        assertThat(unitsFailed["state"].asText() to unitsFailed["grantUrl"].isNull).isEqualTo("FAILED" to true)
        val partial = stateOf(object : GoogleWorkspaceClient by fixture {
            override fun getPolicies(types: List<String>, budget: java.time.Duration): PolicyListing {
                val full = fixture.getPolicies(types, budget)
                return full.copy(readByType = full.readByType + (PolicySettings.TWO_SV_FACTOR to PolicyTypeRead.UNREAD))
            }
        }, OAuthScopes.SENSITIVE + OAuthScopes.POLICIES_READ + OAuthScopes.ORG_UNITS_READ)
        assertThat(partial["state"].asText()).isEqualTo("PARTIAL")
        val twoSv = partial["checks"].single { it["id"].asText() == "TWO_SV" }
        assertThat(twoSv["read"].asBoolean()).isFalse()
        assertThat(twoSv["unreadMessage"].asText()).isEqualTo("Could not read this setting on this scan.")
        assertThat(twoSv["rows"]).isEmpty()
        assertThat(partial["missingScopes"].map { it["sentence"].asText() }).containsExactly("Radar was not allowed to see admin roles.")
        assertThat(partial["grantUrl"].isNull).isFalse()
    }

    @Test
    fun `the section is hidden with the gate off, needs a session, and keeps to the tenant's own scans`() {
        val off = tenant(customerId = "C-sec-not-previewed")
        val offJob = scan(off)
        get(off, "/api/v1/security/settings").andExpect { status { isNotFound() } }
        get(off, "/api/v1/security/roles?jobId=$offJob").andExpect { status { isNotFound() } }
        get(null, "/api/v1/security/settings").andExpect { status { isUnauthorized() } }
        get(null, "/api/v1/security/roles").andExpect { status { isUnauthorized() } }
        val on = tenant()
        get(on, "/api/v1/security/settings?jobId=$offJob").andExpect { status { isNotFound() } }
        get(on, "/api/v1/security/roles?jobId=$offJob").andExpect { status { isNotFound() } }
        val failed = jobs.create(on, 90).also { jobs.markFailed(on, it.id, "TEST", null) }
        get(on, "/api/v1/security/settings?jobId=${failed.id}").andExpect { status { isConflict() } }
        // The off tenant's hygiene names no roles: nothing was read.
        val hygiene = json(off, "/api/v1/scans/$offJob/hygiene")
        assertThat(hygiene["seats"]).allSatisfy { assertThat(it["roleNames"].isNull).isTrue() }
    }

    @Test
    fun `with the reads off for a tenant its settings findings and reviews are kept but not shown (review fix 6, ruling 542)`() {
        val off = tenant(customerId = "C-sec-not-previewed")
        val job = scan(off)
        val candidate = com.licencereclaim.agent.FindingCandidate(
            FindingKind.SETTING_DRIVE_PUBLIC_LINKS, com.licencereclaim.agent.SubjectType.DOMAIN, null, null, null, null, null,
            com.licencereclaim.dormancy.Confidence.HIGH, mapOf("orgUnits" to listOf(mapOf("path" to "/", "activeUsers" to 3, "viaException" to false)), "moreUnits" to 0),
        )
        val now = java.time.Instant.now()
        findings.reconcile(off, job, now, listOf(candidate), emptySet())
        val f = findings.open(off).single { it.kind == FindingKind.SETTING_DRIVE_PUBLIC_LINKS }
        val review = com.licencereclaim.agent.ProposalCandidate(
            ProposalKind.REVIEW, com.licencereclaim.agent.SubjectType.DOMAIN, null, null, listOf(f.id), null, null, null,
            com.licencereclaim.agent.Realisable.NONE, "Files in the top-level organisational unit can be shared.", "https://admin.google.com/", FindingKind.SETTING_DRIVE_PUBLIC_LINKS,
        )
        proposals.insertAll(off, listOf(review), now, now.plusSeconds(86_400))

        val listed = json(off, "/api/v1/agent/findings?kind=SETTING_DRIVE_PUBLIC_LINKS")
        assertThat(listed).isEmpty()
        val stored = proposals.open(off, now, java.time.LocalDate.now()).single { f.id in it.findingIds }
        assertThat(json(off, "/api/v1/agent/proposals?size=200").map { it["id"].asText() }).doesNotContain(stored.id.toString())
        assertThat(json(off, "/api/v1/agent/home")["proposals"]?.map { it["id"].asText() }.orEmpty()).doesNotContain(stored.id.toString())
        // Not resolved: the next scan still cannot see it, and it comes back as it stands if the reads are turned on.
        scan(off)
        assertThat(findings.open(off).map { it.id }).contains(f.id)
        assertThat(com.licencereclaim.agent.SettingsVisibility.findings(findings.open(off), com.licencereclaim.agent.SettingsVisibility.hiddenKinds(securityReads = true, driveSharing = true, mobileDevices = true, groupsAudit = true)).map { it.id }).contains(f.id)
    }

    @Test
    fun `the waiting sentence promises the running scan only when it began after the grant (review fix 1)`() {
        val job = com.licencereclaim.persistence.ScanJob(
            id = UUID.randomUUID(), tenantId = UUID.randomUUID(), status = com.licencereclaim.persistence.ScanStatus.QUEUED, usageSnapshotDate = null,
            thresholdDays = 90, errorCode = null, seatCount = null, committedMonthlyMinor = null, unpricedSeatCount = null, sampledDates = null,
            fetchedDates = null, startedAt = java.time.Instant.parse("2026-11-20T10:00:00Z"),
        )
        fun say(running: com.licencereclaim.persistence.ScanJob?, stored: String?, followUp: Boolean) =
            SecurityReadController.waitingSentence("Radar", "settings", running, stored?.let(java.time.Instant::parse), followUp)
        assertThat(say(null, "2026-11-20T09:00:00Z", true)).isEqualTo("Radar reads your settings on your next scan.")
        assertThat(say(job, "2026-11-20T09:00:00Z", false)).isEqualTo("Radar reads your settings on the scan now running.")
        assertThat(say(job, "2026-11-20T10:30:00Z", true)).isEqualTo("Radar reads your settings once this scan has finished.")
        assertThat(say(job, "2026-11-20T10:30:00Z", false)).describedAs("the free scan is this one").isEqualTo("Radar reads your settings on your next scan.")
        assertThat(say(job, null, false)).isEqualTo("Radar reads your settings on your next scan.")
    }

    private fun com.licencereclaim.agent.Proposal.about(): FindingKind? = key.split('|').getOrNull(3)?.takeIf { it.isNotEmpty() }?.let(FindingKind::valueOf)
}
