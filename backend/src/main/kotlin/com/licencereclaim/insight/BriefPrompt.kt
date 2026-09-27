package com.licencereclaim.insight

/** The Bedrock prompt for the brief writer -- filled in by Task 8. [VERSION] is stamped onto
 *  every AI-written [StoredBrief][com.licencereclaim.persistence.StoredBrief] so a later prompt
 *  change can be told apart from an earlier one in stored data. */
object BriefPrompt {
    const val VERSION = "brief-v1"
}
