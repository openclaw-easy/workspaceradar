package com.licencereclaim.auth

import com.licencereclaim.analytics.FunnelAnalytics
import com.licencereclaim.analytics.FunnelEvent
import com.licencereclaim.analytics.LandingViewFilter
import com.licencereclaim.analytics.TrafficSource
import com.licencereclaim.api.adminEmail
import com.licencereclaim.api.tenantId
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.NotSuperAdminException
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.web.ServerProperties
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.UriComponentsBuilder
import java.io.Serializable
import java.time.Instant
import java.util.UUID

/**
 * The two legs of the browser-facing OAuth dance. `state` is generated per authorize call and
 * stashed in the session rather than trusted from the callback's query string alone --
 * a callback whose `state` doesn't match what this session itself put there is a forged or
 * replayed request, and is rejected before the authorization `code` is ever exchanged (an
 * exchange call is not idempotent from Google's side, so a code must never be spent on an
 * unverified callback). The comparison itself is constant-time ([PendingConnects.take]); there
 * is no practical timing oracle on a per-session nonce, but the check costs nothing.
 *
 * There is no Spring Security on the classpath, so nothing rotates the session id for us.
 * Without that rotation, a session cookie planted in a victim's browser *before* consent --
 * which is unauthenticated and worthless on its own -- would become authenticated the moment
 * the victim completes consent on it, and could then read the victim's licence data. A
 * successful callback therefore calls [HttpServletRequest.changeSessionId] on the very same
 * pre-auth session, before it is ever marked authenticated by [TENANT_ATTRIBUTE].
 *
 * A callback carrying `error` (the admin clicked Cancel on Google's consent screen) is
 * reported as a declined consent, distinctly from an invalid/expired state -- this product's
 * whole wedge is effortless connection, and a misleading error at that exact moment undermines
 * it more than most bugs would.
 *
 * **Every refusal lands back in the app, never on a bare error page.** The callback is the
 * very first thing a new admin sees after Google, so each outcome redirects to
 * `/?connect_error=<code>` ([ConnectError]) and the Connect screen explains it in words. A
 * bare container 403/500 here -- which is what a personal Gmail account, a non-super-admin
 * or a reloaded callback used to get -- reads as "this product is broken".
 *
 * **PKCE.** [authorize] also stores an S256 code verifier next to `state`, and only that
 * session can complete the exchange (see [GoogleOAuthService.exchange]). Several Connects can be
 * pending at once, each with its own verifier ([PendingConnects], 2026-10-10 audit), so a
 * second tab no longer breaks the first.
 *
 * Google can grant a *subset* of [GoogleOAuthService.SCOPES] (a partial consent). Provisioning
 * that anyway would create a tenant that looks connected right up until its first scan hits a
 * 403 far from this cause. [GoogleOAuthService.exchange] itself detects this and throws
 * [PartialScopeGrantException] -- this controller only catches it and reports its message, it
 * does not recompute the missing set; see that exception's KDoc for why the check has to live
 * inside `exchange`, before the Directory customer-id lookup, rather than out here afterward.
 *
 * **Pre-auth sessions are short-lived** (pre-launch audit 2026-10-02). [authorize] creates a
 * server session for anyone who asks, so a flood of anonymous requests at the container's
 * normal idle timeout could exhaust the single task's memory. The pre-auth session idles out
 * after [PRE_AUTH_SESSION_TIMEOUT_SECONDS]; a successful callback restores the configured
 * `server.servlet.session.timeout` ([serverProperties]; 12 hours in application.yml, so a
 * signed-in admin is signed out by age, never by a tab that stopped polling), read from
 * configuration so the two can never drift apart.
 */
