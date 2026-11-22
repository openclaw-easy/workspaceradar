package e2e

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** One Directory user of the fixture domain, and what the usage reports say about them. */
/** One phone or tablet as the stub lists it (mobile devices spec §8); [compromised] and [encryption] null are left out of the item. */
data class StubDevice(
    val id: String,
    val emails: List<String>,
    val type: String,
    val model: String,
    val os: String,
    val status: String,
    val lastSync: Instant?,
    val compromised: String?,
    val encryption: String?,
)

data class StubUser(
    val local: String,
    /** Google's numeric id. The usage reports' `entity.profileId` and the Directory's `id`. */
    val id: String,
    val licensed: Boolean = true,
    val suspended: Boolean = false,
    val archived: Boolean = false,
    val superAdmin: Boolean = false,
    /** Days before the report date of the holder's own last use; 0 means every day. Null: none on record. */
    val lastUseDaysAgo: Long? = 0,
    /** The Directory's `lastLoginTime` and the report's `accounts:last_login_time`. */
    val lastLoginDaysAgo: Long = 1,
    val usedMb: Long = 0,
    /** Writes: mail sent, Drive items and Chat, on top of reading. False is the shape of a shared inbox. */
    val writes: Boolean = true,
    val twoSv: Boolean = true,
    val authorizedApps: Int = 0,
    val adminRoles: Int = 0,
    /** Spec 2026-11-19 §1: this person reads mail only in a mail app over IMAP; no web Gmail, nothing written. */
    val imapOnly: Boolean = false,
    /** Spec 2026-11-19 §2: Google's agreedToTerms false; Directory and report say the account never signed in. */
    val neverSignedIn: Boolean = false,
    /** With [neverSignedIn]: changePasswordAtNextLogin true, the first password never set. */
    val firstPasswordNeverSet: Boolean = false,
    /** How long ago the account was created. */
    val createdDaysAgo: Long = 1000,
    /** Spec 2026-11-20 §1.1: the Accounts report's `accounts:num_passkeys_enrolled` and `accounts:num_security_keys`. */
    val passkeys: Int = 0,
    val securityKeys: Int = 0,
    /** Spec 2026-11-20 §2.1: the Directory's `recoveryEmail` and `recoveryPhone`; fake values only, never a real person's. */
    val recoveryEmail: String? = null,
    val recoveryPhone: String? = null,
    /** The Directory's `orgUnitPath`: settings audit spec §6.2's tree (root, `/Sales`, `/Sales/EU`, `/Leavers`). */
    val orgUnitPath: String = "/",
) {
    val email: String get() = "$local@${StubDomain.DOMAIN}"
}

/**
 * Spec 2026-11-19 (admin log) §5: one event in the stub's admin log, at a fixed instant so a moved clock and a rescan do not
 * duplicate it. [params]: a `String` is a `value`, a `List<String>` a `multiValue`. [actor] null with `KEY`: an automated event.
 */
data class StubAdminEvent(
    val qualifier: String, val name: String, val actor: String?, val user: String?, val at: Instant,
    val params: List<Pair<String, Any>> = emptyList(), val callerType: String = "USER",
)

/** One organisational unit as `orgunits.list` names it: the id without Google's `id:` prefix. */
data class StubOrgUnit(val id: String, val path: String, val parentId: String?)

/**
 * One Cloud Identity policy (settings audit spec §6.2) as Google returns it: `setting.type` with the `settings/` prefix and
 * camelCase values (live, 2026-11-20), the unit as `orgUnits/{id}` and the same id in the query. [unitId] null: no `orgUnit`, as
 * Google sends a policy on several units (ruling 537); [query] null: the one-unit query of [unitId].
 */
data class StubPolicy(
    val id: String, val type: String, val unitId: String?, val sortOrder: Double, val value: Map<String, Any?>, val query: String? = null,
) {
    init { require(unitId != null || query != null) { "a policy names a unit or carries a query" } }

    val policyQuery: String get() = query ?: unitClause(unitId!!)

    companion object {
        fun unitClause(unitId: String) = "entity.org_units.exists(org_unit, org_unit.org_unit_id == orgUnitId('$unitId'))"
    }
}

/** `roles.list` and `roleAssignments.list`, as the fixture holds them. */
data class StubRole(val id: String, val name: String, val system: Boolean, val superAdmin: Boolean)
data class StubRoleAssignment(
    val id: String, val roleId: String, val assignedTo: String, val assigneeType: String, val unitId: String? = null, val expiresDaysFromNow: Long? = null,
)

/**
 * Spec 2026-11-20 §4.1: one of Google's account warnings in the `login` log. [target] is the account it is about, in
 * `affected_email_address` (or, for `gov_attack_warning`, which has no parameter, the actor). At a fixed instant, as the admin log.
 */
data class StubLoginWarning(val qualifier: String, val name: String, val target: String, val at: Instant)

/**
 * Drive sharing spec (2026-11-21) §9: one event in the stub's `drive` log, at a fixed instant as the admin log's. [owner] is
 * Google's `owner` parameter: an address, or for a shared drive item the shared drive's name (with [sharedDrive]). [file] is the
 * file's number: its `doc_id` is [StubDomain.driveFileId] of it, so every id carries the canary. [params] are the event's own
 * parameters; a `List<String>` goes as `multiValue`, as Google sends `change_user_access`'s values.
 */
data class StubDriveEvent(
    val qualifier: String, val name: String, val actor: String, val at: Instant, val owner: String, val file: Int,
    val docType: String = "document", val sharedDrive: Boolean = false, val params: List<Pair<String, Any>> = emptyList(),
)

/**
 * Token log spec (2026-11-21) §7: one event in the stub's `token` log. [app] and [client] are Google's `app_name` and `client_id`
 * (either may be absent); [requester] is a request's `requester_email`. Every event also carries the canary scope.
 */
data class StubTokenEvent(
    val qualifier: String, val name: String, val actor: String, val at: Instant, val app: String?, val client: String?, val requester: String? = null,
)

/**
 * Alert center spec (2026-11-21) §8: one alert in the stub's alert center. Every alert also carries the canaries in its `data`, its
 * assignee and its investigation link, which the mask drops and nothing may keep.
 */
data class StubAlert(
    val id: String, val type: String, val source: String, val at: Instant, val status: String?, val severity: String?, val deleted: Boolean = false,
)

/**
 * Groups audit spec (2026-11-21) §7: one group of the fixture domain. [members]: (id, email or null, role, type); [settings] null is
 * a group the Groups Settings API does not know (404).
 */
data class StubGroup(
    val id: String, val email: String, val name: String, val members: List<StubMember>, val settings: Map<String, String>?,
)
data class StubMember(val id: String, val email: String?, val role: String, val type: String = "USER")

/**
 * The fixture domain (docs/E2E.md has the table). Its dates hang on "today" as the harness's clock sees it. [State] is the whole
 * of what can change: the scenario controls move it, and an approved release or its undo moves the licences.
 */
object StubDomain {
    const val DOMAIN = "e2e.example"
    const val CUSTOMER_ID = "C0e2eexample"
    const val REFRESH_TOKEN = "stub-refresh-token"
    const val ADMIN_EMAIL = "admin@$DOMAIN"

    const val GOOGLE_APPS = "Google-Apps"
    const val STANDARD_SKU = "1010020028"
    const val STANDARD_NAME = "Google Workspace Business Standard"

    const val STANDARD_POOL_MB = 2L * 1024 * 1024

    /** A paid AI add-on: its own product, read separately from the core licences. */
    const val GEMINI_PRODUCT = "101047"
    const val GEMINI_OTHER_PRODUCT = "101068"
    const val GEMINI_SKU = "1010470009"
    const val GEMINI_NAME = "AI Expanded Access"

