package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID
import javax.sql.DataSource

/**
 * V35 on rows that exist: an email queued before the column can name seats, and without the backfill it would go out with
 * the names after the admin switched them off, up to a week later. Run in a schema of its own, from V34.
 */
class AgentMessageNamesBackfillTest : PostgresTestBase() {
    @Autowired lateinit var dataSource: DataSource
    @Autowired lateinit var shared: JdbcClient

    private val schema = "v35_backfill"

    private fun flyway(target: String) = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
        .locations("classpath:db/migration").target(target).load()

    private fun tenant(tag: String, setting: String): UUID {
        val id = UUID.randomUUID()
        shared.sql("insert into $schema.tenant (id, google_customer_id, primary_domain) values (?, ?, ?)").params(id, "C-$tag", "$tag.test").update()
        shared.sql("update $schema.tenant set $setting where id = ?").param(id).update()
        return id
    }

    private fun message(tenant: UUID, tag: String, sent: Boolean): UUID {
        val id = UUID.randomUUID()
        shared.sql(
            """insert into $schema.agent_message (id, tenant_id, routine_kind, period_key, recipient, message_id, subject, facts, rendered_text, rendered_html, written_by, sent_at)
               values (?, ?, 'WEEKLY_BRIEFING', ?, 'admin@x.test', ?, 's', '{}'::jsonb, 't', 'h', 'TEMPLATE', ${if (sent) "now()" else "null"})""",
        ).params(id, tenant, tag, "<$tag@x.test>").update()
        return id
    }

    private fun namesSeats(id: UUID) =
        shared.sql("select names_seats from $schema.agent_message where id = ?").param(id).query(Boolean::class.java).single()

    @Test
    fun `an unsent message of a domain that has had names on is marked, and nothing else`() {
        shared.sql("drop schema if exists $schema cascade").update()
        try {
            flyway("34").migrate()
            val on = tenant("names-on", "names_in_email = true, names_in_email_set_at = now()")
            val offSince = tenant("names-off-since", "names_in_email = false, names_in_email_set_at = now()")
            val never = tenant("names-never", "names_in_email = false")
            val unsentOn = message(on, "unsent-on", sent = false)
            val sentOn = message(on, "sent-on", sent = true)
            val unsentOff = message(offSince, "unsent-off", sent = false)
            val unsentNever = message(never, "unsent-never", sent = false)

            flyway("35").migrate()

            assertThat(namesSeats(unsentOn)).isTrue()
            assertThat(namesSeats(unsentOff)).describedAs("queued while on, switched off since: exactly the email that must lose the names").isTrue()
            assertThat(namesSeats(sentOn)).isFalse()
            assertThat(namesSeats(unsentNever)).isFalse()
        } finally {
            shared.sql("drop schema if exists $schema cascade").update()
        }
    }
}
