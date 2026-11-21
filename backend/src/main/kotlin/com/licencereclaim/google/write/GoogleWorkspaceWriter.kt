package com.licencereclaim.google.write

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.agent.DataTransferRules
import com.licencereclaim.agent.RecordedCall
import com.licencereclaim.agent.Transport
import java.util.UUID

/**
 * One Google call as it happened, for `action_evidence` (Rule 8). [status] and [responseJson] are
 * null when no answer came back; [transport] says whether the request left at all.
 */
data class GoogleCall(
    val endpoint: String,
    val verb: String,
    val requestJson: String,
    val status: Int?,
    val responseJson: String?,
    val transport: Transport,
) {
    fun recorded() = RecordedCall(endpoint, verb, requestJson, status, responseJson)

    /** This call with its request and response as opaque strings in a `raw` wrapper, for a body jsonb refuses; a NUL, which jsonb has no way to hold, is dropped. */
    fun opaque(): GoogleCall {
        fun wrap(text: String) = OPAQUE.writeValueAsString(mapOf("raw" to text.replace("\u0000", "")))
        return copy(requestJson = wrap(requestJson), responseJson = responseJson?.let(::wrap))
    }

    private companion object { val OPAQUE = ObjectMapper() }
}

/**
 * The only Google writes this product makes (agent spec §4.1, §4.6; data transfer spec 2026-11-21 §4), plus the reads that
 * check them. Four mutating calls, each one endpoint and one verb; the build
 * ([com.licencereclaim.ArchitectureTest]) pins the endpoints and verbs inside this package and
 * allows exactly one caller, [com.licencereclaim.agent.ActionExecutor], which runs them only for
 * an APPROVED proposal (Rule 8). Nothing here retries a request that may have left, and neither does
 * the HTTP client underneath ([GoogleWriteConfig]).
 */
interface GoogleWorkspaceWriter {
    /** `licenseAssignments.get`: 200 with the assignment, 404 when the user does not hold the SKU. */
    fun getLicenceAssignment(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `users.get` with `projection=basic`, by Google's immutable id: who the user is now, the `suspended` flag and the two admin flags. */
    fun getUser(userId: String): GoogleCall
    /** `licenseAssignments.delete`. */
    fun releaseLicence(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `licenseAssignments.insert`: the undo of a release (spec §4.4). */
    fun reassignLicence(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `users.update` with a suspended flag; the Directory API applies patch semantics to `update`. */
    fun setSuspended(userId: String, suspended: Boolean): GoogleCall

    /** `users.get` for one side of a data transfer, by Google's immutable id: who the user is now, `suspended` and `archived`. */
    fun getTransferParty(userId: String): GoogleCall
    /** Data Transfer `applications.list`: the applications whose data the domain can transfer, with their parameters. */
    fun listTransferApplications(): GoogleCall
    /** Data Transfer `transfers.list` by the leaver's immutable id: the transfers already asked for from them. */
    fun listTransfers(oldOwnerUserId: String): GoogleCall
    /** Data Transfer `transfers.insert`: the fourth write. It moves ownership of the leaver's data and cannot be undone. */
    fun insertTransfer(oldOwnerUserId: String, newOwnerUserId: String, applications: List<DataTransferRules.TransferApplication>): GoogleCall
    /** Data Transfer `transfers.get`: where one transfer stands. */
    fun getTransfer(transferId: String): GoogleCall
}

/** A writer whose access tokens are the tenant's; built per execution, never cached. */
fun interface GoogleWriterFactory {
    fun forTenant(tenantId: UUID): GoogleWorkspaceWriter
}
