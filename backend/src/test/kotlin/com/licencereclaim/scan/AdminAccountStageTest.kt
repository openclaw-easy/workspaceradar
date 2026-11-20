package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.RecoveryListing
import com.licencereclaim.google.RecoveryPresence
import com.licencereclaim.google.RecoveryState
import com.licencereclaim.google.SignInMethodListing
import com.licencereclaim.google.SignInMethods
import com.licencereclaim.google.SignInState
import com.licencereclaim.persistence.AdminAccountFact
import com.licencereclaim.persistence.AdminAccountRepository
import com.licencereclaim.persistence.AdminAccountScanRecord
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Spec 2026-11-20 §1.1, §2.1: which admins are asked, the caps, and an unread listing never read as "none". */
class AdminAccountStageTest(
    @Autowired val repo: AdminAccountRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
) : PostgresTestBase() {
    private val now = Instant.parse("2026-11-20T08:00:00Z")
    private val stage get() = AdminAccountStage(repo, Clock.fixed(now, ZoneOffset.UTC))

    private fun user(id: String, admin: Boolean? = true, superAdmin: Boolean? = false, suspended: Boolean = false, archived: Boolean = false) =
        GoogleUser("g-$id", "$id@X.test", suspended, archived, "/", Instant.parse("2024-01-01T00:00:00Z"), null, isAdmin = admin, isSuperAdmin = superAdmin)

    private class Client(
        private val signIn: (List<String>) -> SignInMethodListing = { emails -> SignInMethodListing(emails.associate { it.lowercase() to SignInMethods(SignInState.READ, setOf("passkey"), null) }, null) },
        private val recovery: (List<String>) -> RecoveryListing = { ids -> RecoveryListing(ids.associateWith { RecoveryPresence(RecoveryState.READ, true, false) }, null) },
    ) : GoogleWorkspaceClient by FixtureDomain.client {
        val signInAsked = mutableListOf<Pair<List<String>, Instant>>()
        val recoveryAsked = mutableListOf<List<String>>()
        override fun getSignInMethods(userEmails: List<String>, start: Instant) = signIn(userEmails).also { signInAsked += userEmails to start }
        override fun getRecoveryPresence(userIds: List<String>) = recovery(userIds).also { recoveryAsked += userIds }
    }

    private fun run(tag: String, users: List<GoogleUser>, client: GoogleWorkspaceClient): Pair<java.util.UUID, java.util.UUID> {
        val t = tenants.create("C-aa-$tag", "aa-$tag.test")
        seats.upsertAll(t.id, users)
        val job = jobs.create(t.id, 90)
        stage.run(t, job, client, Roster(users, emptyList()))
        return t.id to job.id
    }

    @Test
    fun `only active admins are asked, the sign-in window is 30 days, and super admins alone for recovery`() {
        val users = listOf(
            user("admin", superAdmin = true), user("delegated"), user("staff", admin = false), user("unknown", admin = null),
            user("suspended", superAdmin = true, suspended = true), user("archived", archived = true),
        )
        val client = Client()
        val (t, j) = run("who", users, client)

        assertThat(client.signInAsked.single().first).containsExactlyInAnyOrder("admin@X.test", "delegated@X.test")
        assertThat(client.signInAsked.single().second).isEqualTo(now.minus(AdminAccountStage.SIGN_IN_WINDOW))
        assertThat(client.recoveryAsked.single()).containsExactly("g-admin")
        val facts = repo.facts(t, j)
        assertThat(facts).hasSize(2)
        assertThat(facts[ReclamationCalculator.seatIdFor(t, "g-admin")]).isEqualTo(
            AdminAccountFact(ReclamationCalculator.seatIdFor(t, "g-admin"), SignInState.READ, listOf("passkey"), null, RecoveryState.READ, true, false),
        )
        // A delegated admin's recovery is not read: no state, never "not set".
        assertThat(facts[ReclamationCalculator.seatIdFor(t, "g-delegated")]!!.recoveryState).isNull()
        assertThat(repo.scan(t, j)).isEqualTo(AdminAccountScanRecord(true, null, 0, 0))
    }

    @Test
    fun `the 26th admin and the 21st super admin are not asked, lowest seat id first, and counted over the cap`() {
        val users = (1..26).map { user("a$it", superAdmin = it <= 21) }
        val client = Client()
        val (t, j) = run("caps", users, client)

        val bySeat = users.sortedBy { ReclamationCalculator.seatIdFor(t, it.id) }
        assertThat(client.signInAsked.single().first).containsExactlyElementsOf(bySeat.take(25).map { it.primaryEmail })
        assertThat(client.recoveryAsked.single()).containsExactlyElementsOf(bySeat.filter { it.isSuperAdmin == true }.take(20).map { it.id })
        assertThat(repo.scan(t, j)).isEqualTo(AdminAccountScanRecord(true, null, adminsOverCap = 1, superAdminsOverCap = 1))
        val unasked = ReclamationCalculator.seatIdFor(t, bySeat.last().id)
        assertThat(repo.facts(t, j)[unasked]?.signInState).isNull()
    }

    @Test
    fun `a listing that could not run leaves every admin asked unread, never none`() {
        val client = Client({ SignInMethodListing.unavailable("NOT_SUPPORTED") }, { RecoveryListing.unavailable("NOT_SUPPORTED") })
        val (t, j) = run("unread", listOf(user("admin", superAdmin = true)), client)

        val fact = repo.facts(t, j).values.single()
        assertThat(fact.signInState).isEqualTo(SignInState.UNREAD)
        assertThat(fact.recoveryState).isEqualTo(RecoveryState.UNREAD)
        assertThat(fact.recoveryEmailSet).isNull()
        assertThat(repo.scan(t, j)!!.unavailableReason).describedAs("the listing's own reason is kept").isEqualTo("NOT_SUPPORTED")
    }

    @Test
    fun `the first listing-wide reason is kept, the sign-in one before the recovery one`() {
        val recoveryOnly = Client(recovery = { RecoveryListing.unavailable("RECOVERY_REFUSED") })
        val (t, j) = run("reason-rec", listOf(user("admin", superAdmin = true)), recoveryOnly)
        assertThat(repo.scan(t, j)).isEqualTo(AdminAccountScanRecord(true, "RECOVERY_REFUSED", 0, 0))
        val both = Client({ SignInMethodListing.unavailable("SIGN_IN_REFUSED") }, { RecoveryListing.unavailable("RECOVERY_REFUSED") })
        val (t2, j2) = run("reason-both", listOf(user("admin", superAdmin = true)), both)
        assertThat(repo.scan(t2, j2)!!.unavailableReason).isEqualTo("SIGN_IN_REFUSED")
    }

    @Test
    fun `a domain with no admin asks Google nothing and records the read`() {
        val client = Client()
        val (t, j) = run("none", listOf(user("staff", admin = false)), client)

        assertThat(client.signInAsked).isEmpty()
        assertThat(client.recoveryAsked).isEmpty()
        assertThat(repo.scan(t, j)!!.fetched).isTrue()
        assertThat(repo.facts(t, j)).isEmpty()
    }
}
