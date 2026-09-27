package com.licencereclaim.insight

import com.anthropic.backends.Backend
import com.anthropic.bedrock.backends.BedrockMantleBackend
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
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

/** AWS_REGION must be eu-west-1 whenever AI is on: residency is a property of the region called (spec §3.1). */
fun requireEuWest1(env: Map<String, String>) {
    require(env["AWS_REGION"] == "eu-west-1") {
        "ai.enabled=true requires AWS_REGION=eu-west-1 (found ${env["AWS_REGION"]}); refusing to send data elsewhere"
    }
}

/**
 * The Anthropic client for the brief. `ai.timeout` bounds the whole call, and there is no SDK
 * retry: `BriefService` calls the writer synchronously while the dashboard waits, and one retry
 * would double the worst case. A failure falls back to the template, and `BriefService` tries
 * the model again after its own 15-minute back-off.
 */
internal fun bedrockClient(backend: Backend, timeout: Duration): AnthropicClient =
    AnthropicOkHttpClient.builder()
        .backend(backend)
        .timeout(timeout)
        .maxRetries(0)
        .build()

/** The guards run before [backend] is ever built, so a wrong region never reaches AWS. A
 *  `global.` inference profile may route the request outside the EU (spec §3.1). */
internal fun bedrockBriefWriter(props: AiProperties, env: Map<String, String>, backend: () -> Backend): BriefWriter {
    requireEuWest1(env)
    require(!props.model.startsWith("global.")) { "ai.model must not be a global. cross-region id (found ${props.model})" }
    return BedrockBriefWriter(AnthropicBriefModelClient(bedrockClient(backend(), props.timeout), props.model))
}

@Configuration
class AiConfig {
    /** Only exists with `ai.enabled=true`; otherwise [BriefService] gets `null` and always uses the template.
     *  [BedrockMantleBackend.fromEnv] reads the region and credentials from the standard AWS chain
     *  (including the ECS task role). */
    @Bean
    @ConditionalOnProperty(name = ["ai.enabled"], havingValue = "true")
    fun briefWriter(props: AiProperties): BriefWriter = bedrockBriefWriter(props, System.getenv()) { BedrockMantleBackend.fromEnv() }
}
