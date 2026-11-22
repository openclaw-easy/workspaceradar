package com.licencereclaim.auth

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.OAuthTestFixtures.directoryUserBody
import com.licencereclaim.auth.OAuthTestFixtures.fakeIdToken
import com.licencereclaim.auth.OAuthTestFixtures.tokenResponseBody
import com.licencereclaim.google.GoogleCustomerIdResolver
import com.licencereclaim.agent.ActionRunner
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.client.RestClient
import java.time.Instant

class TenantProvisionerTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val credentials: CredentialRepository,
    @Autowired val jdbc: JdbcClient,
    @Autowired val routines: AgentRoutineRepository,
    @Autowired val jobs: com.licencereclaim.persistence.ScanJobRepository,
    @Autowired val proposals: com.licencereclaim.persistence.ProposalRepository,
) : PostgresTestBase() {

    // Never the Spring bean: its revoke would reach real Google.
    private val oauthRevoker: GoogleOAuthService = mock<GoogleOAuthService>().also {
        whenever(it.revokeToken(any())).thenReturn(true)
    }
    private val runner: ActionRunner = mock()
    @Autowired lateinit var figures: com.licencereclaim.agent.OpenProposalFigures
    /** The scans a security-read grant started, by tenant: never a real scan here. */
    private val scansStarted = mutableListOf<java.util.UUID>()
    /** Rulings 933 and 1041: the tenants, with the read, whose latest read Google refused. */
    private val readDenied = mutableSetOf<Pair<java.util.UUID, GrantFeature>>()
    private val provisioner get() = TenantProvisioner(
        tenants, credentials, oauthRevoker, routines, runner, jobs, proposals, figures,
        com.licencereclaim.scan.GrantScanStarter { scansStarted += it; null },
        ReadDenied { t, f -> (t to f) in readDenied },
    )

    // A C-id-shaped default, not a domain -- the domain is the one thing this field must
    // never be (see the Task 16 fix report: a domain there 4xx's every real Directory/
    // Licensing call). Kept distinct from primaryDomain so a test that only overrides one of
    // them can never silently re-conflate the two the way the original bug did.
    private fun token(
        googleCustomerId: String = "C01234567",
        refreshToken: String? = "1//first-refresh-token",
        adminEmail: String = "admin@example.com",
        primaryDomain: String = "example.com",
    ) = TokenResponse(
        accessToken = "ya29.access-token",
        refreshToken = refreshToken,
        googleCustomerId = googleCustomerId,
        adminEmail = adminEmail,
        primaryDomain = primaryDomain,
        grantedScopes = GoogleOAuthService.SCOPES,
    )

    @Test
    fun `provisioning is idempotent`() {
        val first = provisioner.provision(token(refreshToken = "1//first-refresh-token"))
        val second = provisioner.provision(token(refreshToken = "1//second-refresh-token"))

        assertThat(second.id).isEqualTo(first.id)
        val rows = jdbc.sql("select count(*) from tenant where google_customer_id = ?")
            .param("C01234567").query(Int::class.java).single()
        assertThat(rows).isEqualTo(1)
        assertThat(credentials.refreshToken(first.id)).isEqualTo("1//second-refresh-token")
    }

    /** Same admin: Google revokes per account and client, so revoking would kill the new token too. */
    @Test
    fun `the same admin re-consenting does not revoke anything`() {
        provisioner.provision(token(refreshToken = "1//first-refresh-token"))
        provisioner.provision(token(refreshToken = "1//second-refresh-token", adminEmail = "ADMIN@example.com"))

        verify(oauthRevoker, never()).revokeToken(any())
    }

    /** Another admin's grant replaces this one; the old one must not stay authorised at Google. */
    @Test
    fun `a different admin connecting revokes the grant they replace`() {
        val first = provisioner.provision(token(refreshToken = "1//first-admins-token"))
        provisioner.provision(token(refreshToken = "1//second-admins-token", adminEmail = "other@example.com"))

        verify(oauthRevoker).revokeToken("1//first-admins-token")
        assertThat(credentials.refreshToken(first.id)).isEqualTo("1//second-admins-token")
        assertThat(credentials.adminEmail(first.id)).isEqualTo("other@example.com")
    }

    /**
     * 2026-10-10 audit: read-previous -> revoke -> save had no lock. Two other admins connecting
     * at once both read the same previous grant, both revoked it, and whichever saved first was
     * overwritten without ever being revoked: an orphaned grant still authorised at Google. The
     * swap is now serialised per tenant, and the displaced grant is revoked after it commits.
     */
    @Test
    fun `two other admins connecting at once leave exactly one grant, and revoke every one they displace`() {
        val revoked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val slowRevoker = mock<GoogleOAuthService>().also {
            whenever(it.revokeToken(any())).thenAnswer { call ->
                revoked += call.getArgument<String>(0)
                Thread.sleep(300) // a real revoke is a network round trip; widen the window
                true
            }
        }
        val concurrent = TenantProvisioner(tenants, credentials, slowRevoker, routines, runner, jobs, proposals, figures)
        val tenant = concurrent.provision(token(googleCustomerId = "C-race", refreshToken = "1//original", adminEmail = "first@example.com"))

        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val start = java.util.concurrent.CountDownLatch(1)
        val results = listOf("a", "b").map { who ->
            pool.submit {
                start.await()
                concurrent.provision(token(googleCustomerId = "C-race", refreshToken = "1//token-$who", adminEmail = "$who@example.com"))
            }
        }
        start.countDown()
        results.forEach { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
        pool.shutdown()

        val kept = credentials.refreshToken(tenant.id)!!
        assertThat(kept).isIn("1//token-a", "1//token-b")
        val displaced = setOf("1//original", "1//token-a", "1//token-b") - kept
        assertThat(revoked).describedAs("every grant replaced is revoked once, and the kept one never")
            .containsExactlyInAnyOrderElementsOf(displaced)
    }

    @Test
    fun `holdsGrantFor finds the stored admin case-insensitively, and no one else`() {
        provisioner.provision(token(adminEmail = "admin@example.com"))

        assertThat(credentials.holdsGrantFor("Admin@Example.com")).isTrue()
        assertThat(credentials.holdsGrantFor("someone-else@example.com")).isFalse()
    }

    @Test
    fun `a re-consent with no refresh token keeps the previously stored one`() {
        val first = provisioner.provision(token(refreshToken = "1//first-refresh-token"))
        provisioner.provision(token(refreshToken = null))

        assertThat(credentials.refreshToken(first.id)).isEqualTo("1//first-refresh-token")
    }

    /**
     * Nothing to swap, but the callback would record the new admin in the session: every write then answers 409 `SIGN_IN_AGAIN`,
     * disconnect included, and signing in again repeats it. So it is refused, and nothing about the tenant moves.
     */
    @Test
    fun `another admin with no refresh token is refused and leaves the stored grant and its routines`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-no-token", refreshToken = "1//first", adminEmail = "first@example.com"))
        routines.set(tenant.id, RoutineKind.WEEKLY_BRIEFING, true, "first@example.com", "first@example.com", Instant.now())

        assertThatThrownBy { provisioner.provision(token(googleCustomerId = "C-no-token", refreshToken = null, adminEmail = "second@example.com")) }
            .isInstanceOf(NoGrantToReplaceWithException::class.java)

        assertThat(credentials.adminEmail(tenant.id)).isEqualTo("first@example.com")
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//first")
        assertThat(routines.list(tenant.id).single().enabled).isTrue()
        verify(oauthRevoker, never()).revokeToken(any())

        // The same admin, however Google capitalises them, with no token, is signed in as before.
        assertThat(provisioner.provision(token(googleCustomerId = "C-no-token", refreshToken = null, adminEmail = "FIRST@example.com")).id).isEqualTo(tenant.id)
    }

    @Test
    fun `two different customers each get their own tenant`() {
        val a = provisioner.provision(token(googleCustomerId = "C0aaaaaaa"))
        val b = provisioner.provision(token(googleCustomerId = "C0bbbbbbb"))

        assertThat(a.id).isNotEqualTo(b.id)
        assertThat(tenants.findByGoogleCustomerId("C0aaaaaaa")!!.id).isEqualTo(a.id)
        assertThat(tenants.findByGoogleCustomerId("C0bbbbbbb")!!.id).isEqualTo(b.id)
    }

    /**
     * The exact case a domain-keyed tenant would have got wrong: one Workspace customer can
     * own several domains, and each admin's Directory record still carries the *same* real
     * customer id regardless of which domain their own address is on. Drives both admins
     * through the real [GoogleOAuthService] exchange (against MockWebServer, never real
     * Google) rather than hand-building [TokenResponse]s, so this pins the actual wire
     * behaviour end to end, not just [TenantProvisioner]'s own logic in isolation.
     */
    @Test
    fun `two admins from different domains of the same customer provision to a single tenant`() {
        val server = MockWebServer()
        server.start()
        try {
            val oauth = GoogleOAuthService(
                restClient = RestClient.builder().build(),
                credentials = credentials,
                customerIdResolver = GoogleCustomerIdResolver(
                    RestClient.builder().build(),
                    server.url("").toString().trimEnd('/'),
                ),
                clientId = "client-id",
                clientSecret = "secret",
                redirectUri = "https://app.example.com/oauth2/callback",
                tokenEndpoint = server.url("/token").toString(),
            )

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(tokenResponseBody(idToken = fakeIdToken("admin1@sales.example.com", "sales.example.com"))),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C-shared-customer")))
            val tokenA = oauth.exchange("code-a", "verifier")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(tokenResponseBody(idToken = fakeIdToken("admin2@marketing.example.com", "marketing.example.com"))),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C-shared-customer")))
            val tokenB = oauth.exchange("code-b", "verifier")

            assertThat(tokenA.googleCustomerId).isEqualTo("C-shared-customer")
            assertThat(tokenB.googleCustomerId).isEqualTo("C-shared-customer")
            assertThat(tokenA.primaryDomain).isNotEqualTo(tokenB.primaryDomain)

            val tenantA = provisioner.provision(tokenA)
            val tenantB = provisioner.provision(tokenB)

            assertThat(tenantB.id).isEqualTo(tenantA.id)
            val rows = jdbc.sql("select count(*) from tenant where google_customer_id = ?")
                .param("C-shared-customer").query(Int::class.java).single()
            assertThat(rows).isEqualTo(1)
        } finally {
            server.shutdown()
        }
    }

    /**
     * Pre-launch audit 2026-10-02, kept from the change digest: the emails went on going to the
     * admin whose grant was just replaced and revoked, someone who may have left. The new admin
     * can switch them back on for themselves.
     */
    @Test
    fun `a different admin connecting switches off routines addressed to the previous one`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-routine-1", refreshToken = "1//first-admins-token"))
        routines.set(tenant.id, RoutineKind.WEEKLY_BRIEFING, true, "admin@example.com", "admin@example.com", Instant.now())
        routines.set(tenant.id, RoutineKind.CHANGES, true, "admin@example.com", "admin@example.com", Instant.now())

        provisioner.provision(token(googleCustomerId = "C-routine-1", refreshToken = "1//second-admins-token", adminEmail = "other@example.com"))

        assertThat(routines.list(tenant.id).map { it.enabled }).containsOnly(false)
    }

    @Test
    fun `the same admin re-consenting keeps their routines`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-routine-2"))
        routines.set(tenant.id, RoutineKind.WEEKLY_BRIEFING, true, "admin@example.com", "admin@example.com", Instant.now())

        provisioner.provision(token(googleCustomerId = "C-routine-2", refreshToken = "1//again", adminEmail = "ADMIN@example.com"))

        assertThat(routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING)!!.enabled).isTrue()
    }

    private fun grantToken(
        googleCustomerId: String = "C-grant",
        refreshToken: String? = "1//granted-refresh-token",
        adminEmail: String = "admin@example.com",
    ) = token(googleCustomerId = googleCustomerId, refreshToken = refreshToken, adminEmail = adminEmail)
        .copy(accessToken = "ya29.grant-access", grantedScopes = OAuthScopes.WITH_ACTIONS)

    @Test
    fun `an incremental grant by the stored admin stores the widened scopes, revokes nothing and wakes the runner`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-grant", refreshToken = "1//first"))

        val extended = provisioner.extendGrant(tenant.id, grantToken(adminEmail = "ADMIN@example.com"))

        assertThat(extended).isEqualTo(GrantResult.EXTENDED)
        assertThat(credentials.grantedScopes(tenant.id)).containsExactlyInAnyOrderElementsOf(OAuthScopes.WITH_ACTIONS)
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//granted-refresh-token")
        verify(oauthRevoker, never()).revokeToken(any())
        verify(runner).runSoon(tenant.id)
    }

    @Test
    fun `an incremental grant by another account is revoked and stores nothing`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-grant-2", refreshToken = "1//first"))

        val extended = provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-grant-2", adminEmail = "other@example.com"))

        assertThat(extended).isEqualTo(GrantResult.REFUSED)
        verify(oauthRevoker).revokeToken("1//granted-refresh-token")
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//first")
        assertThat(credentials.adminEmail(tenant.id)).isEqualTo("admin@example.com")
        assertThat(credentials.grantedScopes(tenant.id)).doesNotContain(OAuthScopes.DIRECTORY_WRITE)
        verify(runner, never()).runSoon(any())
    }

    @Test
    fun `an incremental grant from another customer is refused, revoking the access token when no refresh token came`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-grant-3", refreshToken = "1//first"))

        val extended = provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-someone-else", refreshToken = null, adminEmail = "someone-else@example.com"))

        assertThat(extended).isEqualTo(GrantResult.REFUSED)
        verify(oauthRevoker).revokeToken("ya29.grant-access")
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//first")
        verify(runner, never()).runSoon(any())
    }

    @Test
    fun `an incremental grant with no refresh token adds its scopes to the stored credential`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-grant-4", refreshToken = "1//first"))

        val extended = provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-grant-4", refreshToken = null))

        assertThat(extended).isEqualTo(GrantResult.EXTENDED)
        assertThat(credentials.refreshToken(tenant.id)).describedAs("the stored token is kept").isEqualTo("1//first")
        assertThat(credentials.grantedScopes(tenant.id)).contains(OAuthScopes.DIRECTORY_WRITE)
        verify(runner).runSoon(tenant.id)
    }

    /** Google revokes per user and client: a refused grant by an account that is another tenant's stored admin must not kill that tenant's credential. */
    @Test
    fun `a refused grant by an account that is another tenants stored admin is not revoked`() {
        val tenantA = provisioner.provision(token(googleCustomerId = "C-guard-a", refreshToken = "1//a", adminEmail = "admin-a@example.com"))
        provisioner.provision(token(googleCustomerId = "C-guard-b", refreshToken = "1//b", adminEmail = "consultant@example.net"))

        val result = provisioner.extendGrant(tenantA.id, grantToken(googleCustomerId = "C-guard-b", adminEmail = "Consultant@example.net"))

        assertThat(result).isEqualTo(GrantResult.REFUSED)
        verify(oauthRevoker, never()).revokeToken(any())
        assertThat(credentials.refreshToken(tenantA.id)).isEqualTo("1//a")
        verify(runner, never()).runSoon(any())
    }

    @Test
    fun `a grant for a tenant that does not exist is refused, and revoked when the account holds no grant`() {
        val result = provisioner.extendGrant(java.util.UUID.randomUUID(), grantToken(googleCustomerId = "C-nowhere", adminEmail = "nobody@example.org"))

        assertThat(result).isEqualTo(GrantResult.REFUSED)
        verify(oauthRevoker).revokeToken("1//granted-refresh-token")
    }

    @Test
    fun `a grant for a tenant that does not exist is not revoked when the account is another tenants stored admin`() {
        provisioner.provision(token(googleCustomerId = "C-guard-c", adminEmail = "consultant2@example.net"))

        val result = provisioner.extendGrant(java.util.UUID.randomUUID(), grantToken(adminEmail = "consultant2@example.net"))

        assertThat(result).isEqualTo(GrantResult.REFUSED)
        verify(oauthRevoker, never()).revokeToken(any())
    }

    @Test
    fun `an incremental grant without the write scope stores what was granted, is partial and does not wake the runner`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-grant-5", refreshToken = "1//first"))

        val result = provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-grant-5").copy(grantedScopes = GoogleOAuthService.SCOPES))

        assertThat(result).isEqualTo(GrantResult.PARTIAL)
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//granted-refresh-token")
        assertThat(credentials.grantedScopes(tenant.id)).containsExactlyInAnyOrderElementsOf(GoogleOAuthService.SCOPES)
        verify(oauthRevoker, never()).revokeToken(any())
        verify(runner, never()).runSoon(any())
    }

    @Test
    fun `a full security read grant is extended, starts a scan and never wakes the runner`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-sec-1", refreshToken = "1//first"))

        val result = provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-sec-1").copy(grantedScopes = GoogleOAuthService.SCOPES + OAuthScopes.SECURITY_READ), GrantFeature.SECURITY_READ)

        assertThat(result).isEqualTo(GrantResult.EXTENDED)
        assertThat(credentials.grantedScopes(tenant.id)).containsAll(OAuthScopes.SECURITY_READ)
        assertThat(scansStarted).containsExactly(tenant.id)
        verify(runner, never()).runSoon(any())
        verify(oauthRevoker, never()).revokeToken(any())
    }

    @Test
    fun `a device read grant is extended and starts a scan, one that adds nothing starts none (ruling 1020)`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-dev-1", refreshToken = "1//first"))
        val all = GoogleOAuthService.SCOPES + OAuthScopes.DEVICES_READ

        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-dev-1").copy(grantedScopes = all), GrantFeature.DEVICES_READ)).isEqualTo(GrantResult.EXTENDED)
        assertThat(credentials.grantedScopes(tenant.id)).contains(OAuthScopes.DEVICES_READ)
        assertThat(scansStarted).containsExactly(tenant.id)
        verify(runner, never()).runSoon(any())

        scansStarted.clear()
        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-dev-1").copy(grantedScopes = all), GrantFeature.DEVICES_READ)).isEqualTo(GrantResult.EXTENDED)
        assertThat(scansStarted).isEmpty()
        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-dev-1").copy(grantedScopes = GoogleOAuthService.SCOPES), GrantFeature.DEVICES_READ)).isEqualTo(GrantResult.PARTIAL)
        assertThat(scansStarted).isEmpty()
    }

    @Test
    fun `a groups grant that adds a scope starts a scan, and one that adds nothing does not (groups audit ruling 950)`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-grp-1", refreshToken = "1//first"))
        val half = GoogleOAuthService.SCOPES + OAuthScopes.GROUPS_DIRECTORY_READ
        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-grp-1").copy(grantedScopes = half), GrantFeature.GROUPS_READ)).isEqualTo(GrantResult.PARTIAL)
        assertThat(scansStarted).containsExactly(tenant.id)
        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-grp-1").copy(grantedScopes = half), GrantFeature.GROUPS_READ)).isEqualTo(GrantResult.PARTIAL)
        assertThat(scansStarted).describedAs("nothing new granted").containsExactly(tenant.id)
        val all = GoogleOAuthService.SCOPES + OAuthScopes.GROUPS_READ
        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-grp-1").copy(grantedScopes = all), GrantFeature.GROUPS_READ)).isEqualTo(GrantResult.EXTENDED)
        assertThat(scansStarted).containsExactly(tenant.id, tenant.id)
        verify(runner, never()).runSoon(any())
    }

    @Test
    fun `a partial security read grant stores what was granted, is partial and still starts a scan`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-sec-2", refreshToken = "1//first"))
        val unticked = GoogleOAuthService.SCOPES + OAuthScopes.POLICIES_READ + OAuthScopes.ORG_UNITS_READ

        val result = provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-sec-2").copy(grantedScopes = unticked), GrantFeature.SECURITY_READ)

        assertThat(result).isEqualTo(GrantResult.PARTIAL)
        assertThat(credentials.grantedScopes(tenant.id)).containsExactlyInAnyOrderElementsOf(unticked)
        assertThat(scansStarted).containsExactly(tenant.id)
    }

    @Test
    fun `an alert center grant is extended and starts a scan, once (alert center ruling 918)`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-ac-1", refreshToken = "1//first"))
        val all = GoogleOAuthService.SCOPES + OAuthScopes.ALERTS_READ

        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-ac-1").copy(grantedScopes = all), GrantFeature.ALERT_CENTER)).isEqualTo(GrantResult.EXTENDED)
        assertThat(credentials.grantedScopes(tenant.id)).contains(OAuthScopes.ALERTS_READ)
        assertThat(scansStarted).containsExactly(tenant.id)
        verify(runner, never()).runSoon(any())

        scansStarted.clear()
        provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-ac-1").copy(grantedScopes = all), GrantFeature.ALERT_CENTER)
        assertThat(scansStarted).describedAs("already held: nothing new to read").isEmpty()
    }

    @Test
    fun `ruling 933 - allowing the alerts again after Google refused them starts a scan though no scope is new, and only then`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-ac-3", refreshToken = "1//first"))
        val all = GoogleOAuthService.SCOPES + OAuthScopes.ALERTS_READ
        provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-ac-3").copy(grantedScopes = all), GrantFeature.ALERT_CENTER)
        scansStarted.clear()

        provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-ac-3").copy(grantedScopes = all), GrantFeature.ALERT_CENTER)
        assertThat(scansStarted).describedAs("the last read was not refused: nothing to retry").isEmpty()

        readDenied += tenant.id to GrantFeature.ALERT_CENTER
        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-ac-3").copy(grantedScopes = all), GrantFeature.ALERT_CENTER))
            .isEqualTo(GrantResult.EXTENDED)
        assertThat(scansStarted).containsExactly(tenant.id)

        scansStarted.clear()
        provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-ac-3").copy(grantedScopes = all), GrantFeature.SECURITY_READ)
        assertThat(scansStarted).describedAs("the retry is the alert grant's alone").isEmpty()
        provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-ac-3").copy(grantedScopes = GoogleOAuthService.SCOPES), GrantFeature.ALERT_CENTER)
        assertThat(scansStarted).describedAs("an unticked box is no new try").isEmpty()
    }

    @Test
    fun `ruling 1041 - allowing the devices or the groups again after Google refused them starts a scan though no scope is new`() {
        for ((i, case) in listOf(GrantFeature.DEVICES_READ to listOf(OAuthScopes.DEVICES_READ), GrantFeature.GROUPS_READ to OAuthScopes.GROUPS_READ).withIndex()) {
            val (feature, scopes) = case
            val customer = "C-rd-$i"
            val tenant = provisioner.provision(token(googleCustomerId = customer, refreshToken = "1//first"))
            val all = GoogleOAuthService.SCOPES + scopes
            provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = customer).copy(grantedScopes = all), feature)
            scansStarted.clear()

            provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = customer).copy(grantedScopes = all), feature)
            assertThat(scansStarted).describedAs("$feature: the last read was not refused").isEmpty()

            readDenied += tenant.id to GrantFeature.ALERT_CENTER
            provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = customer).copy(grantedScopes = all), feature)
            assertThat(scansStarted).describedAs("$feature: another read's refusal is not this one's").isEmpty()

            readDenied += tenant.id to feature
            assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = customer).copy(grantedScopes = all), feature))
                .isEqualTo(GrantResult.EXTENDED)
            assertThat(scansStarted).describedAs("$feature: a retry").containsExactly(tenant.id)
            scansStarted.clear()
            provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = customer).copy(grantedScopes = GoogleOAuthService.SCOPES), feature)
            assertThat(scansStarted).describedAs("$feature: an unticked box is no new try").isEmpty()
        }
    }

    @Test
    fun `an alert center grant with the box unticked is partial and starts no scan`() {
        val other = provisioner.provision(token(googleCustomerId = "C-ac-2", refreshToken = "1//first"))
        assertThat(provisioner.extendGrant(other.id, grantToken(googleCustomerId = "C-ac-2").copy(grantedScopes = GoogleOAuthService.SCOPES), GrantFeature.ALERT_CENTER))
            .isEqualTo(GrantResult.PARTIAL)
        assertThat(scansStarted).isEmpty()
    }

    @Test
    fun `a security read grant that adds nothing starts no scan`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-sec-3", refreshToken = "1//first"))
        val all = GoogleOAuthService.SCOPES + OAuthScopes.SECURITY_READ
        provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-sec-3").copy(grantedScopes = all), GrantFeature.SECURITY_READ)
        scansStarted.clear()

        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-sec-3").copy(grantedScopes = all), GrantFeature.SECURITY_READ)).isEqualTo(GrantResult.EXTENDED)
        assertThat(scansStarted).describedAs("every scope was already held").isEmpty()

        val none = provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-sec-3").copy(grantedScopes = GoogleOAuthService.SCOPES), GrantFeature.SECURITY_READ)
        assertThat(none).isEqualTo(GrantResult.PARTIAL)
        assertThat(scansStarted).describedAs("nothing of the feature granted: nothing to read").isEmpty()
    }

    @Test
    fun `a write grant never starts a scan, and a security read grant refused for another account starts none`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-sec-4", refreshToken = "1//first"))
        assertThat(provisioner.extendGrant(tenant.id, grantToken(googleCustomerId = "C-sec-4"), GrantFeature.DIRECTORY_WRITE)).isEqualTo(GrantResult.EXTENDED)
        verify(runner).runSoon(tenant.id)
        val refused = provisioner.extendGrant(
            tenant.id, grantToken(googleCustomerId = "C-sec-4", adminEmail = "other@example.com").copy(grantedScopes = GoogleOAuthService.SCOPES + OAuthScopes.SECURITY_READ), GrantFeature.SECURITY_READ,
        )
        assertThat(refused).isEqualTo(GrantResult.REFUSED)
        assertThat(scansStarted).isEmpty()
    }

    /**
     * The interleaving the check outside the lock allowed: the admin's grant is past the old check when another admin connects.
     * Now the check is the write: the incremental grant finds the credential is no longer theirs, stores nothing, and its
     * token is revoked; the new admin's grant is untouched.
     */
    @Test
    fun `an incremental grant that lost the race to another admin's connect overwrites nothing`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-ext-race", refreshToken = "1//first", adminEmail = "first@example.com"))
        val credentialsBetween = provisioner.provision(token(googleCustomerId = "C-ext-race", refreshToken = "1//second", adminEmail = "second@example.com"))
        assertThat(credentialsBetween.id).isEqualTo(tenant.id)

        assertThat(credentials.extendIfHeldBy(tenant.id, "first@example.com", "1//first-widened", OAuthScopes.WITH_ACTIONS)).isFalse()
        assertThat(credentials.extendIfHeldBy(tenant.id, "first@example.com", null, OAuthScopes.WITH_ACTIONS)).isFalse()

        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//second")
        assertThat(credentials.adminEmail(tenant.id)).isEqualTo("second@example.com")
        assertThat(OAuthScopes.hasDirectoryWrite(credentials.grantedScopes(tenant.id))).describedAs("never told it holds a scope it was not given").isFalse()

        val result = provisioner.extendGrant(tenant.id, token(googleCustomerId = "C-ext-race", refreshToken = "1//first-widened", adminEmail = "first@example.com").copy(grantedScopes = OAuthScopes.WITH_ACTIONS))
        assertThat(result).isEqualTo(GrantResult.REFUSED)
        verify(oauthRevoker).revokeToken("1//first-widened")
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//second")
    }

    @Test
    fun `an incremental grant by the holder lands, with a token or without, and revokes nothing`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-ext-own", refreshToken = "1//first", adminEmail = "first@example.com"))
        val widened = token(googleCustomerId = "C-ext-own", refreshToken = "1//wider", adminEmail = "First@Example.com").copy(grantedScopes = OAuthScopes.WITH_ACTIONS)
        assertThat(provisioner.extendGrant(tenant.id, widened)).isEqualTo(GrantResult.EXTENDED)
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//wider")
        verify(oauthRevoker, never()).revokeToken(any())

        val other = provisioner.provision(token(googleCustomerId = "C-ext-own2", refreshToken = "1//kept", adminEmail = "first@other.example"))
        val noToken = token(googleCustomerId = "C-ext-own2", refreshToken = null, adminEmail = "first@other.example").copy(grantedScopes = OAuthScopes.WITH_ACTIONS)
        assertThat(provisioner.extendGrant(other.id, noToken)).isEqualTo(GrantResult.EXTENDED)
        assertThat(credentials.refreshToken(other.id)).isEqualTo("1//kept")
        assertThat(OAuthScopes.hasDirectoryWrite(credentials.grantedScopes(other.id))).isTrue()
    }

    @Test
    fun `a replaced grant that no longer decrypts still returns the old admin's approvals`() {
        val tenant = provisioner.provision(token(googleCustomerId = "C-undecrypt", refreshToken = "1//first", adminEmail = "first@example.com"))
        val id = java.util.UUID.randomUUID()
        jdbc.sql(
            """insert into agent_proposal (id, tenant_id, kind, subject_type, proposal_key, finding_ids, realisable, explanation, created_at, expires_at, created_via, state, decided_at, decided_by, decided_via, hold_reason)
               values (?, ?, 'SUSPEND_USER', 'DOMAIN', 'k', '{}', 'NONE', 'x', now(), now() + interval '1 day', 'RULES', 'APPROVED', now(), 'first@example.com', 'APP', 'SCOPE_REQUIRED')""",
        ).params(id, tenant.id).update()
        val underUnknownKey = TokenCipher("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=", currentKeyId = 9).encrypt("1//first", tenant.id)
        jdbc.sql("update oauth_credential set refresh_token_encrypted = ? where tenant_id = ?").params(underUnknownKey, tenant.id).update()

        provisioner.provision(token(googleCustomerId = "C-undecrypt", refreshToken = "1//second", adminEmail = "second@example.com"))
        assertThat(proposals.find(tenant.id, id)!!.state).isEqualTo(com.licencereclaim.agent.ProposalState.PROPOSED)
    }
}
