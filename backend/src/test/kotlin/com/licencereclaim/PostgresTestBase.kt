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
            PostgreSQLContainer("postgres:16-alpine").apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
            // Task 10 onwards needs a cipher bean for the OAuth refresh-token column;
            // Task 9 owns PostgresTestBase, so it owns registering this key. See task-9 brief amendment.
            registry.add("licencereclaim.token-key") { java.util.Base64.getEncoder().encodeToString(ByteArray(32)) }
        }
    }
}