@RestController
class OAuthController(
    private val oauth: GoogleOAuthService,
    private val provisioner: TenantProvisioner,
    private val serverProperties: ServerProperties = ServerProperties(),
    private val analytics: FunnelAnalytics = FunnelAnalytics.NONE,
    /**
     * Whether the app may ask Google for a feature's scopes for this tenant ([FeatureGates.grantEnabled]); read per request,
     * so the grant endpoint does not exist for a feature while it may not.
     */
    private val grantEnabled: (UUID, GrantFeature) -> Boolean = { _, _ -> true },
    /** Only for the stored admin's email when a session predates [ADMIN_EMAIL_ATTRIBUTE]; null in the unit tests. */
    private val credentials: CredentialRepository? = null,
) {

    /** What Spring uses: the same controller with the feature gates and the credential store wired in. */
    @Autowired
    constructor(
        oauth: GoogleOAuthService,
        provisioner: TenantProvisioner,
        serverProperties: ServerProperties,
        analytics: FunnelAnalytics,
        gates: FeatureGates,
        tenants: TenantRepository,
        credentials: CredentialRepository,
    ) : this(
        oauth, provisioner, serverProperties, analytics,
        { tenantId, feature -> tenants.find(tenantId)?.let { gates.grantEnabled(it, feature) } ?: false },
        credentials,
    )

    private val log = LoggerFactory.getLogger(OAuthController::class.java)

    /** The reasons a connect can fail, as the `connect_error` value the frontend reads. */
    enum class ConnectError(val code: String) {
        CANCELLED("cancelled"),
        INVALID_STATE("invalid_state"),
        PARTIAL_SCOPES("partial_scopes"),
        NOT_WORKSPACE("not_workspace"),
        NOT_SUPER_ADMIN("not_super_admin"),
        FAILED("failed"),
    }

    @GetMapping("/oauth2/authorize")
    fun authorize(request: HttpServletRequest, response: HttpServletResponse) {
        val session = request.getSession(true)
        // A signed-in admin reconnecting keeps their session's normal lifetime, and is not the funnel.
        if (session.getAttribute(TENANT_ATTRIBUTE) == null) {
            session.maxInactiveInterval = PRE_AUTH_SESSION_TIMEOUT_SECONDS
            // Crawlers and scripts following the link in the static page are not a click.
            if (!LandingViewFilter.isCrawler(request.getHeader("User-Agent"))) {
                val source = funnelSource(request)
                session.setAttribute(FUNNEL_ATTRIBUTE, FunnelMark(source))
                analytics.record(FunnelEvent.CONNECT_CLICK, source, null)
            }
        }
        val state = UUID.randomUUID().toString()
        val verifier = GoogleOAuthService.newCodeVerifier()
        // Added to, not replaced: Connect open in another tab keeps working (2026-10-10 audit).
        val pending = (session.getAttribute(PENDING_CONNECTS_ATTRIBUTE) as? PendingConnects) ?: PendingConnects()
        pending.add(state, verifier, Instant.now())
        session.setAttribute(PENDING_CONNECTS_ATTRIBUTE, pending)
        response.sendRedirect(oauth.authorizationUrl(state, GoogleOAuthService.codeChallenge(verifier)))
    }

    /**
     * Agent spec §4.5, settings audit spec §5: asks Google for [feature]'s scopes, from a signed-in session only, and comes back
     * to [returnPath]. No `feature` is [GrantFeature.DIRECTORY_WRITE], so links in emails already sent keep working; an unknown
     * feature, or one off for the tenant, is 404 (ruling 509).
     */
    @GetMapping("/oauth2/grant")
    fun grant(
        @RequestParam(name = "return", required = false) returnPath: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
        @RequestParam(name = "feature", required = false) featureName: String? = null,
    ) {
        val feature = GrantFeature.fromParameter(featureName) ?: run { response.status = 404; return }
        // Followed from a page left open past the session's life, or an old email: a bare 401 is a blank page, so back to Connect, which says why.
        val expired = { refuse(response, ConnectError.INVALID_STATE, null) }
        val tenantId = request.tenantId() ?: return expired()
        if (!grantEnabled(tenantId, feature)) { response.status = 404; return }
        val session = request.getSession(false)!!
        val adminEmail = request.adminEmail() ?: credentials?.adminEmail(tenantId) ?: return expired()
        val state = UUID.randomUUID().toString()
        val verifier = GoogleOAuthService.newCodeVerifier()
        val pending = (session.getAttribute(PENDING_CONNECTS_ATTRIBUTE) as? PendingConnects) ?: PendingConnects()
        pending.add(state, verifier, Instant.now())
        session.setAttribute(PENDING_CONNECTS_ATTRIBUTE, pending)
        // Added to, not replaced: a second grant in the same session must not strand the first (its callback would reach Connect).
        val marks = (session.getAttribute(GRANT_MARKS_ATTRIBUTE) as? GrantMarks) ?: GrantMarks()
        marks.put(state, GrantMark(tenantId, state, safeReturnPath(returnPath), feature))
        session.setAttribute(GRANT_MARKS_ATTRIBUTE, marks)
        response.sendRedirect(oauth.grantUrl(state, GoogleOAuthService.codeChallenge(verifier), adminEmail, feature))
    }

    /** Only a path on this site: starts with one slash, not two, no scheme. Anything else is Home. */
    internal fun safeReturnPath(raw: String?): String =
        raw?.takeIf { it.startsWith("/") && !it.startsWith("//") && !it.contains("\\") && it.length <= 512 } ?: "/home"

    @GetMapping("/oauth2/callback")
    fun callback(
        @RequestParam(required = false) state: String?,
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) error: String?,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        // Never creates a session: a callback without one cannot carry a state we issued.
        val session = request.getSession(false)
        // Single-use: the matching state, if any, is consumed here whatever happens next; any
        // other tab's pending state is left for that tab.
        val pending = session?.getAttribute(PENDING_CONNECTS_ATTRIBUTE) as? PendingConnects
        val verifier = if (state != null) pending?.take(state, Instant.now()) else null
        if (pending != null) {
            if (pending.isEmpty()) session.removeAttribute(PENDING_CONNECTS_ATTRIBUTE) else session.setAttribute(PENDING_CONNECTS_ATTRIBUTE, pending)
        }
        // An incremental grant started by [grant] for this very state: it extends the signed-in
        // tenant's credential and never signs anyone in, so it is finished here, apart from Connect.
        // The mark is looked up by the state presented, so any grant state -- the first tab's or the
        // second's, even one whose pending entry lapsed (finishGrant then refuses) -- routes here and
        // never into provisioning.
        val marks = session?.getAttribute(GRANT_MARKS_ATTRIBUTE) as? GrantMarks
        val grant = if (state != null) marks?.take(state) else null
        if (marks != null) {
            if (marks.isEmpty()) session.removeAttribute(GRANT_MARKS_ATTRIBUTE) else session.setAttribute(GRANT_MARKS_ATTRIBUTE, marks)
        }
        if (grant != null) {
            return finishGrant(grant, session.getAttribute(TENANT_ATTRIBUTE) as? UUID, code, error, verifier, response)
        }
        // Set only by a signed-out authorize: this callback is a new connection, part of the funnel.
        val funnel = session?.getAttribute(FUNNEL_ATTRIBUTE) as? FunnelMark
        session?.removeAttribute(FUNNEL_ATTRIBUTE)
        val refuseWith = { reason: ConnectError -> refuse(response, reason, funnel) }

        if (error != null) {
            // `error` is attacker-controllable: log it only if it has the shape of an OAuth error code,
            // so a CR/LF in it cannot forge a log line.
            log.info("OAuth callback: admin did not complete consent (error={})", error.takeIf { it.matches(OAUTH_ERROR_CODE) } ?: "<unrecognised>")
            return refuseWith(ConnectError.CANCELLED)
        }

        // A verifier is found only for a state this session issued (compared in constant time).
        if (session == null || verifier == null || code == null) {
            log.warn("OAuth callback rejected: state mismatch or missing authorization code")
            return refuseWith(ConnectError.INVALID_STATE)
        }

        val token = try {
            oauth.exchange(code, verifier)
        } catch (e: PartialScopeGrantException) {
            log.warn("OAuth callback rejected: ${e.message}")
            return refuseWith(ConnectError.PARTIAL_SCOPES)
        } catch (e: NotWorkspaceAccountException) {
            log.warn("OAuth callback rejected: the consenting account is not a Google Workspace account")
            return refuseWith(ConnectError.NOT_WORKSPACE)
        } catch (e: NotSuperAdminException) {
            log.warn("OAuth callback rejected: the consenting account is not a super administrator")
            return refuseWith(ConnectError.NOT_SUPER_ADMIN)
        } catch (e: Exception) {
            // A spent or expired code (a reloaded callback), Google unreachable, a Directory
            // lookup that failed. The exception type only: messages can carry Google's text.
            log.warn("OAuth callback failed: {}", e.javaClass.simpleName)
            return refuseWith(ConnectError.FAILED)
        }

        val tenant = try {
            provisioner.provision(token)
        } catch (e: Exception) {
            // A database error can repeat the values it was writing (the admin's email, the
            // customer id): the exception type only, as for the exchange failures above.
            log.warn("OAuth callback failed while provisioning the tenant: {}", e.javaClass.simpleName)
            return refuseWith(ConnectError.FAILED)
        }
        // Rotate before marking authenticated -- see the class KDoc.
        request.changeSessionId()
        serverProperties.servlet.session.timeout?.let { session.maxInactiveInterval = it.seconds.toInt() }
        session.setAttribute(TENANT_ATTRIBUTE, tenant.id)
        session.setAttribute(ADMIN_EMAIL_ATTRIBUTE, token.adminEmail)
        session.setAttribute(SIGNED_IN_AT_ATTRIBUTE, Instant.now())
        funnel?.let { analytics.record(FunnelEvent.CONSENT_OK, it.source, null) }
        response.sendRedirect("/")
    }

    private fun finishGrant(grant: GrantMark, sessionTenant: UUID?, code: String?, error: String?, verifier: String?, response: HttpServletResponse) {
        // Back where the grant was asked for, like a success: the proposal it was for can try again from there.
        fun refuse(reason: String) = response.sendRedirect(withQuery(grant.returnPath, "grant_error=$reason"))
        if (error != null) {
            // Final review N-1: only `access_denied` is the admin closing or refusing Google's screen. Any other code (such as
            // `invalid_scope`, a permission Google does not offer this app yet) is Google's, and is said apart.
            log.info("grant: consent not completed (error={})", error.takeIf { it.matches(OAUTH_ERROR_CODE) } ?: "<unrecognised>")
            return refuse(if (error == "access_denied") "cancelled" else "not_offered")
        }
        if (verifier == null || code == null || sessionTenant != grant.tenantId) {
            log.warn("grant callback rejected: state mismatch, missing code or another session")
            return refuse("failed")
        }
        val token = try { oauth.exchange(code, verifier) } catch (e: Exception) {
            log.warn("grant exchange failed: {}", e.javaClass.simpleName); return refuse("failed")
        }
        val result = try { provisioner.extendGrant(grant.tenantId, token, grant.grantFeature) } catch (e: Exception) {
            log.warn("grant could not be stored: {}", e.javaClass.simpleName); return refuse("failed")
        }
        when (result) {
            GrantResult.REFUSED -> return refuse("wrong_account")
            GrantResult.PARTIAL -> return refuse("partial")
            GrantResult.EXTENDED -> Unit
        }
        response.sendRedirect(withQuery(grant.returnPath, "granted=1"))
    }

    private fun refuse(response: HttpServletResponse, reason: ConnectError, funnel: FunnelMark?) {
        funnel?.let { analytics.record(FunnelEvent.CONSENT_FAILED, it.source, reason.code) }
        response.sendRedirect("/?connect_error=${reason.code}")
    }

    /**
     * Connect is clicked on our own page, so this request's referrer is our landing URL and the
     * outside one is gone. The Connect button therefore carries it: `ref` is the landing page's
     * `document.referrer` origin (empty for a direct visit) and `utm_source` its campaign, both
     * reduced here to a [TrafficSource] bucket and never stored. A link without them (the static
     * page, no JavaScript) falls back to a `utm_source` on the referring landing URL, which
     * `Referrer-Policy: same-origin` keeps whole; with neither, the click is unattributed.
     */
    private fun funnelSource(request: HttpServletRequest): TrafficSource? {
        val ref = request.getParameter("ref")
        if (ref != null) return TrafficSource.of(ref, request.getParameter("utm_source"), request.serverName)
        val referer = request.getHeader("Referer") ?: return null
        val utm = runCatching { UriComponentsBuilder.fromUriString(referer).build().queryParams.getFirst("utm_source") }.getOrNull()
        return utm?.takeIf { it.isNotBlank() }?.let { TrafficSource.of(null, it, request.serverName) }
    }

    /** In the session from a signed-out authorize to its callback: this connect is part of the funnel. */
    data class FunnelMark(val source: TrafficSource?) : Serializable {
        // Pinned: sessions outlive a deploy (stored in Postgres, Spring Session JDBC; SessionStoreTest).
        companion object { private const val serialVersionUID = 1L }
    }

    /**
     * In the session from [grant] to its callback: this consent extends [tenantId]'s credential for [feature] and returns to
     * [returnPath]. [feature] is nullable because a mark serialised before it existed (sessions outlive a deploy) reads back
     * with it null: such a mark was a write grant ([grantFeature]).
     */
    data class GrantMark(val tenantId: UUID, val state: String, val returnPath: String, val feature: GrantFeature? = GrantFeature.DIRECTORY_WRITE) : Serializable {
        val grantFeature: GrantFeature get() = feature ?: GrantFeature.DIRECTORY_WRITE

        companion object { private const val serialVersionUID = 1L }
    }

    /**
     * The grants one session has started and not finished, by OAuth state: like [PendingConnects], one
     * per tab, so a second grant does not disturb the first. Bounded to [MAX_MARKS], the newest kept.
     */
    class GrantMarks : Serializable {
        private val marks = LinkedHashMap<String, GrantMark>()

        fun put(state: String, mark: GrantMark) {
            marks.remove(state)
            marks[state] = mark
            while (marks.size > MAX_MARKS) marks.remove(marks.keys.first())
        }

        /** The mark for [state], removing it; null if none. */
        fun take(state: String): GrantMark? = marks.remove(state)

        fun isEmpty(): Boolean = marks.isEmpty()

        companion object {
            private const val serialVersionUID = 1L
            /** The same bound as [PendingConnects.MAX_PENDING]: a mark without its pending state is useless. */
            const val MAX_MARKS = PendingConnects.MAX_PENDING
        }
    }

    companion object {
        /**
         * Ruling 543: [param] added to [path]'s query, before its fragment (a `?` after `#` belongs to the fragment, where the
         * page would never see it), joined to a query already there.
         */
        fun withQuery(path: String, param: String): String {
            val hash = path.indexOf('#')
            val base = if (hash < 0) path else path.substring(0, hash)
            val fragment = if (hash < 0) "" else path.substring(hash)
            val joined = when {
                !base.contains('?') -> "$base?$param"
                base.endsWith("?") || base.endsWith("&") -> "$base$param"
                else -> "$base&$param"
            }
            return joined + fragment
        }

        /** A [PendingConnects]: each started Connect's state and PKCE verifier. */
        const val PENDING_CONNECTS_ATTRIBUTE = "oauth_pending_connects"
        const val TENANT_ATTRIBUTE = "tenantId"
        /** The admin who signed in to this session (audit B15): who an override or disconnect is attributed to. */
        const val ADMIN_EMAIL_ATTRIBUTE = "adminEmail"
        /** When consent completed; [com.licencereclaim.api.tenantId] ends the session after its maximum age. */
        const val SIGNED_IN_AT_ATTRIBUTE = "signedInAt"
        /** A [FunnelMark], set by a signed-out authorize that is not a crawler. */
        const val FUNNEL_ATTRIBUTE = "funnel"
        /** A [GrantMarks], set by [grant] beside the pending states they belong to. */
        const val GRANT_MARKS_ATTRIBUTE = "oauth_grants"
        /** Ten minutes: ample for one consent round trip, short enough that a flood drains fast. */
        const val PRE_AUTH_SESSION_TIMEOUT_SECONDS = 600
        private val OAUTH_ERROR_CODE = Regex("[a-z_]{1,64}")
    }
}
