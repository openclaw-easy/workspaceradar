package e2e

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** One Directory user of the fixture domain, and what the usage reports say about them. */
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
) {
    val email: String get() = "$local@${StubDomain.DOMAIN}"
}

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
    val ARCHIVED_STANDARD = StubAddOn("101034", "1010340002", "Google Workspace Business Standard - Archived User")

    /** Products this domain does not have, answered as Google might (checked live, spec §3): a 400 for one, a 404 for another. */
    const val NOT_READABLE_400 = "101005"
    const val NOT_FOUND_404 = "101040"

    /** Every add-on product the app lists; anything else is refused as unrecognised. */
    val ADD_ON_PRODUCTS = setOf("101034", "Google-Vault", "101033", "101038", "101054", "101005", "101040", "101036", "101039", "101052", "101050", "101043")

    const val FORWARDS_TO = "partner@agency-outside.example"

    /** What `POST /__stub/scenario/next` takes out of the Directory, for USER_GONE. */
    const val GONE_ON_NEXT = "erin"

    /** Accounts data lands late: the newest whole day a report answers for is this many days back. */
    const val LANDED_LAG_DAYS = 3L

    /** How many days back a usage report's timestamps reach. */
    const val REPORT_REACH_DAYS = 30L

    private fun id(n: Int) = "1000000000000000000%02d".format(n)

    private fun users() = listOf(
        // Active by Gmail and Drive, yet the Directory's last login is 100 days old: SUPER_ADMIN_NOT_SIGNING_IN, and the sole super admin.
        StubUser("admin", id(1), superAdmin = true, lastLoginDaysAgo = 100, usedMb = 1_500_000, adminRoles = 1),
        StubUser("alice", id(2), usedMb = 4_200_000, authorizedApps = 2),
        StubUser("bob", id(3), usedMb = 2_600_000),
        StubUser("carol", id(4), usedMb = 2_400_000),
        StubUser("dave", id(5), usedMb = 2_200_000, lastLoginDaysAgo = 100, writes = false, imapOnly = true),
        StubUser("erin", id(6), usedMb = 1_800_000, twoSv = false),
        StubUser("dormant1", id(7), lastUseDaysAgo = 120, lastLoginDaysAgo = 120, usedMb = 300_000),
        StubUser("dormant2", id(8), lastUseDaysAgo = 150, lastLoginDaysAgo = 150, usedMb = 150_000),
        StubUser("leaver", id(9), suspended = true, lastUseDaysAgo = 200, lastLoginDaysAgo = 200, usedMb = 12_288),
        StubUser("small", id(10), suspended = true, lastUseDaysAgo = 210, lastLoginDaysAgo = 210, usedMb = 300),
        StubUser("nolicence", id(11), licensed = false, suspended = true, lastUseDaysAgo = 220, lastLoginDaysAgo = 220, usedMb = 5_000),
        StubUser("archived", id(12), licensed = false, archived = true, lastUseDaysAgo = 400, lastLoginDaysAgo = 400, usedMb = 7_000),
        StubUser("info", id(13), writes = false, lastLoginDaysAgo = 20, usedMb = 50_000),
        // Licensed, created long ago, nobody ever signed in, first password never set: DORMANT_SEAT, with the fact.
        StubUser("ghost", id(14), lastUseDaysAgo = null, neverSignedIn = true, firstPasswordNeverSet = true, usedMb = 0),
        // A hire who starts next week: inside the window, no finding, tagged on People.
        StubUser("newhire", id(15), lastUseDaysAgo = null, neverSignedIn = true, createdDaysAgo = 10, usedMb = 0),
    )

    class State {
        @Volatile var users: List<StubUser> = users()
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
        /** Google documents a negative total for some customers; `POST /__stub/scenario/negative-total-quota` answers as one. */
        @Volatile var negativeTotalQuota: Boolean = false
        /** `POST /__stub/scenario/reject-mail-app-keys`: Google answers 400 to any request naming a mail-app key. */
        @Volatile var rejectMailAppKeys: Boolean = false

        fun user(key: String): StubUser? = users.firstOrNull { it.id == key || it.email.equals(key, ignoreCase = true) }

        fun next() {
            users = users.filterNot { it.local == GONE_ON_NEXT }
            coreLicences.remove("$GONE_ON_NEXT@$DOMAIN")
            label = "second-scan: $GONE_ON_NEXT@$DOMAIN removed"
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

        fun secondSuperAdmin() {
            users = users.map { if (it.local == "carol") it.copy(superAdmin = true, adminRoles = 1) else it }
            label += ", carol is a second super admin"
        }
    }

    /** Most accounts existed long before any window: their verdicts do not rest on a young account. */
    fun createdAt(today: LocalDate, u: StubUser): Instant = today.minusDays(u.createdDaysAgo).atStartOfDay().toInstant(ZoneOffset.UTC)

    /** Google's "never" for a timestamp. */
    const val NEVER = "1970-01-01T00:00:00.000Z"

    fun at(today: LocalDate, daysAgo: Long): Instant = today.minusDays(daysAgo).atTime(9, 30).toInstant(ZoneOffset.UTC)
}
