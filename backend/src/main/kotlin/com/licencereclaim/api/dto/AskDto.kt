package com.licencereclaim.api.dto

import com.licencereclaim.ask.AskAnswer
import com.licencereclaim.ask.AskGroup
import com.licencereclaim.ask.AskProvenance
import com.licencereclaim.ask.AskQuestion
import com.licencereclaim.ask.AskScan
import com.licencereclaim.ask.AskState
import com.licencereclaim.ask.AskStepKind
import com.licencereclaim.ask.AskText
import com.licencereclaim.ask.AskUnit
import com.licencereclaim.money.Currency
import java.time.LocalDate
import java.util.UUID

/** Spec 2026-11-20 §3: one chip. [locked]: a paid question for a free tenant (it answers LOCKED). */
data class AskQuestionDto(val id: AskQuestion, val group: AskGroup, val groupHeading: String, val text: String, val starred: Boolean, val locked: Boolean) {
    companion object {
        fun of(q: AskQuestion, paid: Boolean) = AskQuestionDto(q, q.group, AskText.group(q.group), AskText.question(q), q.starred, q.paid && !paid)
        fun all(paid: Boolean, hidden: Set<AskQuestion> = emptySet()): List<AskQuestionDto> = AskQuestion.entries.filter { it !in hidden }.map { of(it, paid) }

        /**
         * Home's chips (ruling 355): a billing read that fails never fails Home. The paid question then shows locked, as for a
         * free tenant, and [onFailure] is told once.
         */
        fun chips(isPaid: () -> Boolean, hidden: Set<AskQuestion> = emptySet(), onFailure: (Exception) -> Unit): List<AskQuestionDto> =
            all(try { isPaid() } catch (e: Exception) { onFailure(e); false }, hidden)
    }
}

data class AskFigureDto(
    val value: Long, val unit: AskUnit, val currency: Currency?, val provenance: AskProvenance, val parts: Map<AskProvenance, Long>,
    val source: String, val label: String, val line: String,
)

data class AskItemDto(val label: String, val detail: String, val seatId: UUID?, val href: String?, val proposalId: UUID?, val proposalLabel: String?)

data class AskStepDto(val kind: AskStepKind, val label: String, val href: String?, val proposalIds: List<UUID>)

/** `GET /api/v1/agent/ask/{question}`: every word the card shows (ruling 282); nothing for the client to compute. */
data class AskAnswerDto(
    val question: AskQuestion,
    val questionText: String,
    val jobId: UUID,
    val scanOn: LocalDate,
    val scanAgeDays: Long,
    val state: AskState,
    val sentence: String,
    val notes: List<String>,
    val figures: List<AskFigureDto>,
    val items: List<AskItemDto>,
    val itemsHeading: String?,
    val moreCount: Int,
    val listHref: String?,
    val listLabel: String?,
    val next: List<AskStepDto>,
    val related: List<AskQuestionDto>,
    val footer: String,
)

fun AskAnswer.toDto(s: AskScan, paid: Boolean, hidden: Set<AskQuestion> = emptySet()) = AskAnswerDto(
    question = question, questionText = AskText.question(question), jobId = s.jobId, scanOn = s.scanOn, scanAgeDays = s.ageDays,
    state = state, sentence = sentence, notes = notes,
    figures = figures.map { AskFigureDto(it.value, it.unit, it.currency, it.provenance, it.parts, it.source, it.label, it.line) },
    items = items.map { AskItemDto(it.label, it.detail, it.seatId, it.href, it.proposalId, it.proposalLabel) },
    itemsHeading = itemsHeading, moreCount = moreCount, listHref = listHref, listLabel = listLabel,
    next = next.map { AskStepDto(it.kind, it.label, it.href, it.proposalIds) },
    related = question.related.filter { it !in hidden }.map { AskQuestionDto.of(it, paid) },
    footer = AskText.footer(s.scanOn, s.ageDays, s.stale),
)
