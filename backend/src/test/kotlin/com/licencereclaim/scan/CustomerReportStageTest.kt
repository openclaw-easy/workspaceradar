package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.AppsState
import com.licencereclaim.google.AuthorizedApp
import com.licencereclaim.google.AuthorizedApps
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.ReadState
import com.licencereclaim.google.StorageBands
import com.licencereclaim.persistence.AuthorizedAppRow
import com.licencereclaim.persistence.CustomerReportRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

/** Spec 2026-11-20 §6, §7: two reads of their own, each walking back on its own; one failing leaves the other. */
class CustomerReportStageTest(
    @Autowired val stage: CustomerReportStage,
    @Autowired val repo: CustomerReportRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
) : PostgresTestBase() {
    private val date = LocalDate.of(2026, 11, 17)

    private class Client(
        private val bands: (LocalDate) -> StorageBands,
        private val apps: (LocalDate) -> AuthorizedApps,
    ) : GoogleWorkspaceClient by FixtureDomain.client {
        val bandDates = mutableListOf<LocalDate>()
        val appDates = mutableListOf<LocalDate>()
        override fun getCustomerStorageBands(date: LocalDate) = bands(date).also { bandDates += date }
        override fun getAuthorizedApps(date: LocalDate) = apps(date).also { appDates += date }
    }

    private fun run(tag: String, client: GoogleWorkspaceClient): Pair<java.util.UUID, java.util.UUID> {
        val t = tenants.create("C-cr-$tag", "cr-$tag.test")
        val job = jobs.create(t.id, 90)
        stage.run(t, job, client, date)
        return t.id to job.id
    }

    @Test
    fun `each read walks back on its own while Google has no data, up to two days`() {
        val client = Client(
            { d -> if (d == date.minusDays(1)) StorageBands(ReadState.READ, d, 40, 5, 2, null) else StorageBands.unavailable("NO_REPORT_DATA", date = d) },
            { d -> AuthorizedApps.unavailable("NO_REPORT_DATA", date = d) },
        )
        val (t, j) = run("walk", client)

        assertThat(client.bandDates).containsExactly(date, date.minusDays(1))
        assertThat(client.appDates).containsExactly(date, date.minusDays(1), date.minusDays(2))
        val r = repo.find(t, j)!!
        assertThat(r.bandsState).isEqualTo(ReadState.READ)
        assertThat(r.bandsReportDate).isEqualTo(date.minusDays(1))
        assertThat(listOf(r.usersQuotaLt50, r.usersQuota50To80, r.usersQuotaGe80)).containsExactly(40, 5, 2)
        assertThat(r.appsState).isEqualTo(AppsState.UNREAD)
        assertThat(r.appsUnavailableReason).isEqualTo("NO_REPORT_DATA")
    }

    @Test
    fun `a refused bands read leaves the app list, and a refusal is not walked back`() {
        val client = Client(
            { d -> StorageBands.unavailable("HTTP_400", ReadState.NOT_READABLE, d) },
            { d -> AuthorizedApps(AppsState.READ, d, listOf(AuthorizedApp("Zoom", 12), AuthorizedApp(null, 1)), true, null) },
        )
        val (t, j) = run("one-fails", client)

        assertThat(client.bandDates).containsExactly(date)
        val r = repo.find(t, j)!!
        assertThat(r.bandsState).isEqualTo(ReadState.NOT_READABLE)
        assertThat(r.appsState).isEqualTo(AppsState.READ)
        assertThat(r.appsTruncated).isTrue()
        assertThat(repo.apps(t, j)).containsExactly(AuthorizedAppRow("Zoom", 12), AuthorizedAppRow(null, 1))
    }

    @Test
    fun `a client that throws on one read costs that read only`() {
        val client = Client(
            { throw IllegalStateException("a client breaking its never-throws contract") },
            { d -> AuthorizedApps(AppsState.NONE_LISTED, d, emptyList(), false, null) },
        )
        val (t, j) = run("throws", client)

        val r = repo.find(t, j)!!
        assertThat(r.bandsState).isEqualTo(ReadState.UNREAD)
        assertThat(r.appsState).isEqualTo(AppsState.NONE_LISTED)
    }

    @Test
    fun `a client that cannot ask records both unread`() {
        val (t, j) = run("default", object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getCustomerStorageBands(date: LocalDate) = StorageBands.unavailable("NOT_SUPPORTED")
            override fun getAuthorizedApps(date: LocalDate) = AuthorizedApps.unavailable("NOT_SUPPORTED")
        })
        val r = repo.find(t, j)!!
        assertThat(r.bandsState).isEqualTo(ReadState.UNREAD)
        assertThat(r.appsState).isEqualTo(AppsState.UNREAD)
    }
}
