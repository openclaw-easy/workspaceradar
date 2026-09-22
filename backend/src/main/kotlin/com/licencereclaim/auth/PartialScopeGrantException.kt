package com.licencereclaim.auth

/**
 * Thrown by [GoogleOAuthService.exchange] when Google's consent grants a set of scopes short
 * of [GoogleOAuthService.SCOPES]. [missing] is `SCOPES` minus whatever was actually granted --
 * never a set-equality check, since Google is free to grant scopes in a different order, and a
 * future consent screen adding an OIDC scope this app doesn't strictly need would otherwise be
 * misread as a partial grant.
 *
 * Thrown from inside [GoogleOAuthService.exchange], *before* it calls
 * [com.licencereclaim.google.GoogleCustomerIdResolver] -- not computed downstream in
 * [OAuthController] after `exchange` has already returned. The most likely single scope an
 * admin declines is `admin.directory.user.readonly` ("see all your users" reads as a lot to
 * grant), and that is exactly the scope [GoogleCustomerIdResolver] itself depends on: checking
 * only after `exchange` returns would mean the one scope this check most needs to catch never
 * reaches the check at all -- the Directory call 403s first, deep inside `exchange`, and the
 * admin gets an unrelated server error instead of a clear message naming what they declined.
 */
class PartialScopeGrantException(val missing: Set<String>) :
    RuntimeException("Google granted only partial access; missing: ${missing.sorted().joinToString(", ")}")
