package com.licencereclaim.scan

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.OrgUnitListing
import com.licencereclaim.google.PolicyListing
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.RoleListing
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ForwardingRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.SecurityReadRepository
import com.licencereclaim.persistence.SecurityReadScanRecord
import com.licencereclaim.persistence.SecurityReadStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.security.OrgUnitTree
import com.licencereclaim.security.RoleMatcher
import com.licencereclaim.security.SettingsEvidence
import com.licencereclaim.security.SettingsReducer
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Settings audit spec §1-§2: the org units, the ten settings and the admin roles, after [AdminLogStage] and isolated like it
 * ([ScanOrchestrator] calls it in its own try/catch), so it never fails a scan. It reads the roster and this scan's
 * forwarding and mail-app rows and writes only its own four tables: it never writes a verdict, a savings line or a price,
 * and nothing in dormancy, pricing or the totals reads what it stores (Rules 2 and 3, ruling 512).
 *
 * Each read runs only with the gate on for the tenant ([FeatureGates.securityReads]) and its scope held; a scope not held is
 * `NOT_GRANTED` and no request is made. With the gate off the stage asks Google nothing and stores nothing (ruling 519), so a
 * scan is exactly what it was before. Without the org units no setting can be placed, so the Policy read is not spent
 * (ruling 520).
 */
