package com.licencereclaim.google.write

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
}

/**
 * The only Google writes this product makes (agent spec §4.1, §4.6), plus the two reads that
 * check their preconditions. Three mutating calls, each one endpoint and one verb; the build
 * ([com.licencereclaim.ArchitectureTest]) pins the endpoints and verbs inside this package and
 * allows exactly one caller, [com.licencereclaim.agent.ActionExecutor], which runs them only for
 * an APPROVED proposal (Rule 8). Nothing here retries a request that may have left.
 */
interface GoogleWorkspaceWriter {
    /** `licenseAssignments.get`: 200 with the assignment, 404 when the user does not hold the SKU. */
    fun getLicenceAssignment(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `users.get` with `projection=basic`: the `suspended` flag is what the caller reads. */
    fun getUser(userId: String): GoogleCall
    /** `licenseAssignments.delete`. */
    fun releaseLicence(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `licenseAssignments.insert`: the undo of a release (spec §4.4). */
    fun reassignLicence(productId: String, skuId: String, userEmail: String): GoogleCall
    /** `users.update` with a suspended flag; the Directory API applies patch semantics to `update`. */
    fun setSuspended(userId: String, suspended: Boolean): GoogleCall
}

/** A writer whose access tokens are the tenant's; built per execution, never cached. */
fun interface GoogleWriterFactory {
    fun forTenant(tenantId: UUID): GoogleWorkspaceWriter
}