    /** Spec 2026-11-19 §3: one add-on licence on one account. */
    data class StubAddOn(val product: String, val sku: String, val name: String)

    const val APPSHEET = "101038"
    val APPSHEET_STANDARD = StubAddOn(APPSHEET, "1010380002", "AppSheet Enterprise Standard")
    val VOICE_STARTER = StubAddOn("101033", "1010330003", "Google Voice Starter")
    val VAULT = StubAddOn("Google-Vault", "Google-Vault", "Google Vault")
    val VAULT_FORMER = StubAddOn("Google-Vault", "Google-Vault-Former-Employee", "Google Vault - Former Employee")
    val ARCHIVED_STANDARD = StubAddOn("101034", "1010340006", "Google Workspace Business Standard - Archived User")

    /** Products this domain does not have, answered as Google might (checked live, spec §3): a 400 for one, a 404 for another. */
    const val NOT_READABLE_400 = "101005"
    const val NOT_FOUND_404 = "101040"

    /** Every add-on product the app lists; anything else is refused as unrecognised. */
    val ADD_ON_PRODUCTS = setOf("101034", "Google-Vault", "101033", "101038", "101054", "101005", "101040", "101036", "101039", "101052", "101050", "101043")

    const val FORWARDS_TO = "partner@agency-outside.example"

    /**
     * Spec 2026-11-20 §10: `admin@`'s recovery details. Fake (a 555-01xx number, a reserved `.example` domain), and the very
     * strings `/__e2e/status`'s `recoveryValueStored` searches every table and evidence row for: neither may ever be kept.
     */
    const val RECOVERY_PHONE = "+15550100100"
    const val RECOVERY_EMAIL = "admin.recovery@recovery-fixture.example"

    /** The ten account warnings the app reads from the `login` log (spec §4.1); anything else but these, `login_success` and forwarding is refused. */
    val LOGIN_WARNING_NAMES = setOf(
        "account_disabled_password_leak", "account_disabled_hijacked", "account_disabled_generic", "account_disabled_spamming",
        "account_disabled_spamming_through_relay", "suspicious_login", "suspicious_login_less_secure_app", "suspicious_programmatic_login",
        "user_signed_out_due_to_suspicious_session_cookie", "gov_attack_warning",
    )

    /** Spec §10: the fixture's warnings, anchored to the admin log's day. `scenario/next` adds `gov_attack_warning` on `alice@`. */
    fun loginWarnings(day: LocalDate): List<StubLoginWarning> = listOf(
        StubLoginWarning("w01", "suspicious_login", e("bob"), at(day, 4)),
        StubLoginWarning("w02", "account_disabled_password_leak", e("small"), at(day, 20)),
    )

    // ---- the Drive log (Drive sharing spec 2026-11-21 §9) ----

    /** The canaries: on every Drive event, and never in a table, an evidence row, a log line or an answer (`driveSecretStored`). */
    const val DRIVE_CANARY_TITLE = "CANARY-TITLE-7f3a"
    const val DRIVE_CANARY_ID = "CANARYDOCID7f3a"
    const val DRIVE_CANARY_SHARED_DRIVE = "CANARY-SHARED-DRIVE"
    /** The outside people the fixture shares with: only their domains may be kept. */
    val DRIVE_OUTSIDE_PEOPLE = listOf("client@partner-outside.example", "someone@gmail.com", "contractor@agency-outside.example")

    /** A file's `doc_id`: the canary followed by its number, 40 characters as Google's ids (file 0 is the spec's canary id). */
    fun driveFileId(file: Int): String = DRIVE_CANARY_ID + file.toString().padStart(25, '0')

    /** The eight names the app may ask the Drive log for (spec §2.1); anything else is unrecognised. */
    val DRIVE_EVENT_NAMES = listOf(
        "publish_change", "shared_drive_membership_change", "change_document_visibility", "change_document_access_scope", "change_user_access",
        "change_document_visibility_hierarchy_reconciled", "change_document_access_scope_hierarchy_reconciled", "change_user_access_hierarchy_reconciled",
    )

    /** What `scenario/drive-unknown-event` makes Google refuse with a 400: name 7. */
    const val DRIVE_UNKNOWN_NAME = "change_document_access_scope_hierarchy_reconciled"
    /** What `scenario/drive-flood` floods: 12 pages at the app's 1,000 a page. */
    const val DRIVE_FLOOD_NAME = "change_user_access"
    const val DRIVE_FLOOD_EVENTS = 11_500

    /**
     * Spec §9's fixture, anchored to the day the state was made at 09:30 UTC (the numbers are days back). Files: 1 alice@'s doc,
     * public (a visibility and an access-scope event, one file); 2 her folder and 3, 4 its children (alice@'s and bob@'s), shareable
     * with anyone who has the link; 5, 6 bob@'s sheet and doc, shared with two outside people; 7 bob@'s doc shared with carol@
     * (internal); 8 carol@'s doc, published; 9 dave@'s file, link-shared then restricted again; 10 the shared drive (membership);
     * 11 a file in it, link-shared by alice@; 12 a file owned outside the domain; 13 alice@'s, 40 days back, outside every window.
     */
    fun driveEvents(day: LocalDate): List<StubDriveEvent> {
        fun at(daysAgo: Long, minutes: Long = 0) = at(day, daysAgo).plusSeconds(minutes * 60)
        val vis = "change_document_visibility"
        fun link(old: String, new: String, visibility: String = new) = listOf("old_value" to old, "new_value" to new, "visibility" to visibility, "old_visibility" to old)
        val external = listOf("visibility_change" to "external")
        return listOf(
            StubDriveEvent("d01", vis, e("alice"), at(5), e("alice"), 1, params = link("private", "public_on_the_web") + external),
            StubDriveEvent("d02", "change_document_access_scope", e("alice"), at(5), e("alice"), 1,
                params = listOf("old_value" to "none", "new_value" to "can_view", "visibility" to "public_on_the_web")),
            StubDriveEvent("d03", vis, e("alice"), at(3), e("alice"), 2, docType = "folder", params = link("private", "people_with_link") + external),
            StubDriveEvent("d04", "change_document_visibility_hierarchy_reconciled", e("alice"), at(3, 1), e("alice"), 3, params = link("private", "people_with_link")),
            StubDriveEvent("d05", "change_document_visibility_hierarchy_reconciled", e("alice"), at(3, 1), e("bob"), 4, params = link("private", "people_with_link")),
            StubDriveEvent("d06", "change_user_access", e("bob"), at(10), e("bob"), 5, docType = "spreadsheet", params = listOf(
                "target_user" to DRIVE_OUTSIDE_PEOPLE[0], "old_value" to listOf("none"), "new_value" to listOf("can_edit"),
                "visibility" to "shared_externally", "old_visibility" to "private", "visibility_change" to "external", "primary_event" to true,
            )),
            StubDriveEvent("d07", "change_user_access", e("bob"), at(9), e("bob"), 6, params = listOf(
                "target_user" to DRIVE_OUTSIDE_PEOPLE[1], "old_value" to listOf("none"), "new_value" to listOf("can_view"),
                "visibility" to "shared_externally", "old_visibility" to "private", "visibility_change" to "external", "primary_event" to true,
            )),
            StubDriveEvent("d08", "change_user_access", e("bob"), at(8), e("bob"), 7, params = listOf(
                "target_user" to e("carol"), "old_value" to listOf("none"), "new_value" to listOf("can_edit"),
                "visibility" to "shared_internally", "old_visibility" to "private", "visibility_change" to "none", "primary_event" to true,
            )),
            StubDriveEvent("d09", "publish_change", e("carol"), at(12), e("carol"), 8, params = listOf(
                "old_publish_visibility" to "nobody", "new_publish_visibility" to "public_on_the_web", "old_value" to "none", "new_value" to "auto",
            )),
            StubDriveEvent("d10", vis, e("dave"), at(20), e("dave"), 9, params = link("private", "people_with_link") + external),
            StubDriveEvent("d11", vis, e("dave"), at(19), e("dave"), 9, params = link("people_with_link", "private") + listOf("visibility_change" to "internal")),
            StubDriveEvent("d12", "shared_drive_membership_change", ADMIN_EMAIL, at(8), DRIVE_CANARY_SHARED_DRIVE, 10, docType = "shared_drive", sharedDrive = true,
                params = listOf("membership_change_type" to "add_to_shared_drive", "added_role" to "writer", "removed_role" to "none", "target_user" to DRIVE_OUTSIDE_PEOPLE[2])),
            StubDriveEvent("d13", vis, e("alice"), at(6), DRIVE_CANARY_SHARED_DRIVE, 11, sharedDrive = true, params = link("private", "people_with_link") + external),
            // Someone else's file: never counted (spec §2.3).
            StubDriveEvent("d14", vis, e("alice"), at(7), "owner@other-company.example", 12, params = link("private", "people_with_link")),
            // Outside every window: it must never be asked for.
            StubDriveEvent("d15", vis, e("alice"), at(40), e("alice"), 13, params = link("private", "public_on_the_web") + external),
        )
    }