@Component
class SecurityReadStage(
    private val repo: SecurityReadRepository,
    private val gates: FeatureGates,
    private val credentials: CredentialRepository,
    private val forwarding: ForwardingRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    /**
     * Batch 1 review 1 (ruling 538): the scopes this scan's token can carry, read before its first Google request. A token is
     * minted once per scan, so a scope granted after this is not on it: the stage treats it as not granted and asks nothing.
     * Null with the gate off for the tenant: the stage does not run.
     */
    fun scopesAtStart(tenant: Tenant): List<String>? = if (gates.securityReads(tenant)) credentials.grantedScopes(tenant.id) else null

    /** Whether a read scope was granted after [atStart]: this scan could not use it, so one more scan should (ruling 538). */
    fun grantedSince(tenant: Tenant, atStart: Collection<String>): Boolean {
        if (!gates.securityReads(tenant)) return false
        val now = credentials.grantedScopes(tenant.id)
        return OAuthScopes.SECURITY_READ.any { OAuthScopes.holds(now, it) && !OAuthScopes.holds(atStart, it) }
    }

    /**
     * [snapshotDate]: the usage report's date this scan read, as the hygiene and edition stages receive it; the mail-app
     * evidence's window ends there (`scan_job.usage_snapshot_date` is set only when the scan finishes, after this stage).
     * [granted]: the scopes held when the scan started ([scopesAtStart]); a test may leave it to the stored ones.
     */
    fun run(
        tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, snapshotDate: LocalDate, roster: Roster,
        granted: Collection<String> = credentials.grantedScopes(tenant.id),
    ) {
        if (!gates.securityReads(tenant)) return
        fun holds(scope: String) = OAuthScopes.holds(granted, scope)
        val scanStart = (job.startedAt ?: clock.instant()).truncatedTo(ChronoUnit.SECONDS)

        val orgUnits = if (holds(OAuthScopes.ORG_UNITS_READ)) client.getOrgUnits() else null
        val roles = if (holds(OAuthScopes.ROLES_READ)) client.getRoles() else null
        val policies: PolicyListing? = when {
            !holds(OAuthScopes.POLICIES_READ) -> null
            orgUnits?.fetched != true -> PolicyListing.unavailable(PolicySettings.TYPES, NO_ORG_UNITS)
            else -> client.getPolicies(PolicySettings.TYPES, POLICY_BUDGET)
        }

        val tree = orgUnits?.takeIf { it.fetched }?.let { OrgUnitTree(it.units) }
        val verdicts = if (tree != null && policies != null) {
            val evidence = evidence(tenant, job, snapshotDate, roster)
            val education = roster.licences.any { it.skuName.contains("Education", ignoreCase = true) }
            PolicySettings.checksFullyIn(policies.readTypes).flatMap { check ->
                SettingsReducer.verdicts(check, policies.policies, tree, evidence, scanStart, education)
            }
        } else emptyList()
        val seatByGoogleId = roster.users.associate { it.id to ReclamationCalculator.seatIdFor(tenant.id, it.id) }
        val roleRows = roles?.let { RoleMatcher.match(it, seatByGoogleId) }.orEmpty()

        val record = SecurityReadScanRecord(
            orgUnits = orgUnitStatus(orgUnits),
            settings = settingsStatus(policies),
            roles = roleStatus(roles),
            readTypes = policies?.readTypes.orEmpty(),
            unreadTypes = policies?.unreadTypes ?: PolicySettings.TYPES.toSet(),
            notReadableTypes = policies?.notReadableTypes.orEmpty(),
            readAt = clock.instant().truncatedTo(ChronoUnit.SECONDS),
        )
        repo.save(tenant.id, job.id, record, tree?.units.orEmpty(), verdicts, roleRows)
        // The first preview run's check (docs/OAUTH-VERIFICATION.md): why each type was not read, by type and Google's reason
        // code only; the stored row keeps the types, not the reasons. Ids and codes, never a value from the domain.
        val unreadReasons = policies?.reasonByType?.filterKeys { it !in record.readTypes }?.toSortedMap().orEmpty()
        log.info(
            "security reads for scan {} tenant {}: orgUnits={} settings={} roles={}; read {} of {} types; unread reasons {}; org units reason {}; roles reason {}",
            job.id, tenant.id, record.orgUnits, record.settings, record.roles, record.readTypes.size, PolicySettings.TYPES.size, unreadReasons,
            orgUnits?.reason, roles?.reason,
        )
    }

    /** The stage failed as a whole: everything unknown on this scan, never "fine". Nothing when the gate is off. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob) {
        if (!gates.securityReads(tenant)) return
        repo.save(
            tenant.id, job.id,
            SecurityReadScanRecord(
                SecurityReadStatus.FAILED, SecurityReadStatus.FAILED, SecurityReadStatus.FAILED,
                emptySet(), PolicySettings.TYPES.toSet(), emptySet(), clock.instant().truncatedTo(ChronoUnit.SECONDS),
            ),
            emptyList(), emptyList(), emptyList(),
        )
    }

    /**
     * Spec §1.4, ruling 376, by org unit path: seats this scan's sign-in log shows forwarding mail outside the domain (the rows
     * the `MAIL_FORWARDED_OUTSIDE` finding is made from), and seats this scan saw using IMAP or POP in the usage window.
     */
    private fun evidence(tenant: Tenant, job: ScanJob, snapshotDate: LocalDate, roster: Roster): SettingsEvidence {
        val pathByEmail = roster.users.associate { it.primaryEmail.trim().lowercase() to it.orgUnitPath }
        val pathBySeat = roster.users.associate { ReclamationCalculator.seatIdFor(tenant.id, it.id) to it.orgUnitPath }
        val forwarders = if (forwarding.scan(tenant.id, job.id)?.fetched == true) {
            forwarding.rows(tenant.id, job.id).map { it.actorEmail.trim().lowercase() }.distinct().mapNotNull { pathByEmail[it] }
        } else emptyList()
        val mailApps = repo.mailAppUse(tenant.id, job.id, snapshotDate)
        return SettingsEvidence(
            forwardingOutsideSeats = forwarders.groupingBy { it }.eachCount(),
            imapUsedIn = mailApps["imap"].orEmpty().mapNotNull { pathBySeat[it] }.toSet(),
            popUsedIn = mailApps["pop"].orEmpty().mapNotNull { pathBySeat[it] }.toSet(),
        )
    }

    private fun orgUnitStatus(l: OrgUnitListing?) = when {
        l == null -> SecurityReadStatus.NOT_GRANTED
        l.fetched -> SecurityReadStatus.READ
        l.reason == PERMISSION_DENIED -> SecurityReadStatus.PERMISSION_DENIED
        else -> SecurityReadStatus.FAILED
    }

    private fun roleStatus(l: RoleListing?) = when {
        l == null -> SecurityReadStatus.NOT_GRANTED
        l.fetched -> SecurityReadStatus.READ
        l.reason == PERMISSION_DENIED -> SecurityReadStatus.PERMISSION_DENIED
        else -> SecurityReadStatus.FAILED
    }

    /** Ruling 388: a 403 is the whole read refused; a disabled API, no org units or anything else is FAILED ("could not read"). */
    private fun settingsStatus(l: PolicyListing?) = when {
        l == null -> SecurityReadStatus.NOT_GRANTED
        l.readTypes.size == PolicySettings.TYPES.size -> SecurityReadStatus.READ
        l.readTypes.isNotEmpty() -> SecurityReadStatus.PARTIAL
        l.reasonByType.values.any { it == PERMISSION_DENIED } -> SecurityReadStatus.PERMISSION_DENIED
        else -> SecurityReadStatus.FAILED
    }

    companion object {
        private val log = org.slf4j.LoggerFactory.getLogger(SecurityReadStage::class.java)

        /** Ruling 373. */
        val POLICY_BUDGET: Duration = Duration.ofSeconds(90)
        const val NO_ORG_UNITS = "NO_ORG_UNITS"
        private const val PERMISSION_DENIED = "PERMISSION_DENIED"
    }
}
