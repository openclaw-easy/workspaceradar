package com.licencereclaim.insight

import com.anthropic.bedrock.backends.BedrockMantleBackend
import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceAccessMode
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import software.amazon.awssdk.regions.Region
import java.time.Duration

/**
 * The real SDK path, against a MockWebServer standing in for the bedrock-mantle endpoint: no AWS
 * call is ever made. Pins the forced tool call on the wire, the reply parsing, and that
 * `ai.timeout` bounds the whole call -- BriefService calls the writer synchronously, so a slow
 * Bedrock must not hold the dashboard.
 *
 * Reads the `aws.region` system property (through [requireEuWest1]), which [AiConfigTest] sets:
 * the lock keeps the two apart should JUnit ever run tests in parallel.
 */
@ResourceLock(value = Resources.SYSTEM_PROPERTIES, mode = ResourceAccessMode.READ)
class AnthropicBriefModelClientTest {
    private lateinit var server: MockWebServer
    private val json = ObjectMapper()
    private val facts = BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, false, listOf(
        BriefAction("a1", BriefActionKind.ADMINS_WITHOUT_2SV, listOf(BriefFigure(2, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "2")), BriefLink("security")),
    ))

    @BeforeEach fun start() { server = MockWebServer(); server.start() }
    @AfterEach fun stop() { server.shutdown() }

    private fun backend() = BedrockMantleBackend.builder()
        .baseUrl(server.url("/anthropic").toString().trimEnd('/'))
        .region(Region.EU_WEST_1)
        .apiKey("test-key-not-real")
        .build()

    private fun props(timeout: Duration) = AiProperties(true, "anthropic.claude-opus-5", timeout, 20)
    private val euWest1 = mapOf("AWS_REGION" to "eu-west-1")

    private fun toolUseReply(input: String) = MockResponse().setHeader("content-type", "application/json").setBody(
        """{"id":"msg_1","type":"message","role":"assistant","model":"anthropic.claude-opus-5",
           "content":[{"type":"tool_use","id":"toolu_1","name":"write_brief","input":$input}],
           "stop_reason":"tool_use","stop_sequence":null,
           "usage":{"input_tokens":10,"output_tokens":20}}""",
    )

    @Test fun `the request forces the write_brief tool and the reply becomes brief text`() {
        server.enqueue(toolUseReply("""{"headline":"One security gap","actions":[{"id":"a1","title":"Protect admins","body":"2 admins lack 2-step verification."}]}"""))

        val text = bedrockBriefWriter(props(Duration.ofSeconds(5)), euWest1) { backend() }.write(facts)

        assertThat(text).isEqualTo(BriefText("One security gap", listOf(BriefActionText("a1", "Protect admins", "2 admins lack 2-step verification."))))
        val request = server.takeRequest()
        assertThat(request.path).endsWith("/v1/messages")
        val body = json.readTree(request.body.readUtf8())
        assertThat(body["model"].asText()).isEqualTo("anthropic.claude-opus-5")
        assertThat(body["tool_choice"]["type"].asText()).isEqualTo("tool")
        assertThat(body["tool_choice"]["name"].asText()).isEqualTo("write_brief")
        assertThat(body["tools"].single()["name"].asText()).isEqualTo("write_brief")
        val schema = body["tools"].single()["input_schema"]
        assertThat(schema["properties"]["actions"]["items"]["required"].map { it.asText() })
            .containsExactly("id", "title", "body")
        // Nothing the brief cannot use: no more actions than the facts can hold, and no extra keys.
        assertThat(schema["properties"]["actions"]["maxItems"].asInt()).isEqualTo(BriefFactsBuilder.MAX_ACTIONS)
        assertThat(schema["properties"]["actions"]["items"]["additionalProperties"].asBoolean(true)).isFalse()
        assertThat(schema["additionalProperties"].asBoolean(true)).isFalse()
        assertThat(body["system"].toString()).contains("write_brief")
        assertThat(body["messages"].single()["content"].toString()).contains("ADMINS_WITHOUT_2SV")
    }

    @Test fun `a reply with no tool call reaches the writer as a failure`() {
        server.enqueue(MockResponse().setHeader("content-type", "application/json").setBody(
            """{"id":"msg_2","type":"message","role":"assistant","model":"anthropic.claude-opus-5",
               "content":[{"type":"text","text":"I can't help with that."}],
               "stop_reason":"refusal","stop_sequence":null,"usage":{"input_tokens":10,"output_tokens":5}}""",
        ))
        val client = bedrockClient(backend(), Duration.ofSeconds(5))
        AnthropicBriefModelClient(client, "anthropic.claude-opus-5").use {
            assertThat(it.reply("s", "u", BriefPrompt.TOOL_NAME, BriefPrompt.TOOL_DESCRIPTION, ObjectMapper().writeValueAsString(BriefPrompt.TOOL_SCHEMA))).isEqualTo(ModelReply("refusal", null))
        }
    }

    @Test fun `a Bedrock that answers too slowly is cut off at ai-timeout, not after a retry`() {
        // Never answers: a single attempt fails at ~0.5s. An SDK retry (backoff plus a second
        // 0.5s attempt) measured ~2.9s here, so the bound below separates the two. NO_RESPONSE,
        // not a 3s headers delay: shutdown closes a silent socket at once, where it waited out
        // the delayed reply (~2.5s of this test's ~4s).
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val timeout = Duration.ofMillis(500)

        val writer = bedrockBriefWriter(props(timeout), euWest1) { backend() }
        val started = System.nanoTime()
        assertThatThrownBy { writer.write(facts) }
        val elapsed = Duration.ofNanos(System.nanoTime() - started)

        assertThat(elapsed).isLessThan(timeout.plusSeconds(1))
    }

    @Test fun `the writer refuses to exist outside eu-west-1, before any client is built`() {
        var built = false
        assertThatThrownBy { bedrockBriefWriter(props(Duration.ofSeconds(1)), mapOf("AWS_REGION" to "us-east-1")) { built = true; backend() } }
            .hasMessageContaining("eu-west-1")
        assertThat(built).isFalse()
    }

    @Test fun `a global cross-region model id is refused, since it may route outside the EU`() {
        val global = AiProperties(true, "global.anthropic.claude-opus-5", Duration.ofSeconds(1), 20)
        assertThatThrownBy { bedrockBriefWriter(global, euWest1) { backend() } }.hasMessageContaining("global.")
    }

    @Test fun `with ai disabled, or unset, there is no BriefWriter bean at all`() {
        listOf(arrayOf("ai.enabled=false"), emptyArray()).forEach { settings ->
            ApplicationContextRunner()
                .withUserConfiguration(AiConfig::class.java)
                .withBean(AiProperties::class.java, { props(Duration.ofSeconds(1)) })
                .withPropertyValues(*settings)
                .run { ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(BriefWriter::class.java).doesNotHaveBean(com.licencereclaim.agent.BriefingWriter::class.java) }
        }
    }

    @Test fun `with ai enabled in eu-west-1 the BriefWriter bean is the Bedrock writer, on the backend it was given`() {
        var built = 0
        ApplicationContextRunner()
            .withBean(AiConfig::class.java, { AiConfig({ euWest1 }, { built++; backend() }) })
            .withBean(AiProperties::class.java, { props(Duration.ofSeconds(1)) })
            .withPropertyValues("ai.enabled=true")
            .run { ctx ->
                assertThat(ctx).hasNotFailed().hasSingleBean(BriefWriter::class.java)
                assertThat(ctx.getBean(BriefWriter::class.java)).isInstanceOf(BedrockBriefWriter::class.java)
                assertThat(ctx.getBean(com.licencereclaim.agent.BriefingWriter::class.java)).isInstanceOf(BedrockBriefingWriter::class.java)
            }
        assertThat(built).isEqualTo(1)
    }

    @Test fun `with ai enabled outside eu-west-1 the context refuses to start`() {
        ApplicationContextRunner()
            .withBean(AiConfig::class.java, { AiConfig({ mapOf("AWS_REGION" to "us-east-1") }, { backend() }) })
            .withBean(AiProperties::class.java, { props(Duration.ofSeconds(1)) })
            .withPropertyValues("ai.enabled=true")
            .run { ctx -> assertThat(ctx).hasFailed().failure.rootCause().hasMessageContaining("eu-west-1") }
    }
}
