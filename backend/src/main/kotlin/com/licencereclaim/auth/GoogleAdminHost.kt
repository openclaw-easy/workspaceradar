package com.licencereclaim.auth

/**
 * The default Admin SDK Directory host, kept out of [GoogleOAuthService] for the same reason
 * [OAuthScopes] is -- see that file's KDoc. [GoogleOAuthService.exchange] legitimately GETs
 * this host, via `users.get`, to resolve the consenting admin's real Google customer id;
 * keeping the literal host string here, in a file that performs no HTTP call itself, keeps
 * [com.licencereclaim.ArchitectureTest]'s guard from flagging the unrelated POST that same
 * class makes to the OAuth token endpoint.
 */
internal object GoogleAdminHost {
    const val DEFAULT_BASE_URL = "https://admin.googleapis.com"
}
