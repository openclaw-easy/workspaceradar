package com.licencereclaim.insight

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Duration

/** `ai.*` settings (AI insights spec §3.4). Off by default: then no AWS client is ever created. */
@Component
class AiProperties(
    @Value("\${ai.enabled:false}") val enabled: Boolean,
    @Value("\${ai.model:anthropic.claude-opus-5}") val model: String,
    @Value("\${ai.timeout:PT8S}") val timeout: Duration,
    @Value("\${ai.daily-generations-per-tenant:20}") val dailyGenerationsPerTenant: Int,
)
