package com.licencereclaim.insight

import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class AiConfigTest {
    @Test fun `AI refuses to start outside eu-west-1`() {
        assertThatCode { requireEuWest1(mapOf("AWS_REGION" to "eu-west-1")) }.doesNotThrowAnyException()
        assertThatThrownBy { requireEuWest1(mapOf("AWS_REGION" to "us-east-1")) }.hasMessageContaining("eu-west-1")
        assertThatThrownBy { requireEuWest1(emptyMap()) }.hasMessageContaining("eu-west-1")
    }
}
