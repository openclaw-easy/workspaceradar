package com.licencereclaim.api

import com.licencereclaim.agent.FindingProducers
import com.licencereclaim.api.dto.AdminAccountDto
import com.licencereclaim.api.dto.AdminAccountsViewDto
import com.licencereclaim.api.dto.AuthorizedAppDto
import com.licencereclaim.api.dto.AuthorizedAppsDto
import com.licencereclaim.api.dto.HygieneDto
import com.licencereclaim.api.dto.MailDnsDto
import com.licencereclaim.api.dto.SignInProtection
import com.licencereclaim.google.AppsState
import com.licencereclaim.hygiene.SeatHygiene
import com.licencereclaim.persistence.AdminAccountFact
import com.licencereclaim.persistence.AdminAccountRepository
import com.licencereclaim.persistence.AdminAccountScanRecord
import com.licencereclaim.persistence.CustomerReportRepository
import com.licencereclaim.persistence.MailDnsRecord
import com.licencereclaim.persistence.MailDnsRepository
import com.licencereclaim.api.dto.HygieneViewState
import com.licencereclaim.api.dto.SeatHygieneDto
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/hygiene` (docs/FEATURES.md, Batch 4 feature 4). Tenant-scoped like
 * every read: 401 without a session, 404 across tenants, 409 on a FAILED scan.
 */
@RestController
class HygieneController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val seats: SeatRepository,
    private val hygiene: HygieneRepository,
    private val engine: HygieneEngine,
    private val forwarding: com.licencereclaim.persistence.ForwardingRepository,
    private val adminAccounts: AdminAccountRepository,
    private val mailDns: MailDnsRepository,
    private val customerReports: CustomerReportRepository,
    private val gates: com.licencereclaim.config.FeatureGates,
    private val securityReads: com.licencereclaim.persistence.SecurityReadRepository,
) {
    private val log = org.slf4j.LoggerFactory.getLogger(HygieneController::class.java)

    @GetMapping("/api/v1/scans/{id}/hygiene")
    fun hygiene(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<HygieneDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        val scan = hygiene.scan(tenantId, id)
        val state = when {
            !finished -> HygieneViewState.PENDING
            scan == null -> HygieneViewState.NOT_RECORDED
            !scan.fetched -> HygieneViewState.UNAVAILABLE
            else -> HygieneViewState.READY
        }
        val rows = if (state == HygieneViewState.READY) hygiene.seats(tenantId, id) else emptyList()
        val accountScan = adminAccounts.scan(tenantId, id)
        val accountFacts = if (accountScan?.fetched == true && finished) adminAccounts.facts(tenantId, id) else emptyMap()
        val emails = if (rows.isEmpty()) emptyMap() else seats.emails(tenantId)
        // Settings audit spec §2: role names only with the gate on and the roles read on this scan.
        val roleNames = if (rows.isNotEmpty() && gates.securityReads(tenant)) {
            // Review fix 5: optional to the view; a failure reading the roles is "not read", never a failed page.
            runCatching { securityReads.roles(tenantId, id) }
                .onFailure { log.warn("roles could not be read for tenant {} scan {}: {}", tenantId, id, it.javaClass.name) }.getOrNull()
                ?.takeIf { it.read }?.let { r -> com.licencereclaim.security.RoleText.bySeat(r.rows, r.pathByUnit, tenant.timeZone) }
        } else null
        val fwdScan = forwarding.scan(tenantId, id)
        val fwdState = when {
            !finished -> HygieneViewState.PENDING
            fwdScan == null -> HygieneViewState.NOT_RECORDED
            !fwdScan.fetched -> HygieneViewState.UNAVAILABLE
            else -> HygieneViewState.READY
        }
        val forwardingView = com.licencereclaim.api.dto.ForwardingViewDto(
            state = fwdState,
            unavailableReason = fwdScan?.takeIf { !it.fetched }?.unavailableReason,
            windowStart = fwdScan?.windowStart,
            windowEnd = fwdScan?.windowEnd,
            events = if (fwdState == HygieneViewState.READY) {
                forwarding.rows(tenantId, id).map { com.licencereclaim.api.dto.ForwardingEventDto(it.actorEmail, it.destinationDomain, it.turnedOnAt) }
            } else {
                emptyList()
            },
        )
        return ResponseEntity.ok(
            HygieneDto(
                jobId = job.id,
                status = job.status,
                state = state,
                unavailableReason = scan?.takeIf { !it.fetched }?.unavailableReason,
                reportDate = scan?.reportDate,
                summary = if (state == HygieneViewState.READY) engine.summarise(rows) else null,
                seats = rows.map {
                    SeatHygieneDto(
                        seatId = it.seatId,
                        primaryEmail = emails[it.seatId] ?: "",
                        inReport = it.inReport,
                        twoSvEnrolled = it.twoSvEnrolled,
                        twoSvEnforced = it.twoSvEnforced,
                        adminRoles = it.adminRoles,
                        admin = it.admin,
                        authorizedApps = it.authorizedApps,
                        passwordStrength = it.passwordStrength,
                        passwordStrengthRaw = it.passwordStrengthRaw,
                        passwordLengthCompliant = it.passwordLengthCompliant,
                        lessSecureAppsAllowed = it.lessSecureAppsAllowed,
                        suspended = it.suspended,
                        archived = it.archived,
                        roleNames = roleNames?.let { names -> names[it.seatId].orEmpty() },
                    )
                }.sortedBy { it.primaryEmail },
                forwarding = forwardingView,
                strengthRead = scan?.strengthRead,
                adminAccounts = adminScan(finished, accountScan),
                admins = if (state == HygieneViewState.READY) admins(rows, emails, accountFacts) else emptyList(),
                mailDns = mailDnsView(finished, mailDns.find(tenantId, id)),
                apps = appsView(tenantId, id, finished),
            ),
        )
    }

    private fun viewState(finished: Boolean, recorded: Boolean, fetched: Boolean) = when {
        !finished -> HygieneViewState.PENDING
        !recorded -> HygieneViewState.NOT_RECORDED
        !fetched -> HygieneViewState.UNAVAILABLE
        else -> HygieneViewState.READY
    }

    private fun adminScan(finished: Boolean, r: AdminAccountScanRecord?) = AdminAccountsViewDto(
        // Ruling 473: a listing-wide reason is passed on with the stage fetched too (ruling 458), so the table can say why.
        viewState(finished, r != null, r?.fetched == true), r?.unavailableReason?.takeIf { finished }, r?.adminsOverCap ?: 0, r?.superAdminsOverCap ?: 0,
    )

    /** Active seats holding an admin role; the facts the stage read for each, if it asked. */
    private fun admins(rows: List<SeatHygiene>, emails: Map<UUID, String>, facts: Map<UUID, AdminAccountFact>): List<AdminAccountDto> =
        rows.filter { it.admin == true && !it.suspended && !it.archived }.map { h ->
            val f = facts[h.seatId]
            AdminAccountDto(
                seatId = h.seatId,
                primaryEmail = emails[h.seatId] ?: "",
                superAdmin = h.superAdmin,
                protection = protection(h),
                twoSvProtected = h.twoSvProtected,
                passkeysEnrolled = h.passkeysEnrolled,
                securityKeys = h.securityKeys,
                signInState = f?.signInState,
                signInMethods = f?.signInMethods.orEmpty(),
                phoneCodeAt = f?.phoneCodeAt,
                recoveryState = f?.recoveryState,
                recoveryEmailSet = f?.recoveryEmailSet,
                recoveryPhoneSet = f?.recoveryPhoneSet,
            )
        }.sortedBy { it.primaryEmail }

    private fun mailDnsView(finished: Boolean, r: MailDnsRecord?): MailDnsDto {
        fun strings(key: String) = (r?.details?.get(key) as? List<*>).orEmpty().filterIsInstance<String>()
        val state = viewState(finished, r != null, r?.fetched == true)
        val shown = r?.takeIf { state == HygieneViewState.READY }
        return MailDnsDto(
            state = state,
            unavailableReason = r?.takeIf { !it.fetched }?.unavailableReason,
            domain = r?.domain,
            checkedAt = r?.checkedAt,
            mx = shown?.mx, spf = shown?.spf, dmarc = shown?.dmarc, dmarcPolicy = shown?.dmarcPolicy, dmarcFoundAt = shown?.dmarcFoundAt, dkim = shown?.dkim,
            mxHosts = if (shown != null) strings("mx") else emptyList(),
            spfRecords = if (shown != null) strings("spf") else emptyList(),
            dmarcRecords = if (shown != null) strings("dmarc") else emptyList(),
            gaps = shown?.let(FindingProducers::mailDnsGaps).orEmpty(),
            omitted = shown?.details?.get("omitted") == true,
        )
    }

    private fun appsView(tenantId: UUID, jobId: UUID, finished: Boolean): AuthorizedAppsDto {
        val r = customerReports.find(tenantId, jobId)
        val listed = r?.appsState == AppsState.READ || r?.appsState == AppsState.NONE_LISTED
        val state = viewState(finished, r != null, listed)
        return AuthorizedAppsDto(
            state = state,
            readState = r?.appsState.takeIf { finished },
            unavailableReason = r?.takeIf { finished && !listed }?.appsUnavailableReason,
            reportDate = r?.appsReportDate.takeIf { finished },
            truncated = state == HygieneViewState.READY && r?.appsTruncated == true,
            apps = if (state == HygieneViewState.READY && r?.appsState == AppsState.READ) {
                customerReports.apps(tenantId, jobId).map { AuthorizedAppDto(it.name, it.users) }
            } else {
                emptyList()
            },
        )
    }

    companion object {
        /**
         * Spec 2026-11-20 §1.4 (ruling 453). Google saying 2SV does not protect the account wins: a key enrolled then is no
         * protection to show. Then a key known enrolled; then both counts known zero with 2SV known on; else unknown.
         */
        fun protection(h: SeatHygiene): SignInProtection {
            val twoSv = h.twoSvProtected ?: h.twoSvEnrolled
            return when {
                twoSv == false -> SignInProtection.NOT_PROTECTED
                (h.passkeysEnrolled ?: 0) > 0 || (h.securityKeys ?: 0) > 0 -> SignInProtection.KEY
                h.passkeysEnrolled == 0 && h.securityKeys == 0 && twoSv == true -> SignInProtection.TWO_SV_NO_KEY
                else -> SignInProtection.UNKNOWN
            }
        }
    }
}
