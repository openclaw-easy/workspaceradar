package com.licencereclaim.insight

import com.anthropic.bedrock.backends.BedrockMantleBackend
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import software.amazon.awssdk.regions.Region

class AiConfigTest {
    private val euWest1 = mapOf("AWS_REGION" to "eu-west-1")

    @Test fun `AI refuses to start outside eu-west-1`() {
        assertThatCode { requireEuWest1(euWest1) { null } }.doesNotThrowAnyException()
        assertThatThrownBy { requireEuWest1(mapOf("AWS_REGION" to "us-east-1")) }.hasMessageContaining("eu-west-1")
        assertThatThrownBy { requireEuWest1(emptyMap()) }.hasMessageContaining("eu-west-1")
    }

    @Test fun `an aws-region system property naming another region is refused, since the AWS chain reads it first`() {
        assertThatThrownBy { requireEuWest1(euWest1) { if (it == "aws.region") "us-east-1" else null } }
            .hasMessageContaining("aws.region").hasMessageContaining("eu-west-1")
        assertThatCode { requireEuWest1(euWest1) { if (it == "aws.region") "eu-west-1" else null } }.doesNotThrowAnyException()
    }

    @Test fun `a Mantle base-URL override is refused, since it replaces the region-derived endpoint`() {
        assertThatThrownBy { requireEuWest1(euWest1 + ("ANTHROPIC_BEDROCK_MANTLE_BASE_URL" to "https://bedrock-mantle.us-east-1.api.aws/anthropic")) { null } }
            .hasMessageContaining("ANTHROPIC_BEDROCK_MANTLE_BASE_URL")
    }

    @Test fun `the production backend is pinned to eu-west-1 even when aws-region says otherwise`() {
        val before = System.getProperty("aws.region")
        System.setProperty("aws.region", "us-east-1")
        try {
            val backend = pinnedEuWest1Backend(BedrockMantleBackend.builder().apiKey("test-key-not-real"))
            assertThat(backend.region()).contains(Region.EU_WEST_1)
            assertThat(backend.baseUrl()).isEqualTo(EU_WEST_1_MANTLE_URL)
        } finally {
            if (before == null) System.clearProperty("aws.region") else System.setProperty("aws.region", before)
        }
    }

    @Test fun `a backend whose base URL is not eu-west-1 Mantle is refused`() {
        assertThatThrownBy {
            pinnedEuWest1Backend(BedrockMantleBackend.builder().apiKey("test-key-not-real").baseUrl("https://bedrock-mantle.us-east-1.api.aws/anthropic"))
        }.hasMessageContaining(EU_WEST_1_MANTLE_URL)
    }
}
