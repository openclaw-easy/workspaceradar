package com.licencereclaim.scan

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.MobileDeviceListing
import com.licencereclaim.google.MobileDeviceRead
import com.licencereclaim.google.MobileDeviceReadState
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.DeviceAccountState
import com.licencereclaim.persistence.MobileDeviceRepository
import com.licencereclaim.persistence.MobileDeviceRow
import com.licencereclaim.persistence.MobileDeviceScanRecord
import com.licencereclaim.persistence.MobileDeviceScanStatus
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.temporal.ChronoUnit

/**
 * Mobile devices spec (2026-11-21) §2-§4: the `mobiledevices.list` read, isolated like every optional stage ([ScanOrchestrator]
 * calls it in its own try/catch), so it can never fail a scan. It writes only its two tables: never a verdict, a savings line or a
 * price, and nothing in dormancy, pricing or the totals reads what it stores (Rule 2).
 *
 * Off for the tenant ([FeatureGates.mobileDevices]) the stage is not entered: no request, no row (ruling 1001). On, without the
 * scope on the scan's token, it stores NOT_GRANTED and asks nothing. Its one log line holds states, codes and counts: never an
 * address, a model or a device id (ruling 1023).
 */
@Component
class MobileDeviceStage(
    private val repo: MobileDeviceRepository,
    private val gates: FeatureGates,
    private val credentials: CredentialRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun enabled(tenant: Tenant): Boolean = gates.mobileDevices(tenant)

    /** As [SecurityReadStage.scopesAtStart] (ruling 1020): what the scan's token can carry, read before its first request. Null with the gate off. */
    fun scopesAtStart(tenant: Tenant): List<String>? = if (enabled(tenant)) credentials.grantedScopes(tenant.id) else null

    /** Whether the device scope was granted after [atStart]: this scan could not use it, so one more scan should (ruling 1020). */
    fun grantedSince(tenant: Tenant, atStart: Collection<String>): Boolean =
        enabled(tenant) && OAuthScopes.holds(credentials.grantedScopes(tenant.id), OAuthScopes.DEVICES_READ) && !OAuthScopes.holds(atStart, OAuthScopes.DEVICES_READ)

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, roster: Roster, granted: Collection<String> = credentials.grantedScopes(tenant.id)) {
        if (!enabled(tenant)) return
        if (!OAuthScopes.holds(granted, OAuthScopes.DEVICES_READ)) {
            repo.save(tenant.id, job.id, MobileDeviceScanRecord(MobileDeviceScanStatus.NOT_GRANTED, null, now(), 0, 0, 0), emptyList())
            log.info("mobile devices for scan {} tenant {}: status=NOT_GRANTED, no request", job.id, tenant.id)
            return
        }
        val listing = client.getMobileDevices(MobileDeviceRead.BUDGET, roster.users.map { it.primaryEmail.trim().lowercase() }.toSet())
        val (rows, unmatched) = match(tenant, listing, roster)
        val record = MobileDeviceScanRecord(status(listing), listing.reason, now(), listing.devices.size, listing.pages, unmatched)
        repo.save(tenant.id, job.id, record, if (record.shown) rows else emptyList())
        log.info(
            "mobile devices for scan {} tenant {}: status={} reason={} pages={} devices={} rows={} unmatched={}",
            job.id, tenant.id, record.status, record.reason, record.pages, record.devicesSeen, rows.size, unmatched,
        )
    }

    /** The stage threw: the whole read unknown on this scan, never "no devices". Nothing with the gate off. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        if (!enabled(tenant)) return
        repo.save(tenant.id, job.id, MobileDeviceScanRecord(MobileDeviceScanStatus.FAILED, reason, now(), 0, 0, 0), emptyList())
    }

    private fun now() = clock.instant().truncatedTo(ChronoUnit.SECONDS)

    companion object {
        private val log = LoggerFactory.getLogger(MobileDeviceStage::class.java)
        const val STAGE_ERROR = "MOBILE_DEVICES_STAGE_ERROR"

        /** Ruling 1007: a refusal is Google's no (the privilege, the API off, the scope gone); anything else unread is FAILED. */
        fun status(l: MobileDeviceListing): MobileDeviceScanStatus = when (l.state) {
            MobileDeviceReadState.READ -> MobileDeviceScanStatus.READ
            MobileDeviceReadState.PARTIAL -> MobileDeviceScanStatus.PARTIAL
            MobileDeviceReadState.UNREAD -> when {
                l.reason == MobileDeviceRead.PERMISSION_DENIED || l.reason?.startsWith(MobileDeviceRead.REFUSED) == true -> MobileDeviceScanStatus.REFUSED
                else -> MobileDeviceScanStatus.FAILED
            }
        }

        /**
         * Ruling 1005: each device to every roster seat whose primary address it lists (lower-cased), with that seat's state; a
         * device that matches none is counted, not kept. Returns the rows and the unmatched count.
         */
        fun match(tenant: Tenant, listing: MobileDeviceListing, roster: Roster): Pair<List<MobileDeviceRow>, Int> {
            val byEmail = roster.users.associateBy { it.primaryEmail.trim().lowercase() }
            var unmatched = 0
            val rows = listing.devices.flatMap { d ->
                val users = d.emails.mapNotNull { byEmail[it.trim().lowercase()] }.distinctBy { it.id }
                if (users.isEmpty()) unmatched++
                users.map { u ->
                    MobileDeviceRow(
                        seatId = ReclamationCalculator.seatIdFor(tenant.id, u.id),
                        accountState = when {
                            u.archived -> DeviceAccountState.ARCHIVED
                            u.suspended -> DeviceAccountState.SUSPENDED
                            else -> DeviceAccountState.ACTIVE
                        },
                        type = d.type, model = d.model, os = d.os, status = d.status, lastSyncAt = d.lastSyncAt,
                        compromised = d.compromised, encryption = d.encryption,
                    )
                }
            }
            return rows to unmatched
        }
    }
}
