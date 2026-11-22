package com.licencereclaim.auth

import com.licencereclaim.agent.ActionRunner
import com.licencereclaim.agent.OpenProposalFigures
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.GrantScanStarter
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/**
 * Create-or-find a tenant by Google customer id, then land the freshly granted refresh token.
 * [TenantRepository.create] itself is `on conflict ... do nothing`, and
 * [CredentialRepository.save] is itself an upsert on `tenant_id` -- so calling [provision]
 * twice for the same customer id, whether from the same admin re-consenting or a different
 * admin at the same organisation, converges on exactly one tenant row with the latest refresh
 * token, never a duplicate.
 *
 * **A replaced grant is revoked.** When a *different* admin connects the same customer, their
 * token replaces the previous admin's, which we then no longer hold. Left alone, that grant
 * would stay authorised at Google with nothing here able to revoke it -- and disconnect would
 * report `revokedAtGoogle` while having revoked only the newest one. It is revoked once the new
 * grant is stored, best effort; the swap itself is serialised per tenant
 * ([CredentialRepository.replace]), so admins connecting at once cannot orphan one another's
 * grant (2026-10-10 audit). The *same* admin re-consenting is not revoked: Google revokes per
 * account and client, so that would kill the new token too.
 *
 * **The agent's emails follow the connecting admin** (pre-launch audit 2026-10-02, kept when the
 * change digest became the agent's routines). When another admin connects, every routine
 * addressed to someone else is switched off rather than left going to someone whose grant was
 * just replaced, who may have left the organisation. The new admin switches them back on for
 * themselves in Settings. (In step 1 every recipient is an admin who connected; a confirmed
 * finance contact, when one exists, will need its own rule.)
 *
 * **Approvals follow the grant they were given on.** An approval that waits (for a scope, a fresh scan, the daily rate)
 * must not run on another admin's grant. So in the transaction that swaps the credential, under the tenant lock the
 * executor claims under, approvals made by anyone but the new admin go back to being proposals for them to decide. In one
 * transaction, because the action sweep runs every minute and would otherwise find those approvals with the new grant.
 *
 * A repeat consent can, in principle, come back with no refresh token (Google issuing one is
 * not contractually guaranteed even with `access_type=offline&prompt=consent`) -- when that
 * happens the previously stored token is left in place rather than being overwritten with
 * nothing. From a *different* admin it is refused ([NoGrantToReplaceWithException]): there is nothing to swap in, and a
 * session recording them would be refused every write, disconnect included, by the guard that protects the stored admin's grant.
 */
