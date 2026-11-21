package com.licencereclaim.google

/** Google `drive` log JSON for the Drive sharing tests, with the spec §9 canaries on every event. */
object DriveFixtures {
    const val TITLE = "CANARY-TITLE-7f3a"
    const val DOC_ID = "CANARYDOCID7f3a0000000000000000000000000"
    const val SHARED_DRIVE = "CANARY-SHARED-DRIVE"

    fun p(name: String, value: String) = """{"name":"$name","value":"$value"}"""
    fun pb(name: String, value: Boolean) = """{"name":"$name","boolValue":$value}"""
    fun pm(name: String, vararg values: String) = """{"name":"$name","multiValue":[${values.joinToString(",") { "\"$it\"" }}]}"""

    /** One event, with the canary title and the given (or the canary) id among its parameters. */
    fun event(name: String, vararg params: String, docId: String? = DOC_ID, title: String = TITLE) =
        """{"type":"acl_change","name":"$name","parameters":[${(listOfNotNull(docId?.let { p("doc_id", it) }, p("doc_title", title), p("billable", "true")) + params).joinToString(",")}]}"""

    fun item(time: String, qualifier: String, actor: String?, vararg events: String, callerType: String = "USER") =
        """{"kind":"admin#reports#activity","id":{"time":"$time","uniqueQualifier":"$qualifier","applicationName":"drive","customerId":"C1"},""" +
            (actor?.let { """"actor":{"email":"$it","callerType":"$callerType","profileId":"1234"},""" } ?: "") +
            """"ipAddress":"203.0.113.9","ownerDomain":"x.test","events":[${events.joinToString(",")}]}"""

    fun page(vararg items: String, next: String? = null) =
        """{"kind":"admin#reports#activities",${next?.let { "\"nextPageToken\":\"$it\"," } ?: ""}"items":[${items.joinToString(",")}]}"""
}
