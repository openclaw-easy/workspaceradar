package com.licencereclaim.google.write

import com.licencereclaim.agent.Transport
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Scripted answers per (verb, endpoint); records every call. The default script: every licence
 * is assigned (GET 200), every user unsuspended, every write 200.
 */
class FakeGoogleWorkspaceWriter : GoogleWorkspaceWriter {
    data class Scripted(val status: Int?, val body: String?, val transport: Transport = Transport.ANSWERED)
    val calls = CopyOnWriteArrayList<GoogleCall>()
    private val script = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<Scripted>>()

    /** Runs after each call is recorded, on the executor's thread: lets a test change the world mid-call. */
    @Volatile var onCall: ((GoogleCall) -> Unit)? = null

    fun answer(verb: String, endpoint: String, vararg answers: Scripted) { script.getOrPut("$verb $endpoint") { ArrayDeque() }.addAll(answers) }
    fun reset() { calls.clear(); script.clear(); onCall = null }
    val writes get() = calls.filter { it.verb != "GET" }

    private fun call(endpoint: String, verb: String, params: Map<String, Any?>, default: Scripted): GoogleCall {
        val s = script["$verb $endpoint"]?.removeFirstOrNull() ?: default
        return GoogleCall(endpoint, verb, com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(params), s.status, s.body, s.transport).also { calls += it; onCall?.invoke(it) }
    }

    override fun getLicenceAssignment(productId: String, skuId: String, userEmail: String) =
        call("licensing.licenseAssignments.get", "GET", mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail), Scripted(200, """{"skuId":"$skuId","userId":"$userEmail"}"""))
    override fun getUser(userId: String) = call("directory.users.get", "GET", mapOf("userId" to userId), Scripted(200, """{"id":"$userId","suspended":false}"""))
    override fun releaseLicence(productId: String, skuId: String, userEmail: String) =
        call("licensing.licenseAssignments.delete", "DELETE", mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail), Scripted(200, """{"raw":""}"""))
    override fun reassignLicence(productId: String, skuId: String, userEmail: String) =
        call("licensing.licenseAssignments.insert", "POST", mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail), Scripted(200, """{"skuId":"$skuId","userId":"$userEmail"}"""))
    override fun setSuspended(userId: String, suspended: Boolean) =
        call("directory.users.update", "PUT", mapOf("userId" to userId, "suspended" to suspended), Scripted(200, """{"id":"$userId","suspended":$suspended}"""))
}
