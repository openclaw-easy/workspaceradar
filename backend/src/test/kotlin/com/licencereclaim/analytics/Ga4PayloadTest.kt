package com.licencereclaim.analytics

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class Ga4PayloadTest {

    @Suppress("UNCHECKED_CAST")
    private fun paramsOf(payload: Map<String, Any>): Map<String, Any> =
        ((payload["events"] as List<Map<String, Any>>).single()["params"]) as Map<String, Any>

    @Test
    fun `an event carries its name, the source bucket and the reason code, and nothing else`() {
        val payload = Ga4Payload.build(FunnelEvent.CONSENT_FAILED, TrafficSource.CHATGPT, "not_super_admin", clientId = "1.2")

        assertThat(payload.keys).containsExactlyInAnyOrder("client_id", "non_personalized_ads", "events")
        assertThat(payload["client_id"]).isEqualTo("1.2")
        assertThat(payload["non_personalized_ads"]).isEqualTo(true)
        @Suppress("UNCHECKED_CAST")
        assertThat((payload["events"] as List<Map<String, Any>>).single()["name"]).isEqualTo("consent_failed")
        assertThat(paramsOf(payload)).isEqualTo(mapOf("engagement_time_msec" to 1, "source" to "chatgpt", "reason" to "not_super_admin"))
        assertThat(paramsOf(payload).keys).allMatch { it in Ga4Payload.ALLOWED_PARAMS }
    }

    @Test
    fun `a reason that is not a plain code is replaced, so free text can never be sent`() {
        assertThat(paramsOf(Ga4Payload.build(FunnelEvent.FIRST_SCAN_FAILED, null, "NO_USAGE_DATA"))["reason"]).isEqualTo("no_usage_data")
        assertThat(paramsOf(Ga4Payload.build(FunnelEvent.FIRST_SCAN_FAILED, null, "jane@example.com failed"))["reason"]).isEqualTo("other")
    }

    @Test
    fun `without a source or reason those parameters are absent, not empty`() {
        assertThat(paramsOf(Ga4Payload.build(FunnelEvent.FIRST_SCAN_OK, null, null)).keys).containsExactly("engagement_time_msec")
    }

    @Test
    fun `every event gets a new random client id, so no two events can be linked`() {
        val ids = (1..200).map { Ga4Payload.build(FunnelEvent.LANDING_VIEW, TrafficSource.DIRECT, null)["client_id"] as String }

        assertThat(ids).doesNotHaveDuplicates()
        assertThat(ids).allMatch { it.matches(Regex("""\d+\.\d+""")) }
    }
}
