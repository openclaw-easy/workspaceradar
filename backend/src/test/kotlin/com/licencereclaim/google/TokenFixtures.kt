package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper

/** Token log spec §2: Google's `token` activity shape, as the reference describes it, with canaries that must never be kept. */
object TokenFixtures {
    private val json = ObjectMapper()
    const val CANARY_EMAIL = "canary.person@x.test"
    const val CANARY_REQUESTER = "canary.requester@x.test"
    const val CANARY_SCOPE = "https://www.googleapis.com/auth/canary.scope"
    const val CANARY_IP = "203.0.113.99"

    data class Ev(
        val name: String,
        val time: String = "2026-11-10T09:00:00.000Z",
        val qualifier: String = "q1",
        val actor: String? = CANARY_EMAIL,
        val app: String? = "Zoom",
        val client: String? = "111-zoom.apps.googleusercontent.com",
        val requester: String? = null,
        val extra: List<Pair<String, String>> = emptyList(),
    )

    fun item(e: Ev): Map<String, Any?> = mapOf(
        "kind" to "admin#reports#activity",
        "id" to mapOf("time" to e.time, "uniqueQualifier" to e.qualifier, "applicationName" to "token", "customerId" to "C1"),
        "actor" to buildMap { put("callerType", "USER"); e.actor?.let { put("email", it) }; put("profileId", "123") },
        "ipAddress" to CANARY_IP,
        "events" to listOf(mapOf(
            "type" to "auth",
            "name" to e.name,
            "parameters" to buildList {
                e.app?.let { add(mapOf("name" to "app_name", "value" to it)) }
                e.client?.let { add(mapOf("name" to "client_id", "value" to it)) }
                add(mapOf("name" to "client_type", "value" to "WEB"))
                add(mapOf("name" to "scope", "value" to CANARY_SCOPE))
                add(mapOf("name" to "scope_data", "multiMessageValue" to listOf(mapOf("parameter" to listOf(mapOf("name" to "scope_name", "value" to CANARY_SCOPE))))))
                e.requester?.let { add(mapOf("name" to "requester_email", "value" to it)) }
                if (e.name == "request") add(mapOf("name" to "app_request_info", "value" to "APP_REQUEST_TYPE_INDIVIDUAL"))
                e.extra.forEach { (n, v) -> add(mapOf("name" to n, "value" to v)) }
            },
        )),
    )

    fun page(vararg events: Ev, next: String? = null): String = json.writeValueAsString(
        buildMap {
            put("kind", "admin#reports#activities")
            if (events.isNotEmpty()) put("items", events.map(::item))
            next?.let { put("nextPageToken", it) }
        },
    )
}
