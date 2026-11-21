package com.licencereclaim.scan

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The daily read's Google, per tenant: what it answers, and every window it was asked for. */
class FakePollClients : AdminLogPollClientFactory {
    val listings = ConcurrentHashMap<UUID, AdminLogListing>()
    val asked = CopyOnWriteArrayList<Pair<UUID, Map<AdminLogGroup, Instant>>>()
    val failing = ConcurrentHashMap.newKeySet<UUID>()
    /** Each read waits on this, when set, so a test can hold a read in progress. */
    @Volatile var gate: java.util.concurrent.CountDownLatch? = null
    /** Each read's thread, by name. */
    val threads = CopyOnWriteArrayList<String>()
    /** Run inside each read, before it answers: what happens at Google's end while it reads. */
    @Volatile var during: ((UUID) -> Unit)? = null

    override fun clientFor(tenant: Tenant, baseJob: ScanJob): GoogleWorkspaceClient {
        if (tenant.id in failing) error("the client for ${tenant.id} cannot be built")
        val listing = listings[tenant.id] ?: AdminLogListing.allRead(emptyList())
        val fake = FakeGoogleWorkspaceClient(emptyList(), emptyList(), emptyMap(), adminLog = listing)
        return object : GoogleWorkspaceClient by fake {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>): AdminLogListing {
                asked += tenant.id to since
                threads += Thread.currentThread().name
                gate?.await(10, java.util.concurrent.TimeUnit.SECONDS)
                during?.invoke(tenant.id)
                return fake.getAdminLogEvents(since)
            }
        }
    }

    fun reset() { listings.clear(); asked.clear(); failing.clear(); gate = null; threads.clear(); during = null }
}

@TestConfiguration
class FakePollClientsConfig {
    @Bean @Primary
    fun fakePollClients() = FakePollClients()
}

/** The agent on and `ADMIN_LOG_POLL_ENABLED` on, with a fake Google for the daily read: one shared context. */
@TestPropertySource(properties = ["licencereclaim.admin-log-poll.enabled=true"])
@Import(FakePollClientsConfig::class)
abstract class AdminLogPollTestBase : AgentTestBase() {
    @Autowired protected lateinit var pollClients: FakePollClients
    @Autowired protected lateinit var poller: AdminLogPoller
    @Autowired protected lateinit var credentials: CredentialRepository
    @Autowired protected lateinit var pollRows: com.licencereclaim.persistence.AdminLogPollRepository
    @Autowired protected lateinit var alertService: com.licencereclaim.agent.AdminAlertService

    /** A poller whose clock reads [at]: the read's own time is the sweep's in these tests. */
    protected fun pollerAt(at: Instant, maxPerSweep: Int = 20) = AdminLogPoller(
        com.licencereclaim.adminlog.AdminLogPollProperties(enabled = true, maxPerSweep = maxPerSweep), tenants, jobs, credentials, seats, pollRows,
        pollClients, alertService, clock = java.time.Clock.fixed(at, java.time.ZoneOffset.UTC),
    )

    /** One sweep at [now], read at [now]. */
    protected fun runPoll(now: Instant) = pollerAt(now).runDue(now)

    protected val berlin: ZoneId = ZoneId.of("Europe/Berlin")

    @BeforeEach
    fun resetPollClients() = pollClients.reset()

    /** Tomorrow at [hour] in Berlin: after every scan the test ran, and well inside the 14 days a scan stays fresh. */
    protected fun tomorrowAt(hour: Int, plusDays: Long = 1): Instant =
        LocalDate.now(berlin).plusDays(plusDays).atTime(hour, 0).atZone(berlin).toInstant()

    /** A fixture scan for a connected tenant holding the audit scope, as a paid domain with monitoring on. */
    protected fun connectedScan(tag: String, scopes: List<String> = OAuthScopes.SENSITIVE): Pair<UUID, UUID> {
        val (t, j) = runFixtureScan(tag)
        credentials.save(t, "admin@fixture.example", "refresh-$tag", scopes)
        return t to j
    }

    protected fun event(name: String, at: Instant, user: String? = null, actor: String? = "admin-0@fixture.example", caller: String = "USER", q: String = name, renamedTo: String? = null) =
        AdminLogEvent("${at}|$q|$name|0", name, AdminLogEvents.group(name)!!, at, actor, caller, user, null, renamedTo)
}
