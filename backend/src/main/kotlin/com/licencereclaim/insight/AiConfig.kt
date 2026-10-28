package com.licencereclaim.insight

import com.anthropic.backends.Backend
import com.anthropic.bedrock.backends.BedrockMantleBackend
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.licencereclaim.agent.BriefingWriter
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import software.amazon.awssdk.regions.Region
import java.time.Duration

/** `ai.*` settings (AI insights spec §3.4). Off by default: then no AWS client is ever created. */
@Component
class AiProperties(
    @Value("\${ai.enabled:false}") val enabled: Boolean,
    @Value("\${ai.model:anthropic.claude-opus-5}") val model: String,
    @Value("\${ai.timeout:PT8S}") val timeout: Duration,
    @Value("\${ai.daily-generations-per-tenant:20}") val dailyGenerationsPerTenant: Int,
)

/** The only endpoint the brief may reach: what [BedrockMantleBackend] derives for eu-west-1. */
const val EU_WEST_1_MANTLE_URL = "https://bedrock-mantle.eu-west-1.api.aws/anthropic"

/**
 * Refuses AI unless every region setting the AWS chain or the SDK could act on says eu-west-1:
 * residency is a property of the region called (spec §3.1). `aws.region` is checked because the
 * AWS region chain reads that system property before `AWS_REGION`; a Mantle base-URL override is
 * refused outright because it replaces the region-derived endpoint. [pinnedEuWest1Backend] pins
 * the region anyway; these checks make a misconfiguration loud instead of silently corrected.
 */
fun requireEuWest1(env: Map<String, String>, sysprop: (String) -> String? = System::getProperty) {
    require(env["AWS_REGION"] == "eu-west-1") {
        "ai.enabled=true requires AWS_REGION=eu-west-1 (found ${env["AWS_REGION"]}); refusing to send data elsewhere"
    }
    val prop = sysprop("aws.region")
    require(prop == null || prop == "eu-west-1") {
        "ai.enabled=true requires the aws.region system property to be unset or eu-west-1 (found $prop); refusing to send data elsewhere"
    }
    require(env["ANTHROPIC_BEDROCK_MANTLE_BASE_URL"] == null) {
        "ai.enabled=true forbids ANTHROPIC_BEDROCK_MANTLE_BASE_URL: the endpoint must be derived from eu-west-1"
    }
}

/**
 * Builds the Mantle backend with the region set before `fromEnv()`, so the AWS region chain is
 * never consulted, then checks the endpoint it will actually call (`fromEnv()` would still take
 * a base-URL override from the environment).
 */
internal fun pinnedEuWest1Backend(builder: BedrockMantleBackend.Builder): BedrockMantleBackend {
    val backend = builder.region(Region.EU_WEST_1).fromEnv().build()
    check(backend.baseUrl() == EU_WEST_1_MANTLE_URL) {
        "Bedrock endpoint must be $EU_WEST_1_MANTLE_URL (found ${backend.baseUrl()}); refusing to send data elsewhere"
    }
    return backend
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
internal fun bedrockModelClient(props: AiProperties, env: Map<String, String>, backend: () -> Backend): AnthropicBriefModelClient {
    requireEuWest1(env)
    require(!props.model.startsWith("global.")) { "ai.model must not be a global. cross-region id (found ${props.model})" }
    return AnthropicBriefModelClient(bedrockClient(backend(), props.timeout), props.model)
}

internal fun bedrockBriefWriter(props: AiProperties, env: Map<String, String>, backend: () -> Backend): BriefWriter =
    BedrockBriefWriter(bedrockModelClient(props, env, backend))

/** Not proxied: its one bean method calls no other, and a CGLIB subclass would hide the Kotlin
 *  defaults below from Spring. */
@Configuration(proxyBeanMethods = false)
class AiConfig(
    // Kotlin defaults, as BriefService's clock: there are no such beans, and a test passes its
    // own environment and backend, so the enabled path can be built without AWS credentials.
    private val env: () -> Map<String, String> = System::getenv,
    private val backend: () -> Backend = { pinnedEuWest1Backend(BedrockMantleBackend.builder()) },
) {
    /** Only exists with `ai.enabled=true`; otherwise [BriefService] gets `null` and always uses the template.
     *  Credentials come from the standard AWS chain (the task role on ECS, an access key in .env on
     *  Lightsail); the region is
     *  pinned by [pinnedEuWest1Backend]. Spring closes the writer, and with it the HTTP client, at
     *  shutdown (inferred `close()`). */
    @Bean
    @ConditionalOnProperty(name = ["ai.enabled"], havingValue = "true")
    fun briefModelClient(props: AiProperties): AnthropicBriefModelClient = bedrockModelClient(props, env(), backend)

    /** The writers share [briefModelClient], which Spring closes; they do not own it, so no destroy method. */
    @Bean(destroyMethod = "")
    @ConditionalOnProperty(name = ["ai.enabled"], havingValue = "true")
    fun briefWriter(client: AnthropicBriefModelClient): BriefWriter = BedrockBriefWriter(client)

    @Bean(destroyMethod = "")
    @ConditionalOnProperty(name = ["ai.enabled"], havingValue = "true")
    fun briefingWriter(client: AnthropicBriefModelClient): BriefingWriter = BedrockBriefingWriter(client)
}
