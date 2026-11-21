package com.licencereclaim.google.write

import com.licencereclaim.agent.Transport
import java.util.concurrent.CopyOnWriteArrayList

/** A Directory `users.get` body as Google sends it under the writer's field mask. */
fun user(id: String, email: String = "$id@fixture.example", suspended: Boolean = false, isAdmin: Boolean = false, isDelegatedAdmin: Boolean = false) =
    """{"id":"$id","primaryEmail":"$email","suspended":$suspended,"isAdmin":$isAdmin,"isDelegatedAdmin":$isDelegatedAdmin}"""

/**
 * Scripted answers per (verb, endpoint); records every call. The default script: every licence
 * is assigned (GET 200), every user unsuspended and no admin, every write 200.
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
    /** Google's `users.get` answer under the writer's field mask: both admin flags are always sent. The address is FixtureDomain's. */
    override fun getUser(userId: String) = call("directory.users.get", "GET", mapOf("userId" to userId), Scripted(200, user(userId)))
    override fun releaseLicence(productId: String, skuId: String, userEmail: String) =
        call("licensing.licenseAssignments.delete", "DELETE", mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail), Scripted(200, """{"raw":""}"""))
    override fun reassignLicence(productId: String, skuId: String, userEmail: String) =
        call("licensing.licenseAssignments.insert", "POST", mapOf("productId" to productId, "skuId" to skuId, "userId" to userEmail), Scripted(200, """{"skuId":"$skuId","userId":"$userEmail"}"""))
    override fun setSuspended(userId: String, suspended: Boolean) =
        call("directory.users.update", "PUT", mapOf("userId" to userId, "suspended" to suspended), Scripted(200, """{"id":"$userId","primaryEmail":"$userId@fixture.example","suspended":$suspended}"""))

    /** A fixture seat id names its Google id; a `suspended` one is suspended. Scripted per call under `GET directory.users.get` like [getUser]. */
    override fun getTransferParty(userId: String) =
        call("directory.users.get", "GET", mapOf("userId" to userId), Scripted(200, """{"id":"$userId","primaryEmail":"$userId@fixture.example","suspended":${"suspended" in userId}}"""))
    override fun listTransferApplications() =
        call("datatransfer.applications.list", "GET", mapOf("maxResults" to 100), Scripted(200, TRANSFER_APPLICATIONS))
    override fun listTransfers(oldOwnerUserId: String) =
        call("datatransfer.transfers.list", "GET", mapOf("oldOwnerUserId" to oldOwnerUserId, "maxResults" to 100), Scripted(200, """{"kind":"admin#datatransfer#dataTransfersList"}"""))
    override fun insertTransfer(oldOwnerUserId: String, newOwnerUserId: String, applications: List<com.licencereclaim.agent.DataTransferRules.TransferApplication>) =
        call("datatransfer.transfers.insert", "POST", com.licencereclaim.agent.DataTransferRules.requestBody(oldOwnerUserId, newOwnerUserId, applications),
            Scripted(200, """{"id":"T-$oldOwnerUserId","oldOwnerUserId":"$oldOwnerUserId","newOwnerUserId":"$newOwnerUserId","overallTransferStatusCode":"new","requestTime":"${java.time.Instant.now()}"}"""))
    override fun getTransfer(transferId: String) =
        call("datatransfer.transfers.get", "GET", mapOf("dataTransferId" to transferId), Scripted(200, """{"id":"$transferId","overallTransferStatusCode":"completed"}"""))

    companion object {
        /** Drive and Calendar, as `applications.list` lists them (the ids of Google's transfer parameters page). */
        const val TRANSFER_APPLICATIONS = """{"applications":[{"id":"55656082996","name":"Drive and Docs","transferParams":[{"key":"PRIVACY_LEVEL","value":["PRIVATE","SHARED"]}]},{"id":"435070579839","name":"Calendar","transferParams":[{"key":"RELEASE_RESOURCES","value":["TRUE"]}]}]}"""
    }
}
