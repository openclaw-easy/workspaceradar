package com.licencereclaim.auth

/**
 * The consenting account is not a Google Workspace account (no `hd` claim on its ID token): a
 * personal @gmail.com account, typically. It has no Directory, licences or usage reports, so
 * there is nothing to connect.
 */
class NotWorkspaceAccountException :
    RuntimeException("Only a Google Workspace account can connect this app, not a personal Google account")
