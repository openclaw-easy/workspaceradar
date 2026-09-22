package com.licencereclaim.api

import com.licencereclaim.persistence.TenantMismatchException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import java.util.UUID

/**
 * [ApiExceptionHandler.handleTenantMismatch] is never exercised by [ApiTest]'s cross-tenant
 * scenarios -- those all resolve to 404 earlier, via a plain `find(tenantId, id) == null`
 * check in the controller itself (see e.g. [ScanController.getScan]), so the exception this
 * handler exists for never actually reaches the API boundary through today's read paths. It
 * is real code, guarding a real (if currently unreached by any HTTP request) write-side
 * invariant -- see [TenantMismatchException]'s own KDoc -- so this is a direct unit test of
 * the handler rather than an HTTP-level one.
 *
 * The one thing worth asserting is the class KDoc's own claim: 403 would confirm the job id
 * exists at all, under someone else's tenant, so the body here must say nothing job- or
 * tenant-identifying -- unlike [ApiExceptionHandler.handleBadRequest], which deliberately does
 * echo its exception's message. [TenantMismatchException]'s message contains both the job id
 * and the tenant id, so asserting the body does NOT contain either is what actually proves the
 * handler does not just forward [Throwable.message] the way its sibling does.
 */
class ApiExceptionHandlerTest {

    private val handler = ApiExceptionHandler()

    @Test
    fun `a cross-tenant mismatch maps to 404 with a generic body, never the job or tenant id`() {
        val jobId = UUID.randomUUID()
        val tenantId = UUID.randomUUID()
        val exception = TenantMismatchException(jobId, tenantId)

        val response = handler.handleTenantMismatch(exception)

        assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(response.body).isEqualTo(mapOf("error" to "not_found"))
        val bodyAsString = response.body.toString()
        assertThat(bodyAsString).doesNotContain(jobId.toString())
        assertThat(bodyAsString).doesNotContain(tenantId.toString())
    }
}
