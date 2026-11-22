package com.licencereclaim

import org.junit.jupiter.api.AfterEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer

/**
 * A Postgres container shared for the JVM's life (started once, in the companion
 * object) with the schema Flyway-migrated once per Spring context. Table contents
 * are truncated after every test, so tests get a clean-data, not a clean-schema,
 * slate — the migration itself is not re-run between tests.
 */
@SpringBootTest
abstract class PostgresTestBase {
    @Autowired
    private lateinit var jdbc: JdbcClient

    @AfterEach
    fun truncateAll() {
        val tables = jdbc.sql(
            """select table_name from information_schema.tables
               where table_schema = 'public' and table_name <> 'flyway_schema_history'""",
        ).query(String::class.java).list()
        if (tables.isNotEmpty()) {
            jdbc.sql("truncate table ${tables.joinToString(", ")} restart identity cascade").update()
        }
    }

    companion object {
        @JvmStatic
        protected val postgres: PostgreSQLContainer<*> =
            // max_connections raised: every distinct test configuration is one more cached Spring
            // context, each with its own pool, and the default 100 ran out once billing added one.
            // Raised again to 600 when the wave-2 features (alerts, groups, phones) each added their own gated contexts (2026-11-22).
            PostgreSQLContainer("postgres:16-alpine").withCommand("postgres", "-c", "max_connections=600").apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
            // Task 10 onwards needs a cipher bean for the OAuth refresh-token column;
            // Task 9 owns PostgresTestBase, so it owns registering this key. See task-9 brief amendment.
            registry.add("licencereclaim.token-key") { java.util.Base64.getEncoder().encodeToString(ByteArray(32)) }
            // application.yml has no default for it (audit B17); no test sends anyone to Google.
            registry.add("licencereclaim.oauth.redirect-uri") { "http://localhost/oauth2/callback" }
            // The scheduled action sweep OFF for the suite (a day away). Every cached context with actions on has one, all
            // over this one database, and it runs a test's approvals on its own thread beside the test: "the 51st action"
            // once saw 25 of its 50, the sweep having run the rest. Tests that want a sweep call `runDue` themselves.
            registry.add("agent.action-sweep-interval-ms") { "86400000" }
            // The stale-job sweep OFF for the suite too (ruling 489): a context's sweep failed MonitoringSchedulerTest's backdated
            // "busy" job beside the test, so that tenant became due. StaleJobReaperTest calls the sweep itself.
            registry.add("licencereclaim.stale-job-sweep-interval-ms") { "86400000" }
            // The agent hook's recovery sweep OFF for the suite too (ruling 571): it would reconcile a test's unmarked scan on its
            // own thread beside the test. HookRecoverySweepTest calls `recover` itself.
            registry.add("agent.hook-recovery-interval-ms") { "86400000" }
            // The daily admin-log read's sweep OFF for the suite too: tests that want it call `AdminLogPoller.runDue` themselves.
            registry.add("licencereclaim.admin-log-poll.sweep-interval-ms") { "86400000" }
            // Startup list-price seeding OFF for the suite. Two reasons, both about honesty of
            // test results rather than convenience: this base class truncates every table after
            // each test, so seeded rows would exist for some tests and not others depending on
            // ordering; and the fixture domain seeds its OWN prices for the same real SKU ids
            // under `source = "fixture"`, so a second row per SKU would make the 916.90 EUR
            // expectation depend on the price tie-break rather than on the fixture.
            // ListPriceSeederTest drives the seeder explicitly instead.
            registry.add("licencereclaim.list-prices.seed-on-startup") { "false" }
        }
    }
}
