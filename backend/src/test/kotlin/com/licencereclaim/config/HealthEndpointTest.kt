package com.licencereclaim.config

import com.licencereclaim.api.ApiTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/** The load balancer's health check, and that nothing else under /actuator is reachable. */
class HealthEndpointTest : ApiTestBase() {

    @Test
    fun `liveness and readiness answer UP without a session, and show no detail`() {
        listOf("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness").forEach { path ->
            val body = mockMvc.get(path).andExpect { status { isOk() } }.andReturn().response.contentAsString
            assertThat(body).describedAs(path).contains("\"status\":\"UP\"").doesNotContain("components").doesNotContain("db")
        }
    }

    @Test
    fun `no other actuator endpoint is exposed`() {
        listOf("/actuator/env", "/actuator/beans", "/actuator/configprops", "/actuator/metrics", "/actuator/heapdump")
            .forEach { path -> mockMvc.get(path).andExpect { status { isNotFound() } } }
    }
}