    // ---- the alert center (alert center spec 2026-11-21 §8) ----

    /** In every alert's `data`, assignee and investigation link; never in a table, an evidence row, a log line or an answer. */
    const val ALERT_CANARY = "CANARY-alert-data"
    const val ALERT_CANARY_EMAIL = "canary.victim@outside.example"
    const val ALERT_CANARY_ASSIGNEE = "canary.assignee@$DOMAIN"
    /** What `scenario/alerts-flood` serves: 6 pages at the app's 100 a page, one more than it reads. */
    const val ALERT_FLOOD = 600

    /**
     * Two device alerts (one closed), a leaked password and a government-backed attack warning (said under Google's account warnings
     * too, ruling 910), an admin's own change, an Apps outage with no severity, one deleted alert (never counted) and one 40 days back.
     */
    fun alerts(day: LocalDate): List<StubAlert> {
        fun at(daysAgo: Long) = at(day, daysAgo)
        return listOf(
            StubAlert("al-01", "Suspicious activity", "Mobile device management", at(2), "NOT_STARTED", "MEDIUM"),
            StubAlert("al-02", "Suspicious activity", "Mobile device management", at(9), "CLOSED", "LOW"),
            StubAlert("al-03", "Leaked password", "Google identity", at(3), "IN_PROGRESS", "HIGH"),
            StubAlert("al-04", "Government attack warning", "State Sponsored Attack", at(12), "NOT_STARTED", "HIGH"),
            StubAlert("al-05", "User granted Admin privilege", "User Changes", at(5), null, "LOW"),
            StubAlert("al-06", "Apps outage", "Apps outage", at(1), "CLOSED", null),
            StubAlert("al-07", "Customer takeout initiated", "Domain wide takeout", at(4), "NOT_STARTED", "HIGH", deleted = true),
            StubAlert("al-08", "Device compromised", "Mobile device management", at(40), "NOT_STARTED", "HIGH"),
            // Ruling 923: a User Changes type no other part reports, so it is counted in the briefing and not marked.
            StubAlert("al-09", "Users password changed", "User Changes", at(6), "NOT_STARTED", "MEDIUM"),
        )
    }

    /** New on the second scan: a domain data export, high. */
    fun alertNext(now: Instant) = StubAlert("al-next", "Customer takeout initiated", "Domain wide takeout", now, "NOT_STARTED", "HIGH")

    fun alertFlood(day: LocalDate): List<StubAlert> = (0 until ALERT_FLOOD).map { i ->
        StubAlert("al-flood-$i", "User reported phishing", "Gmail phishing", at(day, 15).minusSeconds(i.toLong()), "NOT_STARTED", "MEDIUM")
    }

    // ---- the token log (token log spec 2026-11-21 §7) ----

    /** On every token event as its `scope`, and never in a table, an evidence row, a log line or an answer (`tokenSecretStored`). */
    const val TOKEN_CANARY_SCOPE = "https://www.googleapis.com/auth/CANARY-token-scope"

    /** The three names the app may ask the token log for (spec §2); anything else is unrecognised. */
    val TOKEN_EVENT_NAMES = listOf("request", "revoke", "authorize")

    /** What `scenario/token-unknown-event` makes Google refuse with a 400: the second name. */
    const val TOKEN_UNKNOWN_NAME = "revoke"
    /** What `scenario/token-flood` floods: 6 pages at the app's 1,000 a page, one more than it reads. */
    const val TOKEN_FLOOD_NAME = "authorize"
    const val TOKEN_FLOOD_EVENTS = 5_500

    /**
     * Spec §7's fixture, anchored as the Drive log. Requests: Miro by alice@ (twice) and bob@, Notion (no client ID) by carol@.
     * Grants: Zoom by alice@ and bob@, Calendly by dave@, one event naming no app. Removals: Slack (by the admin), Calendly (dave@).
     * One request 40 days back, outside every window.
     */
    fun tokenEvents(day: LocalDate): List<StubTokenEvent> {
        fun at(daysAgo: Long, minutes: Long = 0) = at(day, daysAgo).plusSeconds(minutes * 60)
        val miro = "444-miro.apps.googleusercontent.com"
        return listOf(
            StubTokenEvent("t01", "request", e("alice"), at(4), "Miro", miro, requester = e("alice")),
            StubTokenEvent("t02", "request", e("bob"), at(2), "Miro", miro, requester = e("bob")),
            StubTokenEvent("t03", "request", e("alice"), at(1), "Miro", miro, requester = e("alice")),
            StubTokenEvent("t04", "request", e("carol"), at(6), "Notion", null, requester = e("carol")),
            StubTokenEvent("t05", "authorize", e("alice"), at(10), "Zoom for Google Workspace", "111-zoom.apps.googleusercontent.com"),
            StubTokenEvent("t06", "authorize", e("bob"), at(3), "Zoom for Google Workspace", "111-zoom.apps.googleusercontent.com"),
            StubTokenEvent("t07", "authorize", e("dave"), at(5), "Calendly", "333-calendly.apps.googleusercontent.com"),
            StubTokenEvent("t08", "authorize", e("carol"), at(8), null, null),
            StubTokenEvent("t09", "revoke", ADMIN_EMAIL, at(7), "Slack", "222-slack.apps.googleusercontent.com"),
            StubTokenEvent("t10", "revoke", e("dave"), at(2, 5), "Calendly", "333-calendly.apps.googleusercontent.com"),
            StubTokenEvent("t11", "request", e("alice"), at(40), "Old App", "999-old.apps.googleusercontent.com", requester = e("alice")),
        )
    }

    // ---- phones and tablets (mobile devices spec 2026-11-21 §8) ----

    /** On every device as Google's IMEI, serial number and device id: never in a table, an evidence row, a log line or an answer. */
    const val DEVICE_CANARY_IMEI = "CANARY-IMEI-3569380356"
    const val DEVICE_CANARY_SERIAL = "CANARY-SERIAL-7f3a"
    const val DEVICE_CANARY_DEVICE_ID = "CANARY-DEVICEID-7f3a"
    /** Every resource id starts with this: Radar uses it in memory only (ruling 1004). */
    const val DEVICE_CANARY_RESOURCE = "CANARY-RES-"
    /** The carrier and the other account on each device, never kept. */
    const val DEVICE_CANARY_CARRIER = "CANARY-Carrier"
    const val DEVICE_CANARY_ACCOUNT = "canary.personal@gmail.example"
    /** A device whose address is in no seat: counted, never kept. */
    const val DEVICE_OUTSIDE = "contractor@devices-outside.example"
    /** `scenario/devices-flood`: 31 pages at the app's 100 a page, one more than it reads. */
    const val DEVICE_FLOOD = 3_050

