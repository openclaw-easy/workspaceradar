package com.licencereclaim.auth

import java.io.Serializable
import java.security.MessageDigest
import java.time.Instant

/**
 * The Connect flows one browser session has started and not yet finished: each OAuth `state`
 * with its own PKCE verifier and the moment it was issued (2026-10-10 audit). The session used
 * to hold a single state, so opening Connect in a second tab replaced the first tab's, and
 * finishing the first tab then failed as an invalid state.
 *
 * Bounded twice over: only the [MAX_PENDING] newest are kept, and each lapses after
 * [OAuthController.PRE_AUTH_SESSION_TIMEOUT_SECONDS], the pre-login session's own lifetime -- a
 * state never outlives the window it was always meant to have. [take] is single-use, and compares
 * the presented state against every pending one in constant time.
 *
 * Kept in the HTTP session, hence [Serializable]; the controller re-sets the attribute after each
 * change so a session store that persists on `setAttribute` sees it.
 */
class PendingConnects : Serializable {
    private data class Pending(val state: String, val verifier: String, val issuedAt: Instant) : Serializable {
        // Pinned: sessions outlive a deploy (application.yml, server.servlet.session.persistent).
        companion object { private const val serialVersionUID = 1L }
    }

    private val pending = ArrayList<Pending>()

    /** The pending states, oldest first. */
    val states: List<String> get() = pending.map { it.state }

    fun add(state: String, verifier: String, now: Instant) {
        prune(now)
        pending += Pending(state, verifier, now)
        while (pending.size > MAX_PENDING) pending.removeAt(0)
    }

    /** The verifier for [state] if it is pending and not expired, removing it; null otherwise. */
    fun take(state: String, now: Instant): String? {
        prune(now)
        var match: Pending? = null
        // Every entry is compared, match or not, so timing says nothing about which one matched.
        for (p in pending) if (constantTimeEquals(p.state, state)) match = p
        match?.let { pending.remove(it) }
        return match?.verifier
    }

    fun isEmpty(): Boolean = pending.isEmpty()

    private fun prune(now: Instant) {
        pending.removeAll { !now.isBefore(it.issuedAt.plusSeconds(OAuthController.PRE_AUTH_SESSION_TIMEOUT_SECONDS.toLong())) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    companion object {
        private const val serialVersionUID = 1L

        /** Enough for any honest number of tabs; few enough that the session stays small. */
        const val MAX_PENDING = 5
    }
}