@Component
class TenantProvisioner(
    private val tenants: TenantRepository,
    private val credentials: CredentialRepository,
    private val oauth: GoogleOAuthService,
    private val routines: AgentRoutineRepository,
    private val runner: ActionRunner,
    private val jobs: ScanJobRepository,
    private val proposals: ProposalRepository,
    private val figures: OpenProposalFigures,
    /** Starts the scan a security-read grant is for (ruling 390); a no-op where a test builds this by hand. */
    private val scans: GrantScanStarter = GrantScanStarter.NONE,
    /** Rulings 933 and 1041: whether the latest scan's read for a read grant was Google's "not allowed"; none where a test builds this by hand. */
    private val readDenied: ReadDenied = ReadDenied.NONE,
) {
    private val log = LoggerFactory.getLogger(TenantProvisioner::class.java)

    fun provision(token: TokenResponse): Tenant {
        val tenant = tenants.findByGoogleCustomerId(token.googleCustomerId)
            ?: tenants.create(token.googleCustomerId, token.primaryDomain)
        val refreshToken = token.refreshToken
        if (refreshToken != null) {
            // Swapped under a per-tenant lock, revoked after it commits (2026-10-10 audit): see
            // CredentialRepository.replace. Two admins connecting at once each displace a
            // different grant, so neither is left orphaned at Google.
            val displaced = jobs.inTenantLock(tenant.id) {
                // Read here: replace reports no displaced grant when the old token cannot be decrypted, and the admin has still changed.
                val previousAdmin = credentials.adminEmail(tenant.id)
                val replaced = credentials.replace(tenant.id, token.adminEmail, refreshToken, token.grantedScopes)
                if (previousAdmin != null && !previousAdmin.equals(token.adminEmail, ignoreCase = true)) {
                    val returned = proposals.returnApprovalsOfReplacedAdmin(tenant.id, token.adminEmail, Instant.now())
                    if (returned > 0) {
                        log.info("tenant {}: {} waiting approval(s) returned to the new admin", tenant.id, returned)
                        // An approved row keeps the figure it was approved at. Open again, it must say what is true now.
                        figures.refresh(tenant.id)
                    }
                }
                replaced
            }
            if (displaced != null && !displaced.adminEmail.equals(token.adminEmail, ignoreCase = true)) {
                val revoked = oauth.revokeToken(displaced.refreshToken)
                log.info("tenant {}: grant replaced by another admin; previous grant revokedAtGoogle={}", tenant.id, revoked)
            }
        } else {
            val holder = credentials.adminEmail(tenant.id)
            if (holder != null && !holder.trim().equals(token.adminEmail.trim(), ignoreCase = true)) throw NoGrantToReplaceWithException()
        }
        val others = routines.list(tenant.id)
            .filter { it.enabled && !it.recipient.trim().equals(token.adminEmail.trim(), ignoreCase = true) }
            .map { it.recipient }.distinct()
        if (others.isNotEmpty()) {
            // Per recipient read above, so a routine the new admin switches on meanwhile is never undone.
            val off = others.sumOf { routines.disableAllFor(tenant.id, it) }
            log.info("tenant {}: {} routine(s) switched off; another admin connected", tenant.id, off)
        }
        return tenant
    }

    /**
     * An incremental grant (agent spec §4.5) must come from the account whose credential this tenant
     * runs on: another account's refresh token would silently become the tenant's, and its scans
     * would run as someone who never connected. The customer id and the consenting email must both
     * match; otherwise nothing is stored and the new grant is revoked at Google -- unless that
     * consenting account already holds some tenant's stored grant ([CredentialRepository.holdsGrantFor],
     * the rule [GoogleOAuthService.exchange] applies): Google revokes per user and client, so revoking
     * would also kill that other tenant's working credential. Google does not always return a refresh
     * token on a repeat consent; the scopes are then recorded on the stored one, which an incremental
     * grant has widened on Google's side.
     *
     * Google's granular consent lets the admin untick any new scope: what was granted is stored
     * either way, and the result says whether every scope of [feature] is among it ([GrantResult.PARTIAL] if not, ruling 508).
     * For [GrantFeature.DIRECTORY_WRITE] the runner is woken only for [GrantResult.EXTENDED]. For [GrantFeature.SECURITY_READ] a
     * grant that added any of its scopes starts a scan at once, partial or not (ruling 390), so the reads it allowed run now.
     * Whose credential it is, is decided under the same lock as the write ([CredentialRepository.extendIfHeldBy]): the checks
     * before it are only the early answer.
     */
    fun extendGrant(tenantId: UUID, token: TokenResponse, feature: GrantFeature = GrantFeature.DIRECTORY_WRITE): GrantResult {
        val tenant = tenants.find(tenantId)
        val sameCustomer = tenant != null && tenant.googleCustomerId == token.googleCustomerId
        val heldBefore = if (sameCustomer) credentials.grantedScopes(tenantId) else emptyList()
        if (!sameCustomer || !credentials.extendIfHeldBy(tenantId, token.adminEmail, token.refreshToken, token.grantedScopes)) {
            val revoked = if (credentials.holdsGrantFor(token.adminEmail)) false else oauth.revokeToken(token.refreshToken ?: token.accessToken)
            log.warn("tenant {}: grant by another account refused; revokedAtGoogle={}", tenantId, revoked)
            return GrantResult.REFUSED
        }
        log.info("tenant {}: credential extended to {} scope(s) for {}", tenantId, token.grantedScopes.size, feature)
        val complete = feature.scopes.all { OAuthScopes.holds(token.grantedScopes, it) }
        when (feature) {
            // A transfer held for the scope (data transfer spec §6) runs as a suspension held for its scope does.
            GrantFeature.DIRECTORY_WRITE, GrantFeature.DATA_TRANSFER -> if (complete) runner.runSoon(tenantId)
            // Alert center spec §6, ruling 918, mobile devices spec §7, ruling 1020, and groups audit spec §5, ruling 950: read grants
            // like the security reads' one, so the same rule starts a scan.
            GrantFeature.SECURITY_READ, GrantFeature.ALERT_CENTER, GrantFeature.DEVICES_READ, GrantFeature.GROUPS_READ -> {
                val added = feature.scopes.any { OAuthScopes.holds(token.grantedScopes, it) && !OAuthScopes.holds(heldBefore, it) }
                // Ruling 933 (re-review R-1), extended to the device and groups reads by ruling 1041 (final review M-3): "Allow it
                // again" after Google refused the read adds no scope, but the admin asked for a new try: a complete grant then starts a
                // scan too, under the same rules as any grant's scan (ruling 390). The settings audit keeps its own rule (ruling 390).
                val retry = feature in RETRIED_READS && complete && !added &&
                    runCatching { readDenied.latestReadDenied(tenantId, feature) }.getOrDefault(false)
                if (added || retry) scans.startAfterGrant(tenantId)
            }
        }
        if (!complete) {
            log.warn("tenant {}: grant did not include every scope of {}", tenantId, feature)
            return GrantResult.PARTIAL
        }
        return GrantResult.EXTENDED
    }
}

/** Another admin consented and Google returned no refresh token, so the stored grant stays and they cannot be signed in on it. */
class NoGrantToReplaceWithException : RuntimeException("another admin connected and Google returned no refresh token")

/** The read grants whose "Allow it again" after Google's "not allowed" starts a scan though no scope is new (rulings 933, 1041). */
private val RETRIED_READS = setOf(GrantFeature.ALERT_CENTER, GrantFeature.DEVICES_READ, GrantFeature.GROUPS_READ)

/**
 * Rulings 933 and 1041: whether the tenant's latest finished scan's read for [GrantFeature] was Google's "not allowed": the alert read
 * (ruling 924), the device read (ruling 1031) or any part of the groups read. False for any other feature.
 */
fun interface ReadDenied {
    fun latestReadDenied(tenantId: UUID, feature: GrantFeature): Boolean

    companion object {
        val NONE = ReadDenied { _, _ -> false }
    }
}

/** What [TenantProvisioner.extendGrant] did with an incremental grant. */
enum class GrantResult {
    /** Stored, and every scope of the feature is among the granted scopes. */
    EXTENDED,

    /** Stored, but the admin did not tick every scope of the feature (Google's granular consent). */
    PARTIAL,

    /** From another account or customer: nothing stored. */
    REFUSED,
}