    /**
     * Spec §8's fixture, synced days counted back from the day the state was made. leaver@: a Pixel 7 not wiped (DEVICE_ON_LEAVER) and
     * an iPad whose account was wiped; small@: a phone wiped; bob@: a phone Google marks compromised (DEVICE_COMPROMISED); alice@: an
     * iPhone; dave@: a phone not synced for 120 days; carol@: a phone waiting for approval, encryption not reported; one device for an
     * address in no seat. Google's own spellings where its guide shows them, otherwise its search operators' words.
     */
    fun devices(day: LocalDate): List<StubDevice> = listOf(
        StubDevice("01", listOf(e("leaver")), "ANDROID", "Pixel 7", "Android 14", "APPROVED", at(day, 2), "No compromise detected", "Encrypted"),
        StubDevice("02", listOf(e("leaver")), "IOS_SYNC", "iPad Air", "iOS 17.5", "ACCOUNT_WIPED", at(day, 30), "Undetected", "Encrypted"),
        StubDevice("03", listOf(e("small")), "ANDROID", "Galaxy A54", "Android 14", "WIPED", at(day, 45), "No compromise detected", "Encrypted"),
        StubDevice("04", listOf(e("bob")), "ANDROID", "Galaxy S9", "Android 10", "APPROVED", at(day, 1), "Compromise detected", "Not Encrypted"),
        StubDevice("05", listOf(e("alice")), "IOS_SYNC", "iPhone 15", "iOS 18.1", "APPROVED", at(day, 0), "Undetected", "Encrypted"),
        StubDevice("06", listOf(e("dave")), "ANDROID", "Moto G", "Android 12", "APPROVED", at(day, 120), "No compromise detected", "Encrypted"),
        StubDevice("07", listOf(e("carol")), "ANDROID", "Pixel 8", "Android 15", "PENDING", at(day, 1), "No compromise detected", null),
        StubDevice("08", listOf(DEVICE_OUTSIDE), "GOOGLE_SYNC", "Outlook", "Windows 11", "APPROVED", at(day, 3), null, null),
    )

    fun devicesFlood(day: LocalDate): List<StubDevice> = (0 until DEVICE_FLOOD).map { i ->
        StubDevice("flood-$i", listOf(e("info")), "ANDROID", "Flood $i", "Android 14", "APPROVED", at(day, 4), "No compromise detected", "Encrypted")
    }

    /** `scenario/next`: alice@ gives Miro access now, once, for the second scan. */
    fun tokenNext(now: Instant) = StubTokenEvent("t-next-alice", "authorize", e("alice"), now, "Miro", "444-miro.apps.googleusercontent.com")

    /** `scenario/token-flood`: grants to Zoom, older than the fixture's, one person each. */
    fun tokenFlood(day: LocalDate): List<StubTokenEvent> = (0 until TOKEN_FLOOD_EVENTS).map { i ->
        StubTokenEvent("tflood-$i", TOKEN_FLOOD_NAME, "flood$i@$DOMAIN", at(day, 15).minusSeconds(i.toLong()), "Zoom for Google Workspace", "111-zoom.apps.googleusercontent.com")
    }

    /** `scenario/next`: bob@ makes a file public now, once, for the second scan's briefing line. */
    fun driveNext(now: Instant) = StubDriveEvent("d-next-bob", "change_document_visibility", e("bob"), now, e("bob"), 14,
        params = listOf("old_value" to "private", "new_value" to "public_on_the_web", "visibility" to "public_on_the_web", "old_visibility" to "private", "visibility_change" to "external"))

    /** `scenario/drive-flood`: bob@ sharing with carol@, file after file, internal and so never counted, older than the fixture's. */
    fun driveFlood(day: LocalDate): List<StubDriveEvent> = (0 until DRIVE_FLOOD_EVENTS).map { i ->
        StubDriveEvent("flood-$i", DRIVE_FLOOD_NAME, e("bob"), at(day, 15).minusSeconds(i.toLong()), e("bob"), 1000 + i, params = listOf(
            "target_user" to e("carol"), "old_value" to listOf("none"), "new_value" to listOf("can_view"),
            "visibility" to "shared_internally", "visibility_change" to "none", "primary_event" to true,
        ))
    }

    /**
     * Spec §10: each admin's `login_success` events in the last 30 days, as (days back, `login_challenge_method` values, sent as
     * `multiValue`). `admin@` signs in with a passkey; `carol@` (an admin after `scenario/second-super-admin`) with a password and
     * a code sent to a phone. Nobody else is ever asked: the stub refuses a `login_success` read for an account that is no admin.
     */
    fun signIns(local: String): List<Pair<Long, List<String>>> = when (local) {
        "admin" -> listOf(2L to listOf("passkey"))
        "carol" -> listOf(6L to listOf("password", "idv_preregistered_phone"))
        else -> emptyList()
    }

    /** What `POST /__stub/scenario/next` takes out of the Directory, for USER_GONE. */
    const val GONE_ON_NEXT = "erin"

    /** Accounts data lands late: the newest whole day a report answers for is this many days back. */
    const val LANDED_LAG_DAYS = 3L

    /** How many days back a usage report's timestamps reach. */
    const val REPORT_REACH_DAYS = 30L

    private fun id(n: Int) = "1000000000000000000%02d".format(n)

    /** Groups audit spec §7: outside members' addresses and ids. Only their domains may ever be kept (`/__e2e/status`'s `groupsSecretStored`). */
    val GROUPS_OUTSIDE_PEOPLE = listOf("pat.canary@partner.example", "lee.canary@vendor.example", "sam.canary@partner.example")
    val GROUPS_OUTSIDE_IDS = listOf("900000000000000000001", "900000000000000000002", "900000000000000000003")

    private fun groupSettings(join: String = "INVITED_CAN_JOIN", view: String = "ALL_MEMBERS_CAN_VIEW", post: String = "ALL_MEMBERS_CAN_POST", external: Boolean = false) = mapOf(
        "kind" to "groupsSettings#groups", "whoCanJoin" to join, "whoCanViewGroup" to view, "whoCanViewMembership" to "ALL_MEMBERS_CAN_VIEW",
        "whoCanPostMessage" to post, "allowExternalMembers" to external.toString(),
        // Never asked for: the mask must drop them.
        "description" to "Typed by an admin", "customFooterText" to "footer", "whoCanContactOwner" to "ANYONE_CAN_CONTACT",
    )

