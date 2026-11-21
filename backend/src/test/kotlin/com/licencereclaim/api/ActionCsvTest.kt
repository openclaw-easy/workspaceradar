package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.money.Currency
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant
import java.util.UUID

/** Spec 2026-11-20 §5, Review Focus 5: the action log file, pure. */
class ActionCsvTest {
    private val at = Instant.parse("2026-11-03T09:30:00.123456Z")
    private val exported = Instant.parse("2026-11-20T08:00:00Z")

    private fun row(text: String = "plain", reason: String? = "HTTP_403", minor: Long? = 1260) = ActionCsvRow(
        startedAt = at, finishedAt = at.plusSeconds(2), action = "Released the $text licence", account = "$text@x.test", licence = text,
        monthlyMinor = minor, currency = minor?.let { Currency.EUR }, outcome = ActionOutcome.DONE, reason = reason, approvedBy = text,
        approvedAt = at.minusSeconds(60), precheckStatus = 200, writeStatus = 204, undoOfActionId = null, undoneByActionId = UUID(0, 2),
        actionId = UUID(0, 3), proposalId = UUID(0, 4),
    )

    @Test
    fun `a header line, the columns in order, decimal amounts, UTC times, CRLF and a BOM`() {
        val csv = ActionCsv.render("example.com", exported, listOf(row()), total = 1)
        assertThat(csv).startsWith("\uFEFF")
        val lines = csv.removePrefix("\uFEFF").split("\r\n")
        assertThat(lines[0]).isEqualTo(
            "\"# WorkspaceRadar action log for example.com, exported 2026-11-20T08:00:00Z. Google's full request and response for each action are under Activity > Actions > Details.\"",
        )
        assertThat(lines[1]).isEqualTo(
            "started_at,finished_at,action,account,licence,monthly_amount,currency,outcome,reason,approved_by,approved_at," +
                "google_precheck_status,google_write_status,undo_of_action_id,undone_by_action_id,action_id,proposal_id,scheduled_for",
        )
        assertThat(lines[2]).isEqualTo(
            "2026-11-03T09:30:00Z,2026-11-03T09:30:02Z,Released the plain licence,plain@x.test,plain,12.60,EUR,DONE,HTTP_403,plain,2026-11-03T09:29:00Z," +
                "200,204,,00000000-0000-0000-0000-000000000002,00000000-0000-0000-0000-000000000003,00000000-0000-0000-0000-000000000004,",
        )
        // Scheduled actions spec §5.4: the last column is the ISO date an approval was scheduled for, empty when it was not.
        assertThat(ActionCsv.render("example.com", exported, listOf(row().copy(scheduledFor = java.time.LocalDate.of(2026, 12, 15))), 1).split("\r\n")[2])
            .endsWith(",00000000-0000-0000-0000-000000000004,2026-12-15")
        assertThat(ActionCsv.COLUMNS.last()).isEqualTo("scheduled_for")
        assertThat(lines.last()).describedAs("every line ends in CRLF").isEmpty()
        assertThat(csv.removePrefix("\uFEFF").replace("\r\n", "")).doesNotContain("\n").doesNotContain("\r")
        assertThat(ActionCsv.render("example.com", exported, listOf(row(minor = 5)), 1).split("\r\n")[2]).contains(",0.05,EUR,")
        assertThat(listOf(0L, 100L, 123456L, -5L).map(ActionCsv::decimal)).containsExactly("0.00", "1.00", "1234.56", "-0.05")
        assertThat(ActionCsv.render("example.com", exported, listOf(row(minor = null)), 1).split("\r\n")[2]).contains(",plain,,,DONE,")
    }

    @Test
    fun `a value starting with a formula character is neutralised in every text column`() {
        for (trigger in listOf("=", "+", "-", "@", "\t", "\r")) {
            val text = "${trigger}cmd|' /C calc'!A0"
            val r = row().copy(action = text, account = text, licence = text, reason = text, approvedBy = text)
            val line = ActionCsv.line(ActionCsv.fields(r))
            val cells = ActionCsv.fields(r).map(::csvEscape)
            assertThat(line).isEqualTo(cells.joinToString(","))
            listOf(2, 3, 4, 8, 9).forEach { i ->
                assertThat(cells[i]).describedAs("column $i for ${trigger.codePointAt(0)}").matches("(?s)^\"?'.*")
            }
        }
    }

    @Test
    fun `a comma, quote or newline in the reason is quoted, and the cap says how many there were`() {
        val r = row(reason = "said \"no\", then\nleft")
        assertThat(ActionCsv.line(ActionCsv.fields(r))).contains(",\"said \"\"no\"\", then\nleft\",")
        val capped = ActionCsv.render("example.com", exported, List(3) { row() }, total = 10_001)
        assertThat(capped.trimEnd().split("\r\n").last()).isEqualTo("# truncated: the newest 3 of 10001 actions")
        assertThat(ActionCsv.render("example.com", exported, List(3) { row() }, total = 3)).doesNotContain("truncated")
        assertThat(ActionCsv.render("example.com", exported, emptyList(), total = 0).removePrefix("\uFEFF").split("\r\n").filter { it.isNotEmpty() })
            .describedAs("no actions: the header line and the column row only").hasSize(2)
    }

    @Test
    fun `the columns are the ones the frontend pins in its fixture, in order`() {
        // Scheduled actions spec §5.4: "The frontend shares the column list through the existing fixture." Read, never written here.
        val fixture = ObjectMapper().readTree(File("../frontend/src/lib/action-titles.fixture.json"))
        assertThat(ActionCsv.COLUMNS).isEqualTo(fixture["csvColumns"].map { it.asText() })
    }
}
