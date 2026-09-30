package com.licencereclaim.google

import java.time.Instant

/**
 * Google writes "never" as a time, not as a missing value: an account that has never signed in
 * has `lastLoginTime` and `accounts:last_login_time` of `1970-01-01T00:00:00.000Z`. Read at face
 * value, that is a real last-activity date 20,000 days ago -- shown to the admin as "last active
 * 1 Jan 1970", and enough to keep the seat out of the never-used group, which requires no
 * activity date at all.
 *
 * No Workspace event can predate the product, so anything at or before [EARLIEST_REAL_EVENT] is
 * Google's sentinel (or a value in the wrong unit, such as epoch seconds read as milliseconds),
 * and means "no activity recorded". The floor is well before Google Apps launched (2006), so it
 * can never swallow a real date.
 */
internal val EARLIEST_REAL_EVENT: Instant = Instant.parse("2000-01-01T00:00:00Z")

/** This instant, or null when it is Google's "never" sentinel -- see [EARLIEST_REAL_EVENT]. */
internal fun Instant.orNullIfNever(): Instant? = takeIf { it.isAfter(EARLIEST_REAL_EVENT) }