    /**
     * Spec §7: five groups. `everyone@` (the whole domain, no owner: shown, no finding); `public-forum@` (anyone can join and read:
     * GROUP_OPEN_TO_INTERNET); `partners@` (three outside members at two domains, and `leaver@` still in it: GROUP_OUTSIDE_MEMBERS);
     * `old-project@` (owned only by `leaver@`, `archived@` a member: GROUP_OWNED_BY_LEAVERS); `support@` (anyone can send mail: shown only);
     * `staff-club@` (anyone can join, outside members not allowed: shown only, ruling 981).
     */
    fun groups(closed: Boolean = false): List<StubGroup> = listOf(
        StubGroup("g-everyone", "everyone@$DOMAIN", "Everyone", listOf(StubMember(CUSTOMER_ID, null, "MEMBER", "CUSTOMER")),
            groupSettings(view = "ALL_IN_DOMAIN_CAN_VIEW", post = "ALL_IN_DOMAIN_CAN_POST")),
        StubGroup("g-forum", "public-forum@$DOMAIN", "Public forum",
            listOf(StubMember(id(1), "admin@$DOMAIN", "OWNER"), StubMember(id(2), "alice@$DOMAIN", "MEMBER")),
            if (closed) groupSettings() else groupSettings(join = "ANYONE_CAN_JOIN", view = "ANYONE_CAN_VIEW", external = true)),
        StubGroup("g-partners", "partners@$DOMAIN", "Partners",
            listOf(StubMember(id(3), "bob@$DOMAIN", "OWNER"), StubMember(id(9), "leaver@$DOMAIN", "MEMBER")) +
                GROUPS_OUTSIDE_PEOPLE.zip(GROUPS_OUTSIDE_IDS).map { (e, i) -> StubMember(i, e, "MEMBER") },
            groupSettings(external = true)),
        StubGroup("g-old", "old-project@$DOMAIN", "Old project",
            listOf(StubMember(id(9), "leaver@$DOMAIN", "OWNER"), StubMember(id(12), "archived@$DOMAIN", "MEMBER")), groupSettings()),
        StubGroup("g-support", "support@$DOMAIN", "Support", listOf(StubMember(id(4), "carol@$DOMAIN", "OWNER")), groupSettings(post = "ANYONE_CAN_POST")),
        // Fix wave I-4 (ruling 981): anyone can join, but the group allows no outside members: a neutral chip, never the finding.
        StubGroup("g-club", "staff-club@$DOMAIN", "Staff club", listOf(StubMember(id(5), "dave@$DOMAIN", "OWNER")), groupSettings(join = "ANYONE_CAN_JOIN")),
    )

    /** `scenario/groups-flood`: 260 more groups, so the read stops at its 200 and says "first 200 of 266". */
    fun bulkGroups(): List<StubGroup> = (1..260).map { n ->
        StubGroup("g-bulk-%03d".format(n), "bulk-%03d@$DOMAIN".format(n), "Bulk $n", listOf(StubMember(id(2), "alice@$DOMAIN", "OWNER")), groupSettings())
    }

    // ---- the security reads (settings audit spec §6.2) ----

    const val ROOT_UNIT = "03e2eroot"
    const val SALES_UNIT = "03e2esales"
    const val SALES_EU_UNIT = "03e2esaleseu"
    const val LEAVERS_UNIT = "03e2eleavers"
    val ORG_UNITS = listOf(
        StubOrgUnit(ROOT_UNIT, "/", null),
        StubOrgUnit(SALES_UNIT, "/Sales", ROOT_UNIT),
        StubOrgUnit(SALES_EU_UNIT, "/Sales/EU", SALES_UNIT),
        StubOrgUnit(LEAVERS_UNIT, "/Leavers", ROOT_UNIT),
    )

    /** The ten setting types the app may list, one per request (PolicySettings.TYPES); a filter for anything else is unrecognised. */
    val POLICY_TYPES = listOf(
        "security.two_step_verification_enrollment", "security.two_step_verification_enforcement",
        "security.two_step_verification_enforcement_factor", "gmail.auto_forwarding", "gmail.imap_access", "gmail.pop_access",
        "api_controls.unconfigured_third_party_apps", "drive_and_docs.external_sharing",
        "workspace_marketplace.apps_access_options", "workspace_marketplace.apps_allowlist",
    )

    /** Listed one policy per page, so paging and the `pageToken` check are exercised: the two types with two policies. */
    val PAGED_POLICY_TYPES = setOf("gmail.auto_forwarding", "gmail.imap_access")

    /** What `scenario/policies-type-400` makes Google refuse: the Drive check reads "could not read". */
    const val TYPE_400 = "drive_and_docs.external_sharing"

    /**
     * Forwarding to any address at the root, limited to the domain in `/Sales` (where bob@ forwards outside anyway: the
     * evidence upgrade); 2-step verification enforced only in `/Sales`; IMAP off by policy in `/Sales`, on in `/Leavers`
     * (nobody there uses it), not set at the root (dave@'s use shows it on); POP off at the root; Drive left to Google's
     * defaults except `/Sales/EU` and `/Leavers`, where one policy on both units (no `orgUnit`, its query two unit clauses joined
     * by `||`, ruling 537) allows no sharing outside the domain; Marketplace limited to a list of two apps; third-party apps
     * "sign-in only" (shown, not judged). A licence-conditioned policy enforces 2-step verification in `/Leavers` for the
     * Business Standard licence only: it applies to part of the unit, so `/Leavers` stays risky (ruling 514).
     */
    fun policies(today: LocalDate): List<StubPolicy> = listOf(
        StubPolicy("p-fwd-root", "gmail.auto_forwarding", ROOT_UNIT, 201.00010, mapOf("enableAutoForwarding" to true, "allowedForwardingDestination" to "ANY_ADDRESS")),
        StubPolicy("p-fwd-sales", "gmail.auto_forwarding", SALES_UNIT, 201.00020, mapOf("enableAutoForwarding" to true, "allowedForwardingDestination" to "INTERNAL_ADDRESSES")),
        StubPolicy("p-2sv-sales", "security.two_step_verification_enforcement", SALES_UNIT, 201.00030,
            mapOf("enforcedFrom" to today.minusDays(300).atStartOfDay().toInstant(ZoneOffset.UTC).toString())),
        StubPolicy("p-2sv-leavers-licence", "security.two_step_verification_enforcement", LEAVERS_UNIT, 201.00035,
            mapOf("enforcedFrom" to today.minusDays(300).atStartOfDay().toInstant(ZoneOffset.UTC).toString()),
            query = StubPolicy.unitClause(LEAVERS_UNIT) + " && entity.licenses.exists(license, license in ['/product/$GOOGLE_APPS/sku/$STANDARD_SKU'])"),
        StubPolicy("p-imap-sales", "gmail.imap_access", SALES_UNIT, 201.00040, mapOf("enableImapAccess" to false)),
        StubPolicy("p-imap-leavers", "gmail.imap_access", LEAVERS_UNIT, 201.00050,
            mapOf("enableImapAccess" to true, "imapAccessRestriction" to mapOf("allowAllMailClients" to true))),
        StubPolicy("p-pop-root", "gmail.pop_access", ROOT_UNIT, 201.00060, mapOf("enablePopAccess" to false)),
        StubPolicy("p-drive-two-units", "drive_and_docs.external_sharing", null, 201.00065, mapOf("externalSharingMode" to "DISALLOWED"),
            query = StubPolicy.unitClause(SALES_EU_UNIT) + " || " + StubPolicy.unitClause(LEAVERS_UNIT)),
        StubPolicy("p-3p-root", "api_controls.unconfigured_third_party_apps", ROOT_UNIT, 201.00070, mapOf("accessLevel" to "ALLOW_SIGN_IN_ONLY")),
        StubPolicy("p-mkt-root", "workspace_marketplace.apps_access_options", ROOT_UNIT, 201.00080, mapOf("accessLevel" to "ALLOW_LISTED_APPS")),
        StubPolicy("p-mkt-list", "workspace_marketplace.apps_allowlist", ROOT_UNIT, 201.00090, mapOf(
            "apps" to listOf(mapOf("applicationId" to "914438602226", "access" to "ALLOWED"), mapOf("applicationId" to "123456789012", "access" to "ALLOWED")),
        )),
    )

    val ROLES = listOf(
        StubRole("91000001", "_SEED_ADMIN_ROLE", system = true, superAdmin = true),
        StubRole("91000002", "_HELP_DESK_ADMIN_ROLE", system = true, superAdmin = false),
        StubRole("91000003", "_USER_MANAGEMENT_ADMIN_ROLE", system = true, superAdmin = false),
        StubRole("91000004", "Billing contact", system = false, superAdmin = false),
    )

    /** The unmatched account: a role on a user id the Directory does not list (a service account, a deleted user). */
    const val UNMATCHED_ASSIGNEE = "100000000000000000099"

    /** How far ahead carol@'s Help Desk role expires: "until {today + 14}". */
    const val CAROL_ROLE_DAYS = 14L

