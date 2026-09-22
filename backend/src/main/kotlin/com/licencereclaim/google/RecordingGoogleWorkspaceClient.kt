package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.persistence.EvidenceRepository
import java.time.LocalDate
import java.util.UUID

/**
 * Wraps any [GoogleWorkspaceClient] and writes each call's request and response to
 * scan_evidence, so a figure shown to an admin can be traced back to the exact responses
 * that produced it (Rule 9). The delegate is unaware; the calculator is unchanged.
 *
 * Read-only like everything else here: this decorator adds no method the interface lacks.
 *
 * What is recorded as the "response" is the mapped domain object ([List] of [GoogleUser],
 * [List] of [LicenceAssignment], [UsageReport]) -- our parsed view of what Google returned,
 * not the raw HTTP body. [GoogleWorkspaceClient] has no way to hand back the raw payload,
 * and this task cannot change that interface (Task 13 owns the HTTP client). For most
 * disputes this is enough -- the recorded object is a lossless re-encoding of the fields the
 * product actually used -- but it is not literally "what Google said": a field the mapper
 * dropped, or a transformation the mapper got wrong, would not show up here. If evidentiary
 * fidelity to the literal wire response ever matters, Task 13 should expose the raw body for
 * this decorator to record instead of (or alongside) the mapped object.
 */
class RecordingGoogleWorkspaceClient(
    private val delegate: GoogleWorkspaceClient,
    private val evidence: EvidenceRepository,
    private val tenantId: UUID,
    private val scanJobId: UUID,
    private val json: ObjectMapper = ObjectMapper().findAndRegisterModules(),
) : GoogleWorkspaceClient {

    override fun listUsers(): List<GoogleUser> =
        delegate.listUsers().also { record("directory", "users.list", emptyMap<String, Any>(), it) }

    override fun listLicenceAssignments(): List<LicenceAssignment> =
        delegate.listLicenceAssignments()
            .also { record("licensing", "licenseAssignments.listForProduct", emptyMap<String, Any>(), it) }

    override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport =
        delegate.getUserUsageReport(date, parameters)
            .also {
                record(
                    "reports", "userUsageReport.get",
                    mapOf("date" to date.toString(), "parameters" to parameters), it,
                )
            }

    private fun record(api: String, endpoint: String, params: Any, response: Any) {
        evidence.record(
            tenantId, scanJobId, api, endpoint,
            json.writeValueAsString(params), json.writeValueAsString(response), 200,
        )
    }
}
