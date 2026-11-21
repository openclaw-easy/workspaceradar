package com.licencereclaim.api

import com.licencereclaim.api.dto.TokenChangeDto
import com.licencereclaim.api.dto.TokenLogDto
import com.licencereclaim.api.dto.TokenRequestDto
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.TokenLogEvents
import com.licencereclaim.google.TokenNameRead
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.persistence.TokenLogRepository
import com.licencereclaim.tokenlog.TokenLogAggregator
import com.licencereclaim.tokenlog.TokenLogState
import com.licencereclaim.tokenlog.TokenLogView
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

/**
 * Token log spec §5: one scan's token read, for Security. The Security screen's entitlement, as the Drive view: 401 without a
 * session, 404 for another tenant's scan, 409 on a FAILED one. With `TOKEN_LOG_ENABLED` off, `{state: OFF}` and nothing else
 * (ruling 817). Stored rows only; nothing here calls Google. Rows only for a READ or PARTIAL read, and a part's rows only when
 * its own name was read (ruling 824).
 */
@RestController
class TokenLogController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val repo: TokenLogRepository,
    private val gates: FeatureGates,
) {
    @GetMapping("/api/v1/scans/{jobId}/token-log")
    fun tokenLog(@PathVariable jobId: UUID, http: HttpServletRequest): ResponseEntity<TokenLogDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, jobId) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        if (!gates.tokenLog(tenant)) return ResponseEntity.ok(TokenLogDto(TokenLogState.OFF))

        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        val scan = if (finished) repo.scan(tenantId, jobId) else null
        val state = TokenLogView.state(scan, finished, enabled = true)
        if (state != TokenLogState.READ && state != TokenLogState.PARTIAL) {
            return ResponseEntity.ok(TokenLogDto(state, refusedReason = if (state == TokenLogState.REFUSED) TokenLogView.refusedReason(scan) else null))
        }
        val zone = tenant.timeZone
        fun day(at: Instant?) = at?.atZone(zone)?.toLocalDate()
        fun shown(read: TokenNameRead) = read == TokenNameRead.READ || read == TokenNameRead.PARTIAL
        val requestsRead = TokenLogView.nameState(scan, TokenLogEvents.REQUEST)
        val grantsRead = TokenLogView.nameState(scan, TokenLogEvents.AUTHORIZE)
        val revokesRead = TokenLogView.nameState(scan, TokenLogEvents.REVOKE)
        val apps = repo.apps(tenantId, jobId).sortedWith(TokenLogAggregator.ORDER)
        val requested = if (shown(requestsRead)) {
            apps.filter { it.requests > 0 && it.lastRequestedAt != null }
                .map { TokenRequestDto(it.appName, it.clientId, it.requesters, it.requests, day(it.lastRequestedAt)!!, peopleAtLeast = it.unidentifiedRequests > 0) }
        } else emptyList()
        val changed = apps.mapNotNull { r ->
            val grants = if (shown(grantsRead)) r.grants else 0
            val removals = if (shown(revokesRead)) r.revokes else 0
            if (grants == 0 && removals == 0) return@mapNotNull null
            TokenChangeDto(
                r.appName, r.clientId, if (grants > 0) r.granters else 0, grants, if (grants > 0) day(r.lastGrantedAt) else null,
                removals, if (removals > 0) day(r.lastRevokedAt) else null,
                peopleAtLeast = grants > 0 && r.unidentifiedGrants > 0,
            ) to latest(if (grants > 0) r.lastGrantedAt else null, if (removals > 0) r.lastRevokedAt else null)
        }.sortedWith(compareByDescending<Pair<TokenChangeDto, Instant?>> { it.second }.thenBy { it.first.name?.lowercase() ?: "￿" })
            .map { it.first }
        return ResponseEntity.ok(
            TokenLogDto(
                state = state,
                windowStart = scan!!.windowStart.atZone(zone).toLocalDate(),
                windowEnd = scan.windowEnd.atZone(zone).toLocalDate(),
                requestsRead = requestsRead, grantsRead = grantsRead, revokesRead = revokesRead,
                requested = requested, changed = changed, moreApps = scan.moreApps, unattributed = scan.unattributedEvents,
                unattributedRequests = if (shown(requestsRead)) scan.unattributedRequests else 0,
                unattributedChanges = (if (shown(grantsRead)) scan.unattributedGrants else 0) + (if (shown(revokesRead)) scan.unattributedRevokes else 0),
            ),
        )
    }

    private fun latest(a: Instant?, b: Instant?): Instant? = listOfNotNull(a, b).maxOrNull()
}