    val ROLE_ASSIGNMENTS = listOf(
        StubRoleAssignment("81000001", "91000001", id(1), "USER"),
        StubRoleAssignment("81000002", "91000002", id(4), "USER", unitId = SALES_UNIT, expiresDaysFromNow = CAROL_ROLE_DAYS),
        StubRoleAssignment("81000003", "91000003", "02e2egroup0001", "GROUP"),
        StubRoleAssignment("81000004", "91000004", UNMATCHED_ASSIGNEE, "USER"),
    )

    private fun e(local: String) = "$local@$DOMAIN"

    /** The fixture's admin log (docs/E2E.md): anchored to the day the state was made, at 09:30 UTC. */
    fun adminEvents(day: LocalDate): List<StubAdminEvent> {
        fun at(daysAgo: Long, minutes: Long = 0) = at(day, daysAgo).plusSeconds(minutes * 60)
        val admin = ADMIN_EMAIL
        val gmail = listOf("Autoforwarding", "Autoforwarding", "Autoforwarding", "Spam filter", "Approved senders", "Image URL proxy")
        return listOf(
            StubAdminEvent("q01", "SUSPEND_USER", admin, e("leaver"), at(40)),
            StubAdminEvent("q02", "CREATE_DATA_TRANSFER_REQUEST", admin, e("leaver"), at(39),
                listOf("DESTINATION_USER_EMAIL" to e("alice"), "APPLICATION_NAME" to listOf("Drive and Docs"))),
            StubAdminEvent("q03", "MAIL_ROUTING_DESTINATION_ADDED", admin, e("leaver"), at(39, 5), listOf("NEW_VALUE" to e("alice"))),
            StubAdminEvent("q04", "REVOKE_3LO_TOKEN", admin, e("leaver"), at(38), listOf("APP_NAME" to "Old CRM", "APP_ID" to "778")),
            StubAdminEvent("q05", "SUSPEND_USER", admin, e("small"), at(50)),
            // Its search query must reach no table and no evidence row.
            StubAdminEvent("q06", "REQUEST_MAILBOX_DUMP", admin, e("small"), at(45),
                listOf("SEARCH_QUERY_FOR_DUMP" to "from:boss@$DOMAIN secret", "PACKAGE_CONTENT" to "FULL_MESSAGE")),
            StubAdminEvent("q07", "CREATE_EMAIL_MONITOR", admin, e("bob"), at(3),
                listOf("EMAIL_MONITOR_DEST_EMAIL" to "watch@audit.outside.example", "END_DATE_TIME" to at(-30).toString(), "EMAIL_MONITOR_LEVEL_CHAT" to "FULL_MESSAGE")),
            StubAdminEvent("q08", "TURN_OFF_2_STEP_VERIFICATION", admin, e("erin"), at(2)),
            // The rename chain: an old event under small@'s earlier address reaches her seat.
            StubAdminEvent("q09", "REVOKE_ADMIN_PRIVILEGE", admin, e("small.old"), at(65)),
            StubAdminEvent("q10", "RENAME_USER", admin, e("small.old"), at(55), listOf("NEW_VALUE" to e("small"))),
            // An account Radar has no record of.
            StubAdminEvent("q11", "SUSPEND_USER", admin, e("former"), at(20)),
            // An actor outside the domain: a reseller.
            StubAdminEvent("q12", "ENFORCE_STRONG_AUTHENTICATION", "reseller@partner.example", null, at(20), listOf("OLD_VALUE" to "false", "NEW_VALUE" to "true")),
            StubAdminEvent("q13", "CHANGE_LICENSE_AUTO_ASSIGN", admin, null, at(10),
                listOf("PRODUCT_NAME" to "Google Workspace", "SKU_NAME" to STANDARD_NAME, "NEW_VALUE" to "false")),
            StubAdminEvent("q14", "ADD_APPLICATION", admin, null, at(15), listOf("APP_ID" to "1234", "APPLICATION_NAME" to "Zoom for Google Workspace")),
            // An automated follow-up: shown, never counted as an admin change.
            StubAdminEvent("q15", "UNSUSPEND_USER", null, e("former"), at(19), callerType = "KEY"),
        ) + gmail.mapIndexed { i, setting ->
            StubAdminEvent("g$i", "CHANGE_APPLICATION_SETTING", admin, null, at(1, i * 5L), listOf(
                "APPLICATION_NAME" to "Gmail", "SETTING_NAME" to setting, "OLD_VALUE" to "a", "APPLICATION_EDITION" to "business_standard_2021",
                "NEW_VALUE" to if (setting == "Approved senders") "approved.sender@partner.example" else "b",
            ))
        } + listOf(
            // Ruling 235, as seen live: one change logged once per edition, and a Gmail change logged again as an email setting at
            // the same second. Both are the changes above, so the counts stay "4 Gmail settings" and Spam filter is changed once.
            StubAdminEvent("g3-edition", "CHANGE_APPLICATION_SETTING", admin, null, at(1, 15), listOf(
                "APPLICATION_NAME" to "GMAIL", "SETTING_NAME" to "Spam filter", "OLD_VALUE" to "a", "APPLICATION_EDITION" to "business_starter_2020", "NEW_VALUE" to "b",
            )),
            StubAdminEvent("g4-email", "CHANGE_EMAIL_SETTING", admin, null, at(1, 20), listOf("SETTING_NAME" to "Approved senders list", "NEW_VALUE" to "b")),
        )
    }

    private fun users() = listOf(
        // Active by Gmail and Drive, yet the Directory's last login is 100 days old: SUPER_ADMIN_NOT_SIGNING_IN, and the sole super admin.
        // One passkey; both recovery details set (fake). Spec 2026-11-20 §10.
        StubUser("admin", id(1), superAdmin = true, lastLoginDaysAgo = 100, usedMb = 1_500_000, adminRoles = 1, passkeys = 1,
            recoveryEmail = RECOVERY_EMAIL, recoveryPhone = RECOVERY_PHONE),
        StubUser("alice", id(2), usedMb = 4_200_000, authorizedApps = 2, orgUnitPath = "/Sales/EU"),
        StubUser("bob", id(3), usedMb = 2_600_000, orgUnitPath = "/Sales"),
        // 2-step on, no passkey or key, no recovery details: ADMIN_NO_PASSKEY and SUPER_ADMIN_NO_RECOVERY once she is a super admin.
        StubUser("carol", id(4), usedMb = 2_400_000),
        StubUser("dave", id(5), usedMb = 2_200_000, lastLoginDaysAgo = 100, writes = false, imapOnly = true),
        StubUser("erin", id(6), usedMb = 1_800_000, twoSv = false),
        StubUser("dormant1", id(7), lastUseDaysAgo = 120, lastLoginDaysAgo = 120, usedMb = 300_000),
        StubUser("dormant2", id(8), lastUseDaysAgo = 150, lastLoginDaysAgo = 150, usedMb = 150_000),
        StubUser("leaver", id(9), suspended = true, lastUseDaysAgo = 200, lastLoginDaysAgo = 200, usedMb = 12_288, orgUnitPath = "/Leavers"),
        StubUser("small", id(10), suspended = true, lastUseDaysAgo = 210, lastLoginDaysAgo = 210, usedMb = 300, orgUnitPath = "/Leavers"),
        StubUser("nolicence", id(11), licensed = false, suspended = true, lastUseDaysAgo = 220, lastLoginDaysAgo = 220, usedMb = 5_000),
        StubUser("archived", id(12), licensed = false, archived = true, lastUseDaysAgo = 400, lastLoginDaysAgo = 400, usedMb = 7_000),
        // The one active seat in /Leavers: a shared inbox read on the web, so nobody there uses IMAP (the mail-apps review).
        StubUser("info", id(13), writes = false, lastLoginDaysAgo = 20, usedMb = 50_000, orgUnitPath = "/Leavers"),
        // Licensed, created long ago, nobody ever signed in, first password never set: DORMANT_SEAT, with the fact.
        StubUser("ghost", id(14), lastUseDaysAgo = null, neverSignedIn = true, firstPasswordNeverSet = true, usedMb = 0),
        // A hire who starts next week: inside the window, no finding, tagged on People.
        StubUser("newhire", id(15), lastUseDaysAgo = null, neverSignedIn = true, createdDaysAgo = 10, usedMb = 0),
    )

