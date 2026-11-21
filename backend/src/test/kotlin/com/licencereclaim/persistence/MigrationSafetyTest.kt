package com.licencereclaim.persistence

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Rolling deploys (README.md, "Database migrations and rolling deploys"): for a minute or two the old and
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
        val sqlFiles = migrations.listFiles { f -> f.name.endsWith(".sql") }!!.toList()
        // A name this guard cannot read would otherwise be skipped, never checked.
        assertThat(sqlFiles.filter { versionOf(it.name) == null }.map { it.name })
            .describedAs("migrations must be named V<version>__<description>.sql")
            .isEmpty()
        assertThat(sqlFiles).describedAs("guard the guard: the migrations were found").hasSizeGreaterThanOrEqualTo(13)

        val offending = sqlFiles
            .filter { version(it) > LAST_BEFORE_ROLLING_DEPLOYS }
            .filterNot { isContractMigration(it.readText()) }
            .flatMap { file ->
                val sql = withoutChecksOnNewColumns(withoutReplacedChecks(withoutNewTableUniqueIndexes(withoutComments(file.readText()))))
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
            // Postgres lets COLUMN be left out (final review):
            "ALTER TABLE seat DROP email;",
            "alter table seat drop if exists email;",
            "ALTER TABLE seat ALTER email TYPE text;",
            "alter table seat alter email set not null;",
            // Other things the release still running can trip over:
            "drop view seat_summary;",
            "drop function price_of(text);",
            "drop type seat_state;",
            "truncate seat_activity;",
            "alter table seat add constraint seat_email_uk unique (primary_email);",
            "create unique index seat_email_uk on seat (primary_email);",
            "alter table seat add column tier text not null;",
        ).forEach { sql -> assertThat(DESTRUCTIVE.any { it.containsMatchIn(sql) }).describedAs(sql).isTrue() }

        listOf(
            "alter table seat add column nickname text;",
            "create index seat_email_idx on seat (email);",
            "alter table seat alter column email drop not null;",
            "alter table seat alter email drop not null;",
            "alter table seat drop constraint seat_email_uk;",
            "alter table seat alter column email drop default;",
            "alter table seat add column tier text not null default 'basic';",
            "create table seat_note (id uuid primary key, seat_id uuid not null references seat(id));",
            "drop index if exists seat_email_idx;",
        ).forEach { sql -> assertThat(DESTRUCTIVE.any { it.containsMatchIn(sql) }).describedAs(sql).isFalse() }
    }

    @Test
    fun `a unique index is additive only on a table the same migration creates`() {
        val fresh = "create table note (id uuid primary key, k text);\ncreate unique index note_k_idx on note (k) where k is not null;"
        val existing = "create table note (id uuid primary key);\ncreate unique index seat_email_uk on seat (primary_email);"
        assertThat(DESTRUCTIVE.any { it.containsMatchIn(withoutNewTableUniqueIndexes(fresh)) }).isFalse()
        assertThat(DESTRUCTIVE.any { it.containsMatchIn(withoutNewTableUniqueIndexes(existing)) }).isTrue()
    }

    /**
     * Ruling 438: a check constraint dropped and added again under its own name on the same table, in one file, is a replaced
     * check (V44 widens `admin_log_event_group_ck` by one group). Any other `add constraint` still counts, a unique or a foreign
     * key re-added included, and so does a check added under a name the file did not drop.
     */
    @Test
    fun `a check constraint replaced under its own name is additive, and nothing else that adds a constraint is`() {
        val replaced = "alter table t drop constraint t_ck;\nalter table t add constraint t_ck check (g in ('A', 'B'));"
        val fresh = "alter table t add constraint t_ck check (g in ('A'));"
        val otherName = "alter table t drop constraint t_ck;\nalter table t add constraint t_other_ck check (g in ('A'));"
        val otherTable = "alter table t drop constraint t_ck;\nalter table u add constraint t_ck check (g in ('A'));"
        val unique = "alter table t drop constraint t_uk;\nalter table t add constraint t_uk unique (g);"
        assertThat(DESTRUCTIVE.any { it.containsMatchIn(withoutReplacedChecks(replaced)) }).isFalse()
        listOf(fresh, otherName, otherTable, unique).forEach { sql ->
            assertThat(DESTRUCTIVE.any { it.containsMatchIn(withoutReplacedChecks(sql)) }).describedAs(sql).isTrue()
        }
    }

    /**
     * Ruling 623: a check that names only columns the same file adds, and that one of its top-level `or` branches satisfies when
     * those columns are null (`a is null and b is null`), is additive: the release still running never writes them, so every row it
     * writes passes. Anything else that adds a check still counts.
     */
    @Test
    fun `a check on columns the same file adds, true while they are null, is additive, and no other check is`() {
        val v47 = """alter table t add column a date, add column b timestamptz, add column c timestamptz,
            add constraint t_ck check ((a is null and b is null and c is null) or (a is not null and b is not null and c > b));"""
        val separate = "alter table t add column a date;\nalter table t add column b date;\nalter table t add constraint t_ck check (a is null or a < b);"
        assertThat(DESTRUCTIVE.any { it.containsMatchIn(withoutChecksOnNewColumns(v47)) }).isFalse()
        assertThat(DESTRUCTIVE.any { it.containsMatchIn(withoutChecksOnNewColumns(separate)) }).isFalse()
        listOf(
            // False while the new column is null: every insert of the running release fails.
            "alter table t add column a date, add constraint t_ck check (a is not null);",
            "alter table t add column a date, add constraint t_ck check ((a is not null) or (a > now()));",
            // Names a column the running release writes.
            "alter table t add column a date, add constraint t_ck check (a is null or b > 0);",
            "alter table t add constraint t_ck check (a is null or a > 0);",
            // The column is added to another table.
            "alter table u add column a date;\nalter table t add constraint t_ck check (a is null);",
            // A null branch that is not a branch of the top-level `or`.
            "alter table t add column a date, add column b date, add constraint t_ck check ((a is null or b is null) and b is not null);",
            // A literal is not read: refused rather than guessed at.
            "alter table t add column a text, add constraint t_ck check (a is null or a = 'x');",
            // Not a check.
            "alter table t add column a date, add constraint t_uk unique (a);",
            // Review fix (ruling 646): a column with a default or a generated value is not null for the running release's rows.
            "alter table t add column a date default now(), add constraint t_ck check (a is null);",
            "alter table t add column a numeric(10,2) default 0, add constraint t_ck check (a is null);",
            "alter table t add column a date generated always as (null) stored, add constraint t_ck check (a is null);",
            // A column that may already exist, with values the running release wrote.
            "alter table t add column if not exists a date, add constraint t_ck check (a is null);",
            // A schema-qualified table: refused, never matched by its schema's name.
            "alter table s.t add column a date, add constraint t_ck check (a is null);",
            "alter table s.t add column a date;\nalter table s.u add constraint u_ck check (a is null);",
            "alter table only t add column a date;\nalter table only u add constraint u_ck check (a is null);",
        ).forEach { sql -> assertThat(DESTRUCTIVE.any { it.containsMatchIn(withoutChecksOnNewColumns(sql)) }).describedAs(sql).isTrue() }
    }

    /** A file the guard cannot read the version of used to be skipped, never checked. */
    @Test
    fun `every Flyway-legal versioned name is read, and any other sql file fails instead of being skipped`() {
        assertThat(versionOf("V14__add_note.sql")).isEqualTo(14)
        assertThat(versionOf("V14.1__add_note.sql")).isEqualTo(14)
        assertThat(versionOf("V14_1__add_note.sql")).isEqualTo(14)
        assertThat(versionOf("R__seat_view.sql")).isNull()
        assertThat(versionOf("v14__lowercase.sql")).isNull()
    }

    @Test
    fun `the contract marker exempts a file only with a reason after it`() {
        assertThat(isContractMigration("-- contract-migration: v0.4 stopped reading seat.email\ndrop ...")).isTrue()
        assertThat(isContractMigration("-- contract-migration:\ndrop ...")).isFalse()
        assertThat(isContractMigration("-- contract-migration:   \ndrop ...")).isFalse()
        assertThat(isContractMigration("drop ...")).isFalse()
    }

    @Test
    fun `a commented-out statement is not a statement`() {
        assertThat(withoutComments("-- drop table seat;\n/* drop column x */ select 1;")).doesNotContain("drop")
    }

    private fun version(file: File): Int = versionOf(file.name)!!

    /** The major version; Flyway also accepts `V14.1__` and `V14_1__`. */
    private fun versionOf(name: String): Int? = VERSIONED.matchEntire(name)?.groupValues?.get(1)?.toInt()

    /** The marker only counts with a reason after it, on the same line. */
    private fun isContractMigration(sql: String): Boolean = CONTRACT_WITH_REASON.containsMatchIn(sql)

    private fun withoutComments(sql: String): String =
        sql.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("--[^\n]*"), " ")

    /**
     * A unique index fails writes the running release makes only if that release can already write
     * the table. On a table created by this same migration it cannot, so such an index is additive;
     * on any other table it still counts as destructive.
     */
    private fun withoutNewTableUniqueIndexes(sql: String): String {
        val created = Regex("create\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?(\\w+)", RegexOption.IGNORE_CASE)
            .findAll(sql).map { it.groupValues[1].lowercase() }.toSet()
        return Regex("create\\s+unique\\s+index\\s+\\w+\\s+on\\s+(\\w+)[^;]*;", RegexOption.IGNORE_CASE)
            .replace(sql) { if (it.groupValues[1].lowercase() in created) " " else it.value }
    }

    /** Ruling 438: removes `alter table T add constraint C check (...)` when the same file earlier drops constraint C of T. */
    private fun withoutReplacedChecks(sql: String): String {
        val dropped = Regex("alter\\s+table\\s+(\\w+)\\s+drop\\s+constraint\\s+(?:if\\s+exists\\s+)?(\\w+)\\s*;", RegexOption.IGNORE_CASE)
            .findAll(sql).map { it.range.first to (it.groupValues[1].lowercase() to it.groupValues[2].lowercase()) }.toList()
        return Regex("alter\\s+table\\s+(\\w+)\\s+add\\s+constraint\\s+(\\w+)\\s+check\\b[^;]*;", RegexOption.IGNORE_CASE).replace(sql) { m ->
            val key = m.groupValues[1].lowercase() to m.groupValues[2].lowercase()
            if (dropped.any { (at, k) -> k == key && at < m.range.first }) " " else m.value
        }
    }

    /**
     * Ruling 623: removes `add constraint C check (...)` on table T when [checkOnNewColumns] holds for it. Ruling 646: a column
     * counts as new only when its own clause has no `default` and no `generated` (either gives the running release's rows a
     * value) and is not `if not exists` (it may already hold values); a schema-qualified table, or `only` / `if exists` before
     * the name, is never exempt, so two tables are never read as one.
     */
    private fun withoutChecksOnNewColumns(sql: String): String {
        val statement = Regex("alter\\s+table\\s+([\\w.]+)\\b[^;]*;", RegexOption.IGNORE_CASE)
        val plain = Regex("\\w+")
        val added = statement.findAll(sql).groupBy({ it.groupValues[1].lowercase() }) { m ->
            Regex("\\badd\\s+column\\s+(if\\s+not\\s+exists\\s+)?(\\w+)", RegexOption.IGNORE_CASE).findAll(m.value).mapNotNull { c ->
                val clause = clauseAfter(m.value, c.range.last + 1)
                val tainted = c.groups[1] != null || Regex("\\b(default|generated)\\b", RegexOption.IGNORE_CASE).containsMatchIn(clause)
                c.groupValues[2].lowercase().takeUnless { tainted }
            }.toList()
        }.filterKeys { plain.matches(it) && it !in setOf("only", "if") }.mapValues { (_, cols) -> cols.flatten().toSet() }
        return statement.replace(sql) { m ->
            val columns = added[m.groupValues[1].lowercase()].orEmpty()
            var text = m.value
            Regex("\\badd\\s+constraint\\s+\\w+\\s+check\\s*\\(", RegexOption.IGNORE_CASE).findAll(m.value).toList().asReversed().forEach { c ->
                val open = c.range.last
                val close = matchingParen(m.value, open) ?: return@forEach
                if (checkOnNewColumns(m.value.substring(open + 1, close), columns)) text = text.replaceRange(c.range.first, close + 1, " ")
            }
            text
        }
    }

    /** Every word of [expr] is one of [columns] or `and`/`or`/`not`/`is`/`null`, and one top-level `or` branch is `x is null and ...`. */
    private fun checkOnNewColumns(expr: String, columns: Set<String>): Boolean {
        val words = Regex("[A-Za-z_][A-Za-z0-9_]*").findAll(expr).map { it.value.lowercase() }.toSet()
        if (expr.contains('\'') || !(words - CHECK_KEYWORDS).all { it in columns }) return false
        return topLevel(unwrap(expr), "or").any { branch ->
            topLevel(unwrap(branch), "and").all { Regex("\\s*(\\w+)\\s+is\\s+null\\s*", RegexOption.IGNORE_CASE).matchEntire(unwrap(it))?.groupValues?.get(1)?.lowercase() in columns }
        }
    }

    /** The rest of an `add column` clause from [from]: up to the next comma or semicolon outside parentheses. */
    private fun clauseAfter(s: String, from: Int): String {
        var depth = 0
        for (i in from until s.length) {
            when (s[i]) {
                '(' -> depth++
                ')' -> depth--
                ',', ';' -> if (depth == 0) return s.substring(from, i)
            }
        }
        return s.substring(from)
    }

        private fun matchingParen(s: String, open: Int): Int? {
        var depth = 0
        for (i in open until s.length) {
            if (s[i] == '(') depth++ else if (s[i] == ')') { depth--; if (depth == 0) return i }
        }
        return null
    }

    /** [s] without parentheses that enclose all of it. */
    private fun unwrap(s: String): String {
        val t = s.trim()
        return if (t.startsWith("(") && matchingParen(t, 0) == t.length - 1) unwrap(t.substring(1, t.length - 1)) else t
    }

    /** [s] split on the word [op] outside any parentheses. */
    private fun topLevel(s: String, op: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        val word = Regex("\\b$op\\b", RegexOption.IGNORE_CASE)
        var i = 0
        while (i < s.length) {
            when (s[i]) {
                '(' -> depth++
                ')' -> depth--
            }
            if (depth == 0) word.matchAt(s, i)?.let { parts += s.substring(start, i); start = i + op.length; i = start - 1 }
            i++
        }
        parts += s.substring(start)
        return parts
    }

    companion object {
        /** V13 is the last migration shipped before CI/CD; history before it is not re-judged. */
        const val LAST_BEFORE_ROLLING_DEPLOYS = 13
        /** Followed by the reason on the same line: why no running release reads what it removes. */
        const val CONTRACT_MARKER = "-- contract-migration:"
        private val VERSIONED = Regex("V(\\d+)(?:[._]\\d+)*__.+\\.sql")
        private val CHECK_KEYWORDS = setOf("and", "or", "not", "is", "null")
        private val CONTRACT_WITH_REASON = Regex(Regex.escape(CONTRACT_MARKER) + "[ \\t]*\\S")
        private val DESTRUCTIVE = listOf(
            // Removing things. Postgres lets `column` be left out, so any drop inside an
            // `alter table` counts, except loosening ones (a constraint, a default, not null).
            "drop\\s+(table|view|materialized\\s+view|function|procedure|type|schema|sequence)\\b",
            "alter\\s+table\\b[^;]*\\bdrop\\b(?!\\s+(constraint|default|not\\s+null)\\b)",
            "\\btruncate\\b",
            // Renaming: the running release still uses the old name.
            "\\brename\\b",
            // Tightening what the running release may write.
            "alter\\s+(column\\s+)?\\S+\\s+(set\\s+data\\s+)?type\\b",
            "alter\\s+(column\\s+)?\\S+\\s+set\\s+not\\s+null",
            "\\badd\\s+constraint\\b",
            "create\\s+unique\\s+index",
            // A new NOT NULL column without a default fails every insert the old release makes.
            "add\\s+(column\\s+)?(if\\s+not\\s+exists\\s+)?[^;,]*\\bnot\\s+null\\b(?![^;,]*\\bdefault\\b)",
        ).map { Regex(it, RegexOption.IGNORE_CASE) }
    }
}
