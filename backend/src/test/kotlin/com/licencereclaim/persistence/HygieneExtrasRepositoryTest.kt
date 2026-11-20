package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.dns.DkimStatus
import com.licencereclaim.dns.DmarcStatus
import com.licencereclaim.dns.MxStatus
import com.licencereclaim.dns.SpfStatus
import com.licencereclaim.google.AppsState
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.ReadState
import com.licencereclaim.google.RecoveryState
import com.licencereclaim.google.SignInState
import com.licencereclaim.hygiene.SeatHygiene
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Spec 2026-11-20 §1.2, §2.2, §3.3, §6, §7: the V44 tables round trip, stay inside their tenant, and go with it. */
class HygieneExtrasRepositoryTest(
    @Autowired val admins: AdminAccountRepository,
    @Autowired val dns: MailDnsRepository,
    @Autowired val reports: CustomerReportRepository,
    @Autowired val hygiene: HygieneRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val failures: com.licencereclaim.scan.ScanFailureWriter,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {
    private val at = Instant.parse("2026-11-18T09:30:00Z")

    private fun seat(tenantId: UUID, local: String): UUID = seats.upsertAll(tenantId, listOf(GoogleUser(
        id = "g-$local", primaryEmail = "$local@x.test", suspended = false, archived = false, orgUnitPath = "/",
        creationTime = Instant.parse("2024-01-01T00:00:00Z"), lastLoginTime = null,
    ))).values.single()

    private fun count(table: String, tenantId: UUID) =
        jdbc.sql("select count(*) from $table where tenant_id = ?").param(tenantId).query(Int::class.java).single()

    private val mail = MailDnsRecord(
        "x.test", true, null, at, MxStatus.GOOGLE, SpfStatus.GOOGLE, DmarcStatus.MONITOR, "none", "x.test", DkimStatus.NOT_AT_DEFAULT,
        mapOf("spf" to listOf("v=spf1 include:_spf.google.com ~all"), "mx" to listOf("smtp.google.com")),
    )
    private val report = CustomerReportRecord(
        ReadState.READ, LocalDate.of(2026, 11, 17), null, 10, 3, 2, AppsState.READ, LocalDate.of(2026, 11, 16), null, true,
    )

    @Test
    fun `admin facts round trip, and a state that keeps nothing keeps nothing`() {
        val t = tenants.create("C-hx-1", "hx-1.test").id
        val (a, b, c) = listOf(seat(t, "a"), seat(t, "b"), seat(t, "c"))
        val j = jobs.create(t, 90).id
        admins.save(t, j, AdminAccountScanRecord(true, null, adminsOverCap = 2, superAdminsOverCap = 1), listOf(
            AdminAccountFact(a, SignInState.PARTIAL, listOf("passkey", "idv_preregistered_phone", "passkey"), at, RecoveryState.READ, true, false),
            // UNREAD: whatever the caller passed, no method, time or recovery value is kept.
            AdminAccountFact(b, SignInState.UNREAD, listOf("password"), at, RecoveryState.UNREAD, true, true),
            AdminAccountFact(c, null, emptyList(), null, null, null, null),
        ))

        assertThat(admins.scan(t, j)).isEqualTo(AdminAccountScanRecord(true, null, 2, 1))
        val facts = admins.facts(t, j)
        assertThat(facts[a]).isEqualTo(AdminAccountFact(a, SignInState.PARTIAL, listOf("idv_preregistered_phone", "passkey"), at, RecoveryState.READ, true, false))
        assertThat(facts[b]).isEqualTo(AdminAccountFact(b, SignInState.UNREAD, emptyList(), null, RecoveryState.UNREAD, null, null))
        assertThat(facts[c]).isEqualTo(AdminAccountFact(c, null, emptyList(), null, null, null, null))
    }

    @Test
    fun `the table refuses a recovery value or a method kept without a read, and an unknown state`() {
        val t = tenants.create("C-hx-2", "hx-2.test").id
        val a = seat(t, "a")
        val j = jobs.create(t, 90).id
        admins.save(t, j, AdminAccountScanRecord(true, null), emptyList())
        fun insert(signIn: String?, methods: String, recovery: String?, email: Boolean?) = jdbc.sql(
            """insert into admin_account_fact (scan_job_id, seat_id, tenant_id, sign_in_state, sign_in_methods, recovery_state, recovery_email_set, recovery_phone_set)
               values (?, ?, ?, ?, ?::text[], ?, ?, ?)""",
        ).params(j, a, t, signIn, methods, recovery, email, email).update()

        assertThatThrownBy { insert("UNREAD", "{passkey}", null, null) }.hasMessageContaining("admin_account_fact_methods_ck")
        assertThatThrownBy { insert(null, "{}", "UNREAD", true) }.hasMessageContaining("admin_account_fact_recovery_values_ck")
        assertThatThrownBy { insert(null, "{}", "READ", null) }.hasMessageContaining("admin_account_fact_recovery_values_ck")
        assertThatThrownBy { insert("SEEN", "{}", null, null) }.hasMessageContaining("admin_account_fact_sign_in_ck")
    }

    @Test
    fun `mail DNS and the customer report round trip, apps highest first and cut to 500`() {
        val t = tenants.create("C-hx-3", "hx-3.test").id
        val j = jobs.create(t, 90).id
        dns.save(t, j, mail)
        val apps = (1..600).map { AuthorizedAppRow(if (it == 600) "x".repeat(250) else "App $it", it) } + AuthorizedAppRow(null, 0)
        reports.save(t, j, report, apps)

        assertThat(dns.find(t, j)).isEqualTo(mail)
        assertThat(reports.find(t, j)).isEqualTo(report)
        val kept = reports.apps(t, j)
        assertThat(kept).hasSize(500)
        assertThat(kept.first()).isEqualTo(AuthorizedAppRow("x".repeat(200), 600))
        assertThat(kept.map { it.users }).isSortedAccordingTo(compareByDescending { it })
    }

    @Test
    fun `an unread customer report and an unrun DNS check are stored as unknown, never as none`() {
        val t = tenants.create("C-hx-4", "hx-4.test").id
        val j = jobs.create(t, 90).id
        dns.save(t, j, MailDnsRecord(null, false, "MAIL_DNS_STAGE_ERROR", null, null, null, null, null, null, null))
        reports.save(t, j, CustomerReportRecord.unread("CUSTOMER_REPORT_STAGE_ERROR"), emptyList())

        assertThat(dns.find(t, j)!!.mx).isNull()
        assertThat(reports.find(t, j)!!.appsState).isEqualTo(AppsState.UNREAD)
        assertThat(reports.find(t, j)!!.bandsState).isEqualTo(ReadState.UNREAD)
        assertThat(reports.apps(t, j)).isEmpty()
    }

    @Test
    fun `the strength columns and strength_read round trip, null staying unknown`() {
        val t = tenants.create("C-hx-5", "hx-5.test").id
        val (a, b) = listOf(seat(t, "a"), seat(t, "b"))
        val j = jobs.create(t, 90).id
        fun seatRow(id: UUID) = SeatHygiene(id, true, true, null, 1, 0, null, null, null, null, null)
        hygiene.save(t, j, HygieneScanRecord(true, null, LocalDate.of(2026, 11, 17), strengthRead = true), listOf(
            seatRow(a).copy(twoSvProtected = true, passkeysEnrolled = 1, securityKeys = 0), seatRow(b),
        ))

        assertThat(hygiene.scan(t, j)!!.strengthRead).isTrue()
        val stored = hygiene.seats(t, j).associateBy { it.seatId }
        assertThat(listOf(stored[a]!!.twoSvProtected, stored[a]!!.passkeysEnrolled, stored[a]!!.securityKeys)).containsExactly(true, 1, 0)
        assertThat(listOf(stored[b]!!.twoSvProtected, stored[b]!!.passkeysEnrolled, stored[b]!!.securityKeys)).containsOnlyNulls()
    }

    @Test
    fun `another tenant reads none of it`() {
        val t = tenants.create("C-hx-6", "hx-6.test").id
        val other = tenants.create("C-hx-6b", "hx-6b.test").id
        val a = seat(t, "a")
        val j = jobs.create(t, 90).id
        admins.save(t, j, AdminAccountScanRecord(true, null), listOf(AdminAccountFact(a, SignInState.READ, listOf("passkey"), null, null, null, null)))
        dns.save(t, j, mail)
        reports.save(t, j, report, listOf(AuthorizedAppRow("App", 3)))

        assertThat(admins.scan(other, j)).isNull()
        assertThat(admins.facts(other, j)).isEmpty()
        assertThat(dns.find(other, j)).isNull()
        assertThat(reports.find(other, j)).isNull()
        assertThat(reports.apps(other, j)).isEmpty()
        // And a save under the wrong tenant is refused by the job lock, never written beside another tenant's scan.
        assertThatThrownBy { dns.save(other, j, mail) }.isInstanceOf(JobNoLongerInFlightException::class.java)
    }

    @Test
    fun `disconnect removes every row, and a scan failed while finishing loses its reads`() {
        val t = tenants.create("C-hx-7", "hx-7.test").id
        val a = seat(t, "a")
        fun fill(j: UUID) {
            admins.save(t, j, AdminAccountScanRecord(true, null), listOf(AdminAccountFact(a, SignInState.READ, listOf("passkey"), null, null, null, null)))
            dns.save(t, j, mail)
            reports.save(t, j, report, listOf(AuthorizedAppRow("App", 3)))
        }
        val failed = jobs.create(t, 90).id
        fill(failed)
        assertThat(failures.failAndClear(t, failed, "SCAN_ERROR", null)).isTrue()
        val tables = listOf("admin_account_scan", "admin_account_fact", "mail_dns_scan", "customer_report_scan", "authorized_app")
        assertThat(tables.map { count(it, t) }).containsOnly(0)

        fill(jobs.create(t, 90).id)
        assertThat(tables.map { count(it, t) }).containsOnly(1)
        tenants.delete(t)
        assertThat(tables.map { count(it, t) }).containsOnly(0)
    }
}