    class State {
        @Volatile var users: List<StubUser> = users()
        /** The day the admin log is anchored to (real time when the state was made), so moving the clock does not move the events. */
        private val adminLogDay: LocalDate = LocalDate.now(ZoneOffset.UTC)
        val adminEvents: MutableList<StubAdminEvent> = java.util.concurrent.CopyOnWriteArrayList(adminEvents(adminLogDay))
        /** Google's account warnings in the `login` log (spec 2026-11-20 §4). */
        val loginWarnings: MutableList<StubLoginWarning> = java.util.concurrent.CopyOnWriteArrayList(loginWarnings(adminLogDay))
        /** `POST /__stub/scenario/reject-strength-keys`: Google answers 400 to any request naming a sign-in strength key. */
        @Volatile var rejectStrengthKeys: Boolean = false
        /** `POST /__stub/scenario/recovery-refused`: the Directory answers 403 to a `users.get` asking for recovery details. */
        @Volatile var recoveryRefused: Boolean = false
        /** `POST /__stub/scenario/apps-odd-shape`: `accounts:authorized_apps` comes back as entries Radar cannot count. */
        @Volatile var appsOddShape: Boolean = false
        /** `POST /__stub/scenario/bands-refused`: Google answers 400 to a customer report naming the storage bands. */
        @Volatile var bandsRefused: Boolean = false
        /** `POST /__stub/scenario/dns-clean` and `dns-unknown`: what [FixtureDnsResolver] answers. */
        @Volatile var dns: DnsFixture = DnsFixture.GAPS
        /** Google's `drive` log (Drive sharing spec §9), anchored as the admin log. */
        val driveEvents: MutableList<StubDriveEvent> = java.util.concurrent.CopyOnWriteArrayList(driveEvents(adminLogDay))
        /** `scenario/drive-refused`: every Drive log request answers 403 `forbidden`. */
        @Volatile var driveRefused: Boolean = false
        /** `scenario/drive-flood`: [DRIVE_FLOOD_NAME] serves 12 pages. */
        @Volatile var driveFlood: Boolean = false
        val driveFloodEvents: List<StubDriveEvent> by lazy { driveFlood(adminLogDay) }
        /** `scenario/drive-silent`: every Drive name and every probe answers no events. */
        @Volatile var driveSilent: Boolean = false
        /** `scenario/drive-unknown-event`: Google answers 400 for [DRIVE_UNKNOWN_NAME]. */
        @Volatile var driveUnknown: Boolean = false
        /** Google's alert center (alert center spec §8), anchored as the admin log. */
        val alerts: MutableList<StubAlert> = java.util.concurrent.CopyOnWriteArrayList(alerts(adminLogDay))
        /** `scenario/alerts-refused`: alerts.list answers 403 `forbidden` (the connected admin lacks the alert center privilege). */
        @Volatile var alertsRefused: Boolean = false
        /** `scenario/alerts-disabled`: alerts.list answers 403 `SERVICE_DISABLED` (the API is off in Radar's Cloud project). */
        @Volatile var alertsDisabled: Boolean = false
        /** `scenario/alerts-scope-denied`: alerts.list answers 403 `insufficientPermissions` though the token carries the scope (ruling 924). */
        @Volatile var alertsScopeDenied: Boolean = false
        /** `scenario/alerts-flood`: 600 more alerts, six pages. */
        @Volatile var alertsFlood: Boolean = false
        val alertFloodList: List<StubAlert> by lazy { alertFlood(adminLogDay) }

        /** Google's `token` log (token log spec §7), anchored as the admin log. */
        val tokenEvents: MutableList<StubTokenEvent> = java.util.concurrent.CopyOnWriteArrayList(tokenEvents(adminLogDay))
        /** `scenario/token-refused`: every token log request answers 403 `forbidden`. */
        @Volatile var tokenRefused: Boolean = false
        /** `scenario/token-flood`: [TOKEN_FLOOD_NAME] serves 6 pages. */
        @Volatile var tokenFlood: Boolean = false
        val tokenFloodEvents: List<StubTokenEvent> by lazy { tokenFlood(adminLogDay) }
        /** `scenario/token-unknown-event`: Google answers 400 for [TOKEN_UNKNOWN_NAME]. */
        @Volatile var tokenUnknown: Boolean = false
        /** Phones and tablets (mobile devices spec §8), synced days anchored as the admin log. */
        @Volatile var devices: List<StubDevice> = devices(adminLogDay)
        val devicesFloodList: List<StubDevice> by lazy { devicesFlood(adminLogDay) }
        /** `scenario/devices-refused`: `mobiledevices.list` answers 403 `forbidden`. */
        @Volatile var devicesRefused: Boolean = false
        /** `scenario/devices-empty`: Google lists no device, as with mobile management off. */
        @Volatile var devicesEmpty: Boolean = false
        /** `scenario/devices-flood`: 31 pages, one more than the app reads. */
        @Volatile var devicesFlood: Boolean = false
        /** `scenario/devices-ignore-mask`: Google sends every field, the IMEI and serial number too, whatever the mask. */
        @Volatile var devicesIgnoreMask: Boolean = false
        /** Data transfer spec §9: `scenario/transfer-refused` (insert 400), `transfer-lost-answer` (stored, then 503), `transfer-fails`. */
        @Volatile var transferRefused: Boolean = false
        @Volatile var transferLostAnswer: Boolean = false
        @Volatile var transferFails: Boolean = false
        /** `POST /__stub/scenario/admin-log-refused`: every admin log request answers 403. */
        @Volatile var adminLogRefused: Boolean = false
        /** `POST /__stub/scenario/admin-log-flood`: `CHANGE_APPLICATION_SETTING` has six pages. */
        @Volatile var adminLogFlood: Boolean = false
        /** `POST /__stub/scenario/admin-log-unknown-event`: Google answers 400 for this one name. */
        @Volatile var adminLogUnknown: String? = null
        /** The (email -> sku) a core licence is held on. An approved release takes one out; its undo puts it back. */
        val coreLicences: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap(
            users.filter { it.licensed }.associate { it.email to STANDARD_SKU },
        )
        /** (email, product) -> the add-on held. An approved release takes one out; its undo puts it back. */
        val addOns: MutableMap<Pair<String, String>, StubAddOn> = java.util.concurrent.ConcurrentHashMap(
            mapOf(
                ("dormant1@$DOMAIN" to APPSHEET) to APPSHEET_STANDARD,
                ("bob@$DOMAIN" to APPSHEET) to APPSHEET_STANDARD,
                ("leaver@$DOMAIN" to VOICE_STARTER.product) to VOICE_STARTER,
                ("small@$DOMAIN" to VAULT.product) to VAULT,
                ("nolicence@$DOMAIN" to VAULT_FORMER.product) to VAULT_FORMER,
                ("archived@$DOMAIN" to ARCHIVED_STANDARD.product) to ARCHIVED_STANDARD,
            ),
        )
        /** `POST /__stub/scenario/addon-refused`: Licensing answers 403 for AppSheet. */
        val refusedProducts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        @Volatile var label: String = "first-scan"
        /** Groups audit spec §7: `scenario/groups-refused` (the list answers 403), `groups-settings-disabled` (the Groups Settings API
         *  is off in the project: 403 `accessNotConfigured`), `groups-flood` (260 more groups), `groups-closed` (the forum invited-only). */
        @Volatile var groupsRefused: Boolean = false
        @Volatile var groupsSettingsDisabled: Boolean = false
        @Volatile var groupsFlood: Boolean = false
        @Volatile var groupsClosed: Boolean = false
        /** Ruling 994: `scenario/groups-forum-deleted` takes `public-forum@` out of the domain. */
        @Volatile var forumDeleted: Boolean = false
        fun allGroups(): List<StubGroup> = (groups(groupsClosed) + if (groupsFlood) bulkGroups() else emptyList())
            .filterNot { forumDeleted && it.id == "g-forum" }.sortedBy { it.email }
        /** Google documents a negative total for some customers; `POST /__stub/scenario/negative-total-quota` answers as one. */
        @Volatile var negativeTotalQuota: Boolean = false
        /** `POST /__stub/scenario/reject-mail-app-keys`: Google answers 400 to any request naming a mail-app key. */
        @Volatile var rejectMailAppKeys: Boolean = false
        /** `POST /__stub/scenario/hygiene-empty`: the Accounts report asked for the hygiene parameters has no rows, every date only partly landed. */
        @Volatile var hygieneEmpty: Boolean = false
        /** `POST /__stub/scenario/forwarding-refused`: the login audit log answers 403. */
        @Volatile var forwardingRefused: Boolean = false
        /** The day the policies and roles are dated from (real time when the state was made), as the admin log. */
        val securityDay: LocalDate = adminLogDay
        /** Policy requests answered since the state was made: the second one is a 429 (pacing and retry, spec §6.2). */
        val policyRequests = java.util.concurrent.atomic.AtomicInteger()
        /** `scenario/policies-refused`: every Policy request answers 403, as for an account no longer super admin. */
        @Volatile var policiesRefused: Boolean = false
        /** `scenario/policies-disabled`: 403 `SERVICE_DISABLED`, the Cloud Identity API off in the app's own project. */
        @Volatile var policiesDisabled: Boolean = false
        /** `scenario/policies-type-400`: Google answers 400 for [TYPE_400]. */
        @Volatile var policyType400: Boolean = false
        /** `scenario/orgunits-refused`: `orgunits.list` answers 403. */
        @Volatile var orgUnitsRefused: Boolean = false
        /** `scenario/roles-refused`: `roles.list` and `roleAssignments.list` answer 403. */
        @Volatile var rolesRefused: Boolean = false

