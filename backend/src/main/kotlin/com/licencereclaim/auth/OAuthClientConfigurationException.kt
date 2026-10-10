package com.licencereclaim.auth

/**
 * Google's token endpoint refused OUR OAuth client, not the customer's grant: `invalid_client`,
 * `unauthorized_client`, or any other 400/401 that is not `invalid_grant` (2026-10-10 audit).
 * A wrong client id or secret, a disabled client, a deployment pointed at the wrong project --
 * the operator's to fix, and no reconnect by the admin would help. Deliberately NOT a
 * [com.licencereclaim.google.GoogleCredentialRejectedException]: that one fails the scan as
 * `AUTH_FAILED` and parks monitoring for a week, which would have done so for every tenant at
 * once. This one fails it as `SCAN_ERROR`, logged at error level.
 */
class OAuthClientConfigurationException(message: String) : IllegalStateException(message)
