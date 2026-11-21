package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper

/** Alert center spec §8: Google-shaped `alerts.list` pages, with what the mask must drop and canaries that must reach no table. */
object AlertCenterFixtures {
    const val CANARY_EMAIL = "canary.person@alerts.example"
    const val CANARY_ASSIGNEE = "canary.assignee@alerts.example"
    const val CANARY_DATA = "CANARY-alert-data"
    private val json = ObjectMapper()

    data class A(
        val id: String,
        val created: String,
        val type: String = "Suspicious device activity",
        val source: String = "Mobile device management",
        val status: String? = "NOT_STARTED",
        val severity: String? = "MEDIUM",
        val deleted: Boolean? = null,
        val start: String? = created,
        val end: String? = null,
    )

    fun alert(a: A): Map<String, Any?> = buildMap {
        put("customerId", "C0canary")
        put("alertId", a.id)
        put("createTime", a.created)
        a.start?.let { put("startTime", it) }
        a.end?.let { put("endTime", it) }
        put("type", a.type)
        put("source", a.source)
        a.deleted?.let { put("deleted", it) }
        put("updateTime", a.created)
        put("etag", "etag-1")
        put("securityInvestigationToolLink", "https://admin.google.com/ac/sc/investigation?query=$CANARY_EMAIL")
        put("data", mapOf("@type" to "type.googleapis.com/google.apps.alertcenter.type.AccountWarning", "email" to CANARY_EMAIL, "note" to CANARY_DATA))
        put("metadata", buildMap {
            put("customerId", "C0canary"); put("alertId", a.id)
            a.status?.let { put("status", it) }
            a.severity?.let { put("severity", it) }
            put("assignee", CANARY_ASSIGNEE); put("updateTime", a.created); put("etag", "etag-m")
        })
    }

    fun page(vararg alerts: A, next: String? = null): String =
        json.writeValueAsString(buildMap<String, Any?> {
            if (alerts.isNotEmpty()) put("alerts", alerts.map(::alert))
            next?.let { put("nextPageToken", it) }
        })
}