        fun user(key: String): StubUser? = users.firstOrNull { it.id == key || it.email.equals(key, ignoreCase = true) }

        fun next(now: Instant) {
            users = users.filterNot { it.local == GONE_ON_NEXT }
            coreLicences.remove("$GONE_ON_NEXT@$DOMAIN")
            adminEvents += StubAdminEvent("q-next-erin", "DELETE_USER", ADMIN_EMAIL, "$GONE_ON_NEXT@$DOMAIN", now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
            // Spec 2026-11-20 §10: a warning new on the second scan, for the briefing's FLAGGED line. Once: a later scan sees nothing new.
            if (loginWarnings.none { it.qualifier == "w-next-alice" }) {
                loginWarnings += StubLoginWarning("w-next-alice", "gov_attack_warning", "alice@$DOMAIN", now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
            }
            // Drive sharing spec §9: a file bob@ makes public, new on the second scan. Once, as the warning.
            if (driveEvents.none { it.qualifier == "d-next-bob" }) driveEvents += driveNext(now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
            // Token log spec §7: alice@ gives Miro access, once.
            if (tokenEvents.none { it.qualifier == "t-next-alice" }) tokenEvents += tokenNext(now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
            // Alert center spec §8: a domain data export alert, once.
            if (alerts.none { it.id == "al-next" }) alerts += alertNext(now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
            // Mobile devices spec §8: the admin wiped the account from leaver@'s Pixel, so the second scan resolves its finding.
            devices = devices.map { if (it.id == "01") it.copy(status = "ACCOUNT_WIPED") else it }
            label = "second-scan: $GONE_ON_NEXT@$DOMAIN removed, a government-backed attack warning on alice@$DOMAIN, a file made public by bob@$DOMAIN, Miro given access by alice@$DOMAIN, a data export alert, leaver@$DOMAIN's Pixel wiped"
        }

        /** The pool Business Standard gives these seats, or Google's negative total. */
        fun totalQuotaMb(): Long = if (negativeTotalQuota) -1 else coreLicences.size * STANDARD_POOL_MB

        fun useNegativeTotalQuota() {
            negativeTotalQuota = true
            label += ", negative total quota"
        }

        fun adminSignedIn() {
            users = users.map { if (it.superAdmin) it.copy(lastLoginDaysAgo = 1) else it }
            label += ", admin signed in"
        }

        /**
         * Admin-log poll spec (2026-11-21), docs/E2E.md step 17: what lands in the logs between two scans, twenty minutes before
         * [now]: a super admin made of `bob@`, 2-step verification turned off for `admin@` (a super admin), an email monitor on
         * `alice@` to an outside domain, and Google disabling `carol@` as hijacked (all high-risk); `dave@` suspended (not). Each
         * call adds a new set, keyed by its time, so a later day has its own.
         */
        fun dailyCheckEvents(now: Instant) {
            val at = now.minus(20, java.time.temporal.ChronoUnit.MINUTES).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            val q = "p${at.epochSecond}"
            adminEvents += StubAdminEvent("$q-bob", "ASSIGN_ROLE", ADMIN_EMAIL, "bob@$DOMAIN", at, listOf("ROLE_NAME" to "_SEED_ADMIN_ROLE", "ROLE_ASSIGNMENT_ID" to "91"))
            adminEvents += StubAdminEvent("$q-2sv", "TURN_OFF_2_STEP_VERIFICATION", ADMIN_EMAIL, ADMIN_EMAIL, at.plusSeconds(60))
            adminEvents += StubAdminEvent("$q-mon", "CREATE_EMAIL_MONITOR", ADMIN_EMAIL, "alice@$DOMAIN", at.plusSeconds(120),
                listOf("EMAIL_MONITOR_DEST_EMAIL" to "watcher@audit.outside.example", "EMAIL_MONITOR_LEVEL_CHAT" to "FULL_MESSAGE"))
            adminEvents += StubAdminEvent("$q-dave", "SUSPEND_USER", ADMIN_EMAIL, "dave@$DOMAIN", at.plusSeconds(180))
            loginWarnings += StubLoginWarning("$q-carol", "account_disabled_hijacked", "carol@$DOMAIN", at.plusSeconds(240))
            label += ", daily-check events at $at"
        }

        fun secondSuperAdmin(now: Instant) {
            users = users.map { if (it.local == "carol") it.copy(superAdmin = true, adminRoles = 1) else it }
            // Live 2026-11-19: making a super admin logs ASSIGN_ROLE with _SEED_ADMIN_ROLE, not GRANT_ADMIN_PRIVILEGE.
            adminEvents += StubAdminEvent("q-carol", "ASSIGN_ROLE", ADMIN_EMAIL, "carol@$DOMAIN", now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
                listOf("ROLE_NAME" to "_SEED_ADMIN_ROLE", "ROLE_ASSIGNMENT_ID" to "77"))
            label += ", carol is a second super admin"
        }
    }

    /** Most accounts existed long before any window: their verdicts do not rest on a young account. */
    fun createdAt(today: LocalDate, u: StubUser): Instant = today.minusDays(u.createdDaysAgo).atStartOfDay().toInstant(ZoneOffset.UTC)

    /** Google's "never" for a timestamp. */
    const val NEVER = "1970-01-01T00:00:00.000Z"

    fun at(today: LocalDate, daysAgo: Long): Instant = today.minusDays(daysAgo).atTime(9, 30).toInstant(ZoneOffset.UTC)
}
