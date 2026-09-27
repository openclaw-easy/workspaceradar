package com.licencereclaim.api.dto

import com.licencereclaim.insight.BriefActionKind
import com.licencereclaim.insight.BriefFigure
import com.licencereclaim.insight.BriefLink
import com.licencereclaim.insight.WrittenBy
import java.util.UUID

/** The dashboard brief. The UI renders figures from [BriefActionDto.figures], never from text (Rule 9). */
data class BriefDto(val jobId: UUID, val writtenBy: WrittenBy, val headline: String, val actions: List<BriefActionDto>)

data class BriefActionDto(
    val id: String, val kind: BriefActionKind, val title: String, val body: String,
    val figures: List<BriefFigure>, val link: BriefLink?,
)
