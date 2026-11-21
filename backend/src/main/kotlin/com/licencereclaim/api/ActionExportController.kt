package com.licencereclaim.api

import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.ActionText
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/** One action as the export writes it: what Activity's list and Details show, minus Google's bodies (ruling 427). */
data class ActionCsvRow(
    val startedAt: Instant,
    val finishedAt: Instant?,
    val action: String,
    val account: String?,
    val licence: String?,
    val monthlyMinor: Long?,
    val currency: Currency?,
    val outcome: ActionOutcome,
    val reason: String?,
    val approvedBy: String?,
    val approvedAt: Instant?,
    val precheckStatus: Int?,
    val writeStatus: Int?,
    val undoOfActionId: UUID?,
    val undoneByActionId: UUID?,
    val actionId: UUID,
    val proposalId: UUID,
    /** Scheduled actions spec §5.4: the date it was scheduled for, ISO; empty when it was not. */
    val scheduledFor: LocalDate? = null,
)

/**
 * Spec 2026-11-20 §5, ruling 428: the action log as a file a spreadsheet opens without an import wizard. UTF-8 with a BOM,
 * CRLF line ends, UTC times to the second, decimal amounts. Every field, the header line too, goes through [csvEscape]
 * (formula prefixes, then RFC 4180 quoting): an address, a reason or a name could start with `=`. Pure.
 */
object ActionCsv {
    const val BOM = "\uFEFF"
    const val CRLF = "\r\n"
    val COLUMNS = listOf(
        "started_at", "finished_at", "action", "account", "licence", "monthly_amount", "currency", "outcome", "reason", "approved_by",
        "approved_at", "google_precheck_status", "google_write_status", "undo_of_action_id", "undone_by_action_id", "action_id", "proposal_id",
        // Scheduled actions spec §5.4: always the last column, so a spreadsheet built on the earlier file keeps its columns.
        "scheduled_for",
    )

    fun render(domain: String, exportedAt: Instant, rows: List<ActionCsvRow>, total: Int): String = buildString {
        append(BOM)
        append(csvEscape(header(domain, exportedAt))).append(CRLF)
        append(line(COLUMNS)).append(CRLF)
        rows.forEach { append(line(fields(it))).append(CRLF) }
        if (total > rows.size) append(csvEscape("# truncated: the newest ${rows.size} of $total actions")).append(CRLF)
    }

    /** Spec §5, verbatim. The domain is the tenant's own; line breaks are dropped so it cannot start a row. */
    fun header(domain: String, exportedAt: Instant) =
        "# WorkspaceRadar action log for ${domain.replace(Regex("[\\r\\n]"), "")}, exported ${time(exportedAt)}. " +
            "Google's full request and response for each action are under Activity > Actions > Details."

    fun fields(r: ActionCsvRow): List<String> = listOf(
        time(r.startedAt), r.finishedAt?.let(::time).orEmpty(), r.action, r.account.orEmpty(), r.licence.orEmpty(),
        r.monthlyMinor?.let(::decimal).orEmpty(), r.currency?.name.orEmpty(), r.outcome.name, r.reason.orEmpty(), r.approvedBy.orEmpty(),
        r.approvedAt?.let(::time).orEmpty(), r.precheckStatus?.toString().orEmpty(), r.writeStatus?.toString().orEmpty(),
        r.undoOfActionId?.toString().orEmpty(), r.undoneByActionId?.toString().orEmpty(), r.actionId.toString(), r.proposalId.toString(),
        r.scheduledFor?.toString().orEmpty(),
    )

    fun line(fields: List<String>): String = fields.joinToString(",") { csvEscape(it) }

    /** ISO-8601, UTC, to the second. */
    fun time(i: Instant): String = i.truncatedTo(ChronoUnit.SECONDS).toString()

    /** Minor units as a decimal, ungrouped: every currency the app knows (EUR, USD, GBP) has two places. Integers only (Rule 3). */
    fun decimal(minor: Long): String {
        // A negative amount is unreachable: a proposal's amount is written from a `Money`, which refuses one. The sign is kept
        // only so that a row edited by hand could never print a wrong figure.
        val sign = if (minor < 0) "-" else ""
        val abs = kotlin.math.abs(minor)
        return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
    }
}

/**
 * `GET /api/v1/agent/actions.csv` (spec 2026-11-20 §5). 401 without a session; 404 when actions are off, as `/actions`; not a
 * paid feature (ruling 426: the domain's own record of changes, as undo is never gated). Every read is `where tenant_id = ?`
 * from the session, and there is no id parameter to cross tenants with. At most [MAX_ROWS], newest first, and the file says
 * when it kept only those.
 */
@RestController
class ActionExportController(
    private val props: AgentProperties,
    private val tenants: TenantRepository,
    private val actions: ActionRepository,
    private val proposals: ProposalRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    @GetMapping("/api/v1/agent/actions.csv")
    fun actionsCsv(http: HttpServletRequest): ResponseEntity<ByteArray> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        if (!props.actionsEnabled) return ResponseEntity.notFound().build()

        val rows = actions.export(tenant.id, MAX_ROWS)
        val total = if (rows.size < MAX_ROWS) rows.size else actions.count(tenant.id)
        val emails = if (rows.isEmpty()) emptyMap() else seats.emails(tenant.id)
        val skuNames = if (rows.isEmpty()) emptyMap() else results.skuNamesForTenant(tenant.id)
        val byProposal = if (rows.isEmpty()) emptyMap() else proposals.byIds(tenant.id, rows.map { it.proposalId }.distinct()).associateBy { it.id }
        val undoneBy = actions.undoneBy(tenant.id, rows.map { it.id })
        val csvRows = rows.map { a ->
            val skuName = a.skuId?.let { skuNames[it] }
            val p = byProposal[a.proposalId]
            ActionCsvRow(
                startedAt = a.startedAt, finishedAt = a.finishedAt, action = ActionText.title(a.kind, skuName, a.outcome, a.reason),
                account = a.subjectId?.let(emails::get), licence = skuName ?: a.skuId, monthlyMinor = p?.monthlyMinor,
                currency = p?.monthlyMinor?.let { p.currency }, outcome = a.outcome, reason = a.reason, approvedBy = a.approvedBy,
                approvedAt = a.approvedAt, precheckStatus = a.precheckStatus, writeStatus = a.writeStatus,
                undoOfActionId = a.undoOfActionId, undoneByActionId = undoneBy[a.id], actionId = a.id, proposalId = a.proposalId,
                scheduledFor = a.scheduledFor,
            )
        }
        val now = clock.instant()
        val body = ActionCsv.render(tenant.primaryDomain, now, csvRows, total)
        val filename = "workspaceradar-actions-${now.atZone(ZoneOffset.UTC).toLocalDate()}.csv"
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8")
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .body(body.toByteArray(StandardCharsets.UTF_8))
    }

    companion object {
        const val MAX_ROWS = 10_000
    }
}
