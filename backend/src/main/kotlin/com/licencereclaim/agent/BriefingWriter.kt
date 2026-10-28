package com.licencereclaim.agent

/** Writes the briefing's words from its facts. The model-backed one lives in `insight/`; this one never fails. */
fun interface BriefingWriter { fun write(facts: BriefingFacts): BriefingText }

object TemplateBriefingWriter : BriefingWriter {
    override fun write(facts: BriefingFacts): BriefingText = BriefingTemplate.write(facts)
}
