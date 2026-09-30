package com.licencereclaim.persistence

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Rolling deploys (docs/superpowers/plans/2026-09-30-ci-cd.md): for a minute or two the old and
 * the new release run side by side, and Flyway migrates as soon as the new task starts -- so the
 * old release runs against the NEW schema. A migration that drops, renames or tightens anything
 * the old release still reads breaks production mid-deploy, and the deployment circuit breaker
 * cannot undo a migration.
 *
 * So every migration after [LAST_BEFORE_ROLLING_DEPLOYS] must be additive ("expand"). Removing
 * something is a second, later migration ("contract"), shipped only once no running release
 * reads it, and it says so with [CONTRACT_MARKER] and a reason.
 */
class MigrationSafetyTest {

    private val migrations = File("src/main/resources/db/migration")

    @Test
    fun `a migration after rolling deploys began never breaks the release still running`() {
        val files = migrations.listFiles { f -> f.name.matches(VERSIONED) }!!.toList()
        assertThat(files).describedAs("guard the guard: the migrations were found").hasSizeGreaterThanOrEqualTo(13)

        val offending = files
            .filter { version(it) > LAST_BEFORE_ROLLING_DEPLOYS }
            .filterNot { it.readText().contains(CONTRACT_MARKER) }
            .flatMap { file ->
                val sql = withoutComments(file.readText())
                DESTRUCTIVE.filter { it.containsMatchIn(sql) }.map { "${file.name}: ${it.pattern}" }
            }
        assertThat(offending)
            .describedAs("expand only -- a contract step needs its own later migration marked '$CONTRACT_MARKER <reason>'")
            .isEmpty()
    }

    /** The patterns must catch what they name; a guard that matches nothing passes forever. */
    @Test
    fun `the destructive patterns catch every shape they are there for, and not an additive one`() {
        listOf(
            "drop table seat;",
            "ALTER TABLE seat DROP COLUMN email;",
            "alter table seat rename column email to primary_email;",
            "alter table seat rename to seats;",
            "alter table seat alter column email type varchar(10);",
            "alter table seat alter column email set data type text;",
            "alter table seat alter column email set not null;",
        ).forEach { sql -> assertThat(DESTRUCTIVE.any { it.containsMatchIn(sql) }).describedAs(sql).isTrue() }

        listOf(
            "alter table seat add column nickname text;",
            "create index seat_email_idx on seat (email);",
            "alter table seat alter column email drop not null;",
        ).forEach { sql -> assertThat(DESTRUCTIVE.any { it.containsMatchIn(sql) }).describedAs(sql).isFalse() }
    }

    @Test
    fun `a commented-out statement is not a statement`() {
        assertThat(withoutComments("-- drop table seat;\n/* drop column x */ select 1;")).doesNotContain("drop")
    }

    private fun version(file: File): Int = VERSIONED.matchEntire(file.name)!!.groupValues[1].toInt()

    private fun withoutComments(sql: String): String =
        sql.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("--[^\n]*"), " ")

    companion object {
        /** V13 is the last migration shipped before CI/CD; history before it is not re-judged. */
        const val LAST_BEFORE_ROLLING_DEPLOYS = 13
        const val CONTRACT_MARKER = "-- contract-migration:"
        private val VERSIONED = Regex("V(\\d+)__.+\\.sql")
        private val DESTRUCTIVE = listOf(
            "drop\\s+table",
            "drop\\s+column",
            "rename\\s+column",
            "rename\\s+to",
            "alter\\s+column\\s+\\S+\\s+(set\\s+data\\s+)?type",
            "alter\\s+column\\s+\\S+\\s+set\\s+not\\s+null",
        ).map { Regex(it, RegexOption.IGNORE_CASE) }
    }
}
