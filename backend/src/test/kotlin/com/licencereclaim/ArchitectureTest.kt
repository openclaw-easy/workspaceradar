package com.licencereclaim

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

/**
 * Rule 8 (CLAUDE.md): we change nothing without the admin's explicit approval of that specific
 * change, and every change is traceable to the approval and to Google's response. Step 2 adds the
 * one allow-listed write package (`google/write/`, agent spec §4.6); the path literals the allow-list
 * pins are the segments `HttpGoogleWorkspaceWriter` concatenates (Task 2 writes URLs from exactly
 * those five string literals). The read interface declares no mutating method, but the HTTP client
 * could still reach a mutating endpoint by URL. This fails the build if one appears outside it.
 */
class ArchitectureTest {

    private val mainSources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()

    /**
     * `File(...).walkTopDown()` over a non-existent or wrong path silently yields an empty
     * sequence -- nothing pins this test's working directory, so a moved or misconfigured
     * source root would make every check below pass vacuously on an empty set, and the guard
     * would be trusted precisely because the build is green. Fail loudly instead: assert the
     * scan actually found real, known source before trusting what it did or didn't find in it.
     */
    @BeforeEach
    fun `the source scan is not silently empty`() {
        assertThat(mainSources).describedAs("src/main/kotlin scan").isNotEmpty()
        assertThat(mainSources.map { it.name })
            .describedAs("known file the scan must find")
            .contains("HttpGoogleWorkspaceClient.kt")
    }

    /**
     * Denies by default: this looks for "googleapis.com" generally, after first subtracting
     * "oauth2.googleapis.com" from the text. Task 16 legitimately POSTs to
     * oauth2.googleapis.com to exchange an authorization code for an access token -- that call
     * mutates no Google *resource* (no user, licence or report is touched), so it must not trip
     * this guard.
     *
     * An earlier version of this test allowlisted "admin.googleapis.com" and
     * "licensing.googleapis.com" specifically, to let that OAuth POST through. That was wrong:
     * the Directory API is also served at
     * "https://www.googleapis.com/admin/directory/v1/users/{id}", which is neither allowlisted
     * host, so a mutating call written against that alias -- or any other Google host nobody
     * has thought to allowlist yet -- would have passed the guard silently. An allowlist denies
     * nothing it hasn't heard of. Subtracting the one known-legitimate host and then denying
     * "googleapis.com" generally keeps the OAuth exchange passing while still denying every
     * other Google host by default. Do not go back to an allowlist here.
     *
     * The rule is a function over any file list, so a test can prove it still bites.
     */
    private fun mutatingOffenders(files: List<File>): List<File> = files.filter { file ->
        val text = file.readText()
        val textExcludingOAuthHost = text.replace("oauth2.googleapis.com", "")
        listOf(".delete(", ".put(", ".patch(", ".post(").any { it in text } && "googleapis.com" in textExcludingOAuthHost
    }

    private fun inWritePackage(f: File) = f.path.replace('\\', '/').contains("/google/write/")

    @Test
    fun `no source outside the write package performs a mutating HTTP call to a Google host`() {
        assertThat(mutatingOffenders(mainSources.filterNot(::inWritePackage))).describedAs("mutating Google call").isEmpty()
    }

    /** The deny rule is proven on a synthetic offender, so an edit that blunts it fails here (spec §10). */
    @Test
    fun `the deny rule still catches a mutating call outside the write package`() {
        val dir = java.nio.file.Files.createTempDirectory("arch").toFile()
        val offender = File(dir, "Rogue.kt").apply { writeText("val x = restClient.delete().uri(\"https://licensing.googleapis.com/x\")") }
        assertThat(mutatingOffenders(listOf(offender))).containsExactly(offender)
        offender.delete(); dir.delete()
    }

    /**
     * Agent spec §4.6, data transfer spec (2026-11-21) §4: inside `google/write/` exactly four mutating calls exist (release,
     * re-assign, set suspended, request a data transfer), each on one path template, and no other mutating verb or Google path
     * appears. The paths are pinned as literals here, not read from the code, so a fifth endpoint cannot slip in by editing a
     * constant. The verbs are chosen in one place, so each appears once; the endpoint names pin the four writes themselves.
     */
    @Test
    fun `the write package holds exactly the four allowed mutating endpoints`() {
        val writeSources = mainSources.filter(::inWritePackage)
        assertThat(writeSources.map { it.name }).contains("HttpGoogleWorkspaceWriter.kt", "GoogleWorkspaceWriter.kt")
        val text = writeSources.joinToString("\n") { it.readText() }
        assertThat(text).doesNotContain(".patch(")
        // Every string literal that starts with a slash: the URL segments the writer concatenates, and nothing else may.
        val paths = Regex("\"(/[^\"]*)\"").findAll(text).map { it.groupValues[1] }.toSet()
        assertThat(paths).containsExactlyInAnyOrder(
            "/apps/licensing/v1/product/", "/sku/", "/user/", "/user",
            "/admin/directory/v1/users/",
            "/admin/datatransfer/v1/applications", "/admin/datatransfer/v1/transfers", "/admin/datatransfer/v1/transfers/",
        )
        // Every call the writer performs, by its endpoint name and verb: the four writes and the reads that check them.
        // N-3: the endpoint and verb may sit on the call's next lines; every call site must be read by name, or the pin is blind.
        val calls = Regex("""perform\(\s*"([a-zA-Z.]+)",\s*"([A-Z]+)"""").findAll(text).toList()
        val callSites = Regex("""(?<!fun )\bperform\(""").findAll(text).count()
        assertThat(calls).describedAs("every perform( call names its endpoint and verb").hasSize(callSites)
        val performed = calls.map { it.groupValues[1] to it.groupValues[2] }.toSet()
        assertThat(performed.filter { it.second != "GET" }).containsExactlyInAnyOrder(
            "licensing.licenseAssignments.delete" to "DELETE", "licensing.licenseAssignments.insert" to "POST",
            "directory.users.update" to "PUT", "datatransfer.transfers.insert" to "POST",
        )
        assertThat(Regex("\\.delete\\(").findAll(text).count()).isEqualTo(1)
        assertThat(Regex("\\.post\\(").findAll(text).count()).isEqualTo(1)
        assertThat(Regex("\\.put\\(").findAll(text).count()).isEqualTo(1)
    }

    /**
     * Spec §4.6: the writer has one caller. The factory counts too: `writers.forTenant(id).releaseLicence(..)`
     * reaches a write without ever naming the writer's interface.
     */
    @Test
    fun `GoogleWorkspaceWriter is referenced only from the write package and ActionExecutor`() {
        val users = mainSources.filter { f -> f.readText().let { "GoogleWorkspaceWriter" in it || "GoogleWriterFactory" in it } }
        assertThat(users).isNotEmpty()
        assertThat(users.filterNot { inWritePackage(it) || it.name == "ActionExecutor.kt" }.map { it.path }).isEmpty()
    }

    /**
     * The guard above recognises one code shape: a RestClient verb and a Google host literal in
     * the same file. A verb chosen at runtime (`method(HttpMethod.DELETE)`) or a second HTTP
     * client would not be that shape, so neither may appear in main at all; every HTTP call in
     * this product goes through RestClient's named verbs (2026-10-25 audit).
     */
    @Test
    fun `no source chooses an HTTP verb at runtime or uses a second HTTP client`() {
        val forbidden = listOf("HttpMethod", ".method(", "java.net.http", "HttpURLConnection", "okhttp3", "org.apache.http")
        val offenders = mainSources.filter { file ->
            val text = file.readText()
            forbidden.any { it in text }
        }
        assertThat(offenders).describedAs("runtime HTTP verb or second HTTP client").isEmpty()
    }

    /**
     * Groups audit spec (2026-11-21) §5, ruling 951: `apps.groups.settings` has no read-only variant (Google words it "view and
     * manage"), so the guarantee that Radar only reads groups is pinned here, not left to the scope. Only the read client names a
     * Groups path, it holds no mutating verb at all, only `OAuthScopes` names the two scopes, and the write package names no group.
     */
    @Test
    fun `the groups audit only reads groups and their settings`() {
        val namers = mainSources.filter { f -> GROUP_PATHS.any { it in f.readText() } }
        assertThat(namers.map { it.name }).describedAs("files naming a Groups endpoint").containsExactly("HttpGoogleWorkspaceClient.kt")
        assertThat(groupMutators(namers)).describedAs("a mutating call beside a Groups endpoint").isEmpty()
        val scopeNamers = mainSources.filter { f -> f.readText().let { "auth/apps.groups.settings" in it || "auth/admin.directory.group" in it } }
        assertThat(scopeNamers.map { it.name }).describedAs("files naming a groups scope").containsExactly("OAuthScopes.kt")
        val writes = mainSources.filter(::inWritePackage).filter { f -> f.readText().let { t -> GROUP_PATHS.any { it in t } || "GROUPS_" in t } }
        assertThat(writes).describedAs("the write package naming a group").isEmpty()
        assertThat(com.licencereclaim.auth.GrantFeature.GROUPS_READ.scopes).describedAs("no write scope in the groups grant")
            .containsExactly("https://www.googleapis.com/auth/admin.directory.group.readonly", "https://www.googleapis.com/auth/apps.groups.settings")
    }

    /** The groups rule is proven on synthetic offenders, so an edit that blunts it fails here. */
    @Test
    fun `the groups rule still catches a settings update and a member insert`() {
        val dir = java.nio.file.Files.createTempDirectory("arch-groups").toFile()
        val patch = File(dir, "RoguePatch.kt").apply { writeText("val x = restClient.patch().uri(base + \"/groups/v1/groups/\" + email)") }
        val insert = File(dir, "RogueInsert.kt").apply { writeText("val x = restClient.post().uri(base + \"/admin/directory/v1/groups/\" + id + \"/members\")") }
        val read = File(dir, "Reader.kt").apply { writeText("val x = restClient.get().uri(base + \"/groups/v1/groups/\" + email)") }
        assertThat(groupMutators(listOf(patch, insert, read))).containsExactlyInAnyOrder(patch, insert)
        listOf(patch, insert, read).forEach { it.delete() }; dir.delete()
    }

    private fun groupMutators(files: List<File>): List<File> = files.filter { f ->
        val text = f.readText()
        listOf(".delete(", ".put(", ".patch(", ".post(").any { it in text } && GROUP_PATHS.any { it in text }
    }

    /** Spec 2026-11-20 §3.1, ruling 414: dnsjava is reached only through `dns/DnsJavaResolver`, behind `MailDnsResolver`. */
    @Test
    fun `only the DNS resolver may import dnsjava`() {
        val users = mainSources.filter { "org.xbill" in it.readText() }
        assertThat(users).describedAs("files naming dnsjava").hasSize(1)
        assertThat(users.single().path.replace('\\', '/')).endsWith("/com/licencereclaim/dns/DnsJavaResolver.kt")
    }

    @Test
    fun `no source mentions a restricted content scope`() {
        val restricted = listOf("auth/gmail.", "auth/drive", "auth/calendar", "mail.google.com")
        val offenders = mainSources.filter { file -> restricted.any { it in file.readText() } }
        assertThat(offenders).describedAs("restricted OAuth scope").isEmpty()
    }

    /**
     * Drive sharing spec §7.3, ruling 677: the Drive log is read through the Reports API under the held audit scope only. No source
     * names a Drive API host or a Drive scope, and no scope Radar asks for is one: Rule 1 as a build failure, not a review comment.
     * It scans `src/main` only (Batch A review 7): tests and the e2e stub may name the hosts in order to refuse them, and every
     * scope Radar can ask for lives in `OAuthScopes` and `GrantFeature`, which the second half reads directly.
     */
    @Test
    fun `no source names a Drive API host or a Drive scope`() {
        val offenders = mainSources.filter { DRIVE_API.containsMatchIn(it.readText()) }
        assertThat(offenders.map { it.path }).describedAs("a Drive API host or scope").isEmpty()
        val asked = com.licencereclaim.auth.OAuthScopes.WITH_ACTIONS + com.licencereclaim.auth.OAuthScopes.SECURITY_READ +
            com.licencereclaim.auth.OAuthScopes.OPTIONAL + com.licencereclaim.auth.GrantFeature.entries.flatMap { it.scopes }
        assertThat(asked).describedAs("guard the guard: the scopes were found").isNotEmpty()
        assertThat(asked.filter { DRIVE_API.containsMatchIn(it) || "/auth/drive" in it }).describedAs("a Drive scope Radar asks for").isEmpty()
    }

    /**
     * Alert center spec §6, ruling 902: `apps.alerts` lets an app delete and restore alerts, and Google offers no read-only variant.
     * Radar only lists them. No source in main may name a path of a method that changes an alert (`delete`, `undelete`,
     * `batchDelete`, `batchUndelete`, `feedback`, the customer `settings`) or that reaches one alert by id (`get`, `getMetadata`
     * are not used either, so `/v1beta1/alerts/` never appears); the Alert Center host lives in the read client alone, and every use of
     * its base URL is the list path. The guard is proven on synthetic offenders below.
     */
    private fun alertCenterOffenders(files: List<File>): List<String> = files.flatMap { file ->
        val text = file.readText()
        buildList {
            if (ALERT_MUTATION.containsMatchIn(text)) add("${file.name}: a path that changes an alert or reads one by id")
            if ("alertcenter.googleapis.com" in text && file.name != "HttpGoogleWorkspaceClient.kt") add("${file.name}: names the Alert Center host")
            Regex("""\$\{?alertCenterBaseUrl\}?([^"]*)""").findAll(text).forEach { m ->
                if (!m.groupValues[1].startsWith("/v1beta1/alerts?")) add("${file.name}: the Alert Center base URL used for ${m.groupValues[1]}")
            }
            if ("auth/apps.alerts" in text && file.name != "OAuthScopes.kt") add("${file.name}: names the alerts scope outside OAuthScopes")
        }
    }

    @Test
    fun `no source can delete, restore or change one of Google's alerts, and the alert read is the list alone`() {
        assertThat(alertCenterOffenders(mainSources)).describedAs("an Alert Center call beyond alerts.list").isEmpty()
        val client = mainSources.single { it.name == "HttpGoogleWorkspaceClient.kt" }.readText()
        assertThat(Regex("""\$\{?alertCenterBaseUrl\}?/v1beta1/alerts\?""").findAll(client).count()).describedAs("exactly one Alert Center URL").isEqualTo(1)
    }

    @Test
    fun `the alert guard catches every shape it is there for`() {
        val dir = kotlin.io.path.createTempDirectory("alert-guard").toFile()
        try {
            listOf(
                "val u = \"\$alertCenterBaseUrl/v1beta1/alerts/\$id\"",
                "val u = \"\$alertCenterBaseUrl/v1beta1/alerts/\$id:undelete\"",
                "val u = \"https://alertcenter.googleapis.com/v1beta1/alerts:batchDelete\"",
                "val u = \"\$alertCenterBaseUrl/v1beta1/alerts:batchUndelete\"",
                "val u = \"\$alertCenterBaseUrl/v1beta1/alerts/\$id/feedback\"",
                "val u = \"\$alertCenterBaseUrl/v1beta1/settings\"",
                "val u = \"\${alertCenterBaseUrl}/v1beta1/settings\"",
                "val s = \"https://www.googleapis.com/auth/apps.alerts\"",
            ).forEachIndexed { i, line ->
                val offender = File(dir, "Rogue$i.kt").apply { writeText(line) }
                assertThat(alertCenterOffenders(listOf(offender))).describedAs(line).isNotEmpty()
            }
            val fine = File(dir, "HttpGoogleWorkspaceClient.kt").apply { writeText("append(\"\$alertCenterBaseUrl/v1beta1/alerts?pageSize=100\")") }
            assertThat(alertCenterOffenders(listOf(fine))).isEmpty()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the Drive guard catches every shape it is there for, and not the audit log's own path`() {
        listOf(
            "https://www.googleapis.com/drive/v3/files", "https://drive.googleapis.com/drive/v3/files?q=x",
            "https://www.googleapis.com/auth/drive", "https://www.googleapis.com/auth/drive.readonly",
            "https://www.googleapis.com/auth/drive.metadata", "https://www.googleapis.com/auth/drive.metadata.readonly",
            // Final review 7: the Drive Activity and Drive Labels APIs are Drive APIs too.
            "https://driveactivity.googleapis.com/v2/activity:query", "https://drivelabels.googleapis.com/v2/labels",
            "https://www.googleapis.com/auth/drive.activity.readonly", "https://www.googleapis.com/auth/drive.labels.readonly",
        ).forEach { assertThat(DRIVE_API.containsMatchIn(it)).describedAs(it).isTrue() }
        val dir = kotlin.io.path.createTempDirectory("drive-guard").toFile()
        try {
            val offender = File(dir, "Rogue.kt").apply { writeText("val u = \"https://drive.googleapis.com/drive/v3/files\"") }
            assertThat(DRIVE_API.containsMatchIn(offender.readText())).isTrue()
        } finally {
            dir.deleteRecursively()
        }
        assertThat(DRIVE_API.containsMatchIn("\$adminBaseUrl/admin/reports/v1/activity/users/all/applications/drive")).isFalse()
        assertThat(DRIVE_API.containsMatchIn("drive:timestamp_last_active_usage")).isFalse()
    }

    /**
     * Mobile devices spec (2026-11-21), ruling 1017: Radar reads the device list and nothing else. No main source names a device
     * action or a single device's path (`devices/mobile/{id}`, `/action`), `mobiledevices.action`, `mobiledevices.delete`, or a
     * mobile device scope other than the read-only one; and no scope Radar can ask for is one.
     */
    @Test
    fun `no source can approve, block, wipe or delete a mobile device`() {
        val offenders = mainSources.filter { DEVICE_WRITE.containsMatchIn(it.readText()) }
        assertThat(offenders.map { it.path }).describedAs("a mobile device action, delete or write scope").isEmpty()
        val asked = com.licencereclaim.auth.OAuthScopes.WITH_ACTIONS + com.licencereclaim.auth.GrantFeature.entries.flatMap { it.scopes }
        assertThat(asked).contains(com.licencereclaim.auth.OAuthScopes.DEVICES_READ)
        assertThat(asked.filter { "device.mobile" in it }).describedAs("the only mobile device scope").containsOnly(com.licencereclaim.auth.OAuthScopes.DEVICES_READ)
        // The one read path exists, so the guard is looking at real code.
        assertThat(mainSources.filter { "/devices/mobile?projection=" in it.readText() }.map { it.name }).containsExactly("HttpGoogleWorkspaceClient.kt")
    }

    @Test
    fun `the device guard catches every shape it is there for, and not the list read`() {
        listOf(
            "\$adminBaseUrl/admin/directory/v1/customer/my_customer/devices/mobile/\$id/action",
            "\$adminBaseUrl/admin/directory/v1/customer/my_customer/devices/mobile/\$resourceId",
            "\"devices/mobile/\" + id", "mobiledevices.action", "mobiledevices.delete",
            "https://www.googleapis.com/auth/admin.directory.device.mobile",
            "https://www.googleapis.com/auth/admin.directory.device.mobile.action",
            "{\"action\": \"admin_account_wipe\"}",
        ).forEach { assertThat(DEVICE_WRITE.containsMatchIn(it)).describedAs(it).isTrue() }
        listOf(
            "\$adminBaseUrl/admin/directory/v1/customer/\$MY_CUSTOMER/devices/mobile?projection=\${MobileDeviceRead.PROJECTION}",
            "\"mobiledevices.list\"",
            "https://www.googleapis.com/auth/admin.directory.device.mobile.readonly",
        ).forEach { assertThat(DEVICE_WRITE.containsMatchIn(it)).describedAs(it).isFalse() }
    }

    @Test
    fun `no money type uses floating point`() {
        val offenders = mainSources.filter { file ->
            val text = file.readText()
            ("Double" in text || "Float" in text || "BigDecimal" in text) &&
                ("Money" in text || "minor" in text)
        }
        assertThat(offenders).describedAs("floating point in the money path").isEmpty()
    }

    /**
     * The decision engines (dormancy, pricing, savings, ai) and the money type are pure functions
     * of their inputs -- no I/O, no ambient clock, no Spring annotations. That purity is what
     * lets them be tested exhaustively with no database, no network and no Spring context.
     * `EngineConfig` wires them as beans for stages that need them injected, precisely so this
     * property never has to be traded away for DI convenience -- see that class's KDoc. This
     * guard exists because the trade is invisible in the moment it happens: annotating an
     * engine directly still compiles, still passes every existing test, and only shows up as a
     * slower, container-dependent suite once enough of the engines have followed the same
     * precedent.
     */
    @Test
    fun `the decision engines stay free of framework annotations`() {
        val engineSources = mainSources.filter {
            it.path.contains("/dormancy/") || it.path.contains("/pricing/") ||
                it.path.contains("/savings/") || it.path.contains("/money/") ||
                it.path.contains("/ai/") ||
                it.path.contains("/history/") ||
                it.path.contains("/renewal/") ||
                it.path.contains("/hygiene/")
        }
        assertThat(engineSources).describedAs("engine source scan").isNotEmpty()
        val offenders = engineSources.filter { "org.springframework" in it.readText() }
        assertThat(offenders).describedAs("Spring annotation in a pure engine").isEmpty()
    }

    /**
     * The insight package mixes the brief's pure decision code with the Spring services, loader
     * and Bedrock client around it, so its pure files are named rather than matched by package.
     * `BriefFactsBuilder` decides what the brief says (Rule 9), so its "pure" claim is enforced
     * here, not just written in its KDoc: no Spring, no ambient clock, no model SDK.
     */
    @Test
    fun `the brief's decision code in the insight package stays pure`() {
        val pure = mainSources.filter { it.path.replace('\\', '/').contains("/insight/") && it.name in PURE_INSIGHT_FILES }
        assertThat(pure.map { it.name }).describedAs("every named pure insight file was found").containsExactlyInAnyOrderElementsOf(PURE_INSIGHT_FILES)
        val offenders = pure.filter { f ->
            val text = f.readText()
            "org.springframework" in text || "com.anthropic" in text || ".now(" in text || "Clock" in text
        }
        assertThat(offenders).describedAs("framework, model SDK or ambient clock in pure insight code").isEmpty()
    }

    /** Billing's decisions (who is paid, which tier, when the next free scan is) are plain tables
     *  in their tests only while these files stay free of Spring, the Stripe SDK and the clock. */
    @Test
    fun `billing's model and entitlement rules stay pure`() {
        val pure = mainSources.filter { it.path.replace('\\', '/').contains("/billing/") && it.name in PURE_BILLING_FILES }
        assertThat(pure.map { it.name }).describedAs("every named pure billing file was found").containsExactlyInAnyOrderElementsOf(PURE_BILLING_FILES)
        val offenders = pure.filter { f ->
            val text = f.readText()
            "org.springframework" in text || "com.stripe" in text || ".now(" in text || "Clock" in text
        }
        assertThat(offenders).describedAs("framework, Stripe SDK or ambient clock in pure billing code").isEmpty()
    }

    /** Email (the agent and the contact form): SES is reached only through
     *  [com.licencereclaim.mail.MailSender], so nothing else can send email. */
    @Test
    fun `only the mail package may use the SES SDK`() {
        val offenders = mainSources.filter { f ->
            f.readText().contains("software.amazon.awssdk.services.sesv2") &&
                !f.path.replace('\\', '/').contains("/com/licencereclaim/mail/")
        }
        assertThat(offenders.map { it.path }).isEmpty()
        assertThat(mainSources.filter { it.readText().contains("software.amazon.awssdk.services.sesv2") }).isNotEmpty()
    }

    @Test
    fun `only the insight package may use the Anthropic SDK or reach Bedrock`() {
        val offenders = mainSources.filter { f ->
            val text = f.readText()
            (text.contains("com.anthropic") || text.contains("bedrock-mantle") || text.contains("amazonaws.com")) &&
                !f.path.replace('\\', '/').contains("/com/licencereclaim/insight/")
        }
        assertThat(offenders.map { it.path }).isEmpty()
    }

    /** Billing: Stripe is reached only through billing/StripeGateway (spec §8). */
    @Test
    fun `only the billing package may use the Stripe SDK`() {
        val users = mainSources.filter { it.readText().contains("import com.stripe") }
        assertThat(users).describedAs("the Stripe SDK is used somewhere").isNotEmpty()
        assertThat(users.map { it.path }.filterNot { it.replace('\\', '/').contains("/com/licencereclaim/billing/") }).isEmpty()
    }

    /**
     * The agent's decision code (what it finds, proposes, says and when) is pure for the same
     * reason as the brief's. Every listed file must exist (the guard guards itself); a file joins
     * the list in the task that creates it. The Anthropic rule above already keeps the model SDK out of `agent/`.
     */
    @Test
    fun `the agent's decision code stays pure`() {
        val pure = mainSources.filter { it.path.replace('\\', '/').contains("/agent/") && it.name in PURE_AGENT_FILES }
        assertThat(pure.map { it.name }).describedAs("every named pure agent file was found").containsExactlyInAnyOrderElementsOf(PURE_AGENT_FILES)
        val offenders = pure.filter { f ->
            val text = f.readText()
            "org.springframework" in text || "com.anthropic" in text || ".now(" in text || CLOCK_TYPE.containsMatchIn(text)
        }
        assertThat(offenders).describedAs("framework, model SDK or ambient clock in pure agent code").isEmpty()
    }

    /**
     * Spec 2026-11-20 §3, ruling 276: Ask Radar reaches stored rows only. No file of it names a Google client, a write, the
     * runner, a credential, JDBC or the model (the SDK, the briefing and brief writers, their client and properties), its service
     * calls only the read methods pinned here, and it is built from only the types pinned here (ruling 344), whatever their name.
     */
    @Test
    fun `Ask Radar reads stored rows only, through pinned read methods`() {
        val ask = mainSources.filter { it.path.replace('\\', '/').contains("/com/licencereclaim/ask/") || it.name == "AskController.kt" }
        assertThat(ask.map { it.name }).contains("AskService.kt", "AskText.kt", "AskAnswers.kt", "AskController.kt")
        val forbidden = listOf(
            "GoogleWorkspaceClient", "MonitoringClientFactory", "ScanOrchestrator", "RestClient", "google.write", "GoogleWriterFactory",
            "ActionExecutor", "ActionRunner", "ProposalDecisionService", "CredentialRepository", "JdbcClient", "Bedrock",
            "com.anthropic", "BriefingWriter", "BriefWriter", "BriefModelClient", "AiProperties", "BriefingService",
        )
        assertThat(ask.filter { f -> forbidden.any { it in f.readText() } }.map { it.name }).describedAs("a reach beyond stored rows").isEmpty()
        val service = ask.single { it.name == "AskService.kt" }.readText()
        val calls = ASK_RECEIVER_CALL.findAll(service).map { "${it.groupValues[1]}.${it.groupValues[2]}" }.toSet()
        assertThat(calls).isNotEmpty()
        assertThat(calls).describedAs("AskService calls only read methods").isSubsetOf(ASK_READS)
        val injected = com.licencereclaim.ask.AskService::class.primaryConstructor!!.parameters.map { (it.type.classifier as KClass<*>).qualifiedName }
        assertThat(injected).describedAs("AskService is built from the pinned readers only").containsExactlyInAnyOrderElementsOf(ASK_SERVICE_TYPES)
    }

    /**
     * Pure, as the agent's decision code is, and with no floating-point type: an answer's money is minor units end to end. The
     * money rule above keys on "minor", which every money answer legitimately says, so this one names the types themselves
     * (ruling 335). `StorageText` alone may divide in floating point: it formats storage, never money.
     */
    @Test
    fun `Ask Radar's answers stay pure`() {
        val pure = mainSources.filter { it.path.replace('\\', '/').contains("/com/licencereclaim/ask/") && it.name in PURE_ASK_FILES }
        assertThat(pure.map { it.name }).describedAs("every named pure ask file was found").containsExactlyInAnyOrderElementsOf(PURE_ASK_FILES)
        val offenders = pure.filter { f ->
            val text = f.readText()
            "org.springframework" in text || ".now(" in text || CLOCK_TYPE.containsMatchIn(text)
        }
        assertThat(offenders).describedAs("framework or ambient clock in pure ask code").isEmpty()
        val floating = pure.filter { it.name !in FLOAT_ALLOWED_ASK_FILES && FLOAT_TYPE.containsMatchIn(it.readText()) }
        assertThat(floating.map { it.name }).describedAs("a floating-point type in an answer's money").isEmpty()
    }

    @Test
    fun `the floating-point rule for Ask Radar matches the types, not the word minor`() {
        assertThat(FLOAT_TYPE.containsMatchIn("val x: Double = 1.0")).isTrue()
        assertThat(FLOAT_TYPE.containsMatchIn("amount.toFloat()")).isTrue()
        assertThat(FLOAT_TYPE.containsMatchIn("BigDecimal(monthlyMinor)")).isTrue()
        assertThat(FLOAT_TYPE.containsMatchIn("val monthlyMinor: Long = line.monthlyMinor ?: 0")).isFalse()
        assertThat(FLOAT_TYPE.containsMatchIn("DoubledCount")).describedAs("a name that merely contains it").isFalse()
    }

    /**
     * Settings audit spec §5, rulings 389 and 505: every gated feature is answered per tenant by `FeatureGates`, so no reader of a
     * flag is missed when a gate changes (a preview list, say). Outside it, nothing reads the suspensions flag off the agent's
     * properties or names the security-reads keys.
     */
    @Test
    fun `gated features are read only through FeatureGates`() {
        val gates = mainSources.filter { it.name == "FeatureGates.kt" }
        assertThat(gates).describedAs("FeatureGates.kt exists").hasSize(1)
        val flagRead = Regex("""\b(props|agent|agentProps|agentProperties)\.suspensionsEnabled\b""")
        assertThat(flagRead.containsMatchIn(gates.single().readText())).describedAs("the rule matches the gate's own read").isTrue()
        val offenders = mainSources.filter { it.name != "FeatureGates.kt" }.filter { f ->
            val text = f.readText()
            flagRead.containsMatchIn(text) || "security-reads." in text || "drive-sharing." in text || "alert-center." in text ||
                "mobile-devices." in text || "groups-audit." in text || "data-transfer." in text
        }
        assertThat(offenders.map { it.path }).describedAs("a gated flag read outside FeatureGates").isEmpty()
    }

    private companion object {
        /** Ruling 902: any Alert Center path but the list: one alert by id, a `:verb`, `settings` or `feedback`. */
        val ALERT_MUTATION = Regex("""v1beta1/alerts/|v1beta1/alerts:|v1beta1/settings|:(undelete|batchDelete|batchUndelete)\b|alerts/[^"]*/feedback""")
        /** Groups audit spec §2: the two Groups path prefixes (Directory groups and members, the Groups Settings API). */
        val GROUP_PATHS = listOf("/groups/v1/groups", "/admin/directory/v1/groups")

        /**
         * Ruling 677: a Drive API host, or a Drive scope (`drive`, `drive.readonly`, `drive.metadata`, `drive.metadata.readonly`, ...);
         * final review 7: the Drive Activity and Drive Labels hosts too.
         */
        val DRIVE_API = Regex("""googleapis\.com/drive\b|(drive|driveactivity|drivelabels)\.googleapis\.com|/auth/drive\b""")

        /**
         * Ruling 1017: a single device's path or an action on it, the two mutating methods by name, a wipe body, or a mobile device
         * scope that is not the read-only one.
         */
        val DEVICE_WRITE = Regex(
            """devices/mobile/|mobiledevices\.(action|delete|update|patch)|admin\.directory\.device\.mobile(?!\.readonly)|account_wipe|admin_remote_wipe""",
        )
        /** The clock type itself, not a name that merely contains it (`RoutineClock` is a pure class). */
        val CLOCK_TYPE = Regex("""\bClock\b|java\.time\.Clock""")
        val PURE_AGENT_FILES = setOf(
            "FindingProducers.kt", "ProposalRules.kt", "AgentModel.kt", "BriefingFacts.kt",
            "BriefingTemplate.kt", "BriefingValidator.kt", "BriefingWriter.kt", "RoutineClock.kt", "ActionRules.kt", "ActionModel.kt", "ScheduleRules.kt",
            "DataTransferRules.kt",
        )
        val PURE_BILLING_FILES = setOf("BillingModel.kt", "EntitlementRules.kt")
        val PURE_ASK_FILES = setOf(
            "AskModel.kt", "AskText.kt", "AskAnswers.kt", "StorageText.kt", "MoneyAnswers.kt", "EditionAddOnAnswers.kt",
            "PeopleAnswers.kt", "SecurityAnswers.kt", "AdminLogAnswers.kt",
        )
        /** The floating-point types and conversions, as words: `monthlyMinor` and `1_024.0` are not matches. */
        val FLOAT_TYPE = Regex("""\b(Double|Float|BigDecimal)\b|\.to(Double|Float|BigDecimal)\(""")
        /** `StorageText` divides megabytes by a literal for its one decimal: storage, not money (ruling 335). */
        val FLOAT_ALLOWED_ASK_FILES = setOf("StorageText.kt")
        val ASK_RECEIVER_CALL = Regex(
            """\b(jobs|results|findings|proposals|seats|savings|contexts|editionFit|aiSeats|addOnWatch|addOns|licences|leavers|hygiene|forwarding|adminLogs|entitlement|gates|securityReads|driveSharing)\.(\w+)\(""",
        )
        /** Every type `AskService` is built from (ruling 344): one more injected type, of any name, fails until it is added here. */
        val ASK_SERVICE_TYPES = listOf(
            "com.licencereclaim.agent.AgentProperties",
            "com.licencereclaim.persistence.ScanJobRepository",
            "com.licencereclaim.persistence.ScanResultRepository",
            "com.licencereclaim.persistence.FindingRepository",
            "com.licencereclaim.persistence.ProposalRepository",
            "com.licencereclaim.persistence.SeatRepository",
            "com.licencereclaim.scan.SavingsReader",
            "com.licencereclaim.agent.ProposalContexts",
            "com.licencereclaim.scan.EditionFitService",
            "com.licencereclaim.persistence.AiSeatRepository",
            "com.licencereclaim.agent.AddOnWatch",
            "com.licencereclaim.persistence.AddOnRepository",
            "com.licencereclaim.scan.DomainLicenceService",
            "com.licencereclaim.adminlog.LeaverChecklistService",
            "com.licencereclaim.persistence.HygieneRepository",
            "com.licencereclaim.persistence.ForwardingRepository",
            "com.licencereclaim.adminlog.AdminLogReader",
            "com.licencereclaim.billing.Entitlement",
            // Settings audit, ruling 510: the security-reads gate and the roles part of the stored reads, for WHO_ADMINS only.
            "com.licencereclaim.config.FeatureGates",
            "com.licencereclaim.persistence.SecurityReadRepository",
            // Drive sharing spec §6.5: the Drive gate and Security's own Drive rows, for DRIVE_SHARED_OUTSIDE only.
            "com.licencereclaim.persistence.DriveSharingRepository",
            "java.time.Clock",
        )
        /** Every repository and reader method `AskService` may call: reads, each one (spec §3). */
        val ASK_READS = setOf(
            "jobs.previousFinished",
            "results.seatRows", "results.seatRowCount", "results.savingsLines", "results.skuNames", "results.licenceFirstSeen", "results.neverUsedSeatSkus", "results.usageEvidenceComplete",
            "findings.open", "findings.createdByScan",
            "proposals.open",
            "seats.emails", "seats.creationTimes",
            "savings.read",
            "contexts.ignoredSeats", "contexts.ignoredKinds",
            "editionFit.assess",
            "aiSeats.scan", "aiSeats.seats",
            "addOnWatch.read",
            "addOns.scan",
            "licences.unassigned",
            "leavers.leaverFindings", "leavers.forScan",
            "hygiene.scan", "hygiene.seats",
            "forwarding.scan", "forwarding.rows",
            "adminLogs.scan", "adminLogs.briefing", "adminLogs.newOn", "adminLogs.view",
            "entitlement.isPaid",
            "gates.securityReads", "securityReads.roles",
            "gates.driveSharing", "driveSharing.scan", "driveSharing.owners",
        )
        val PURE_INSIGHT_FILES = setOf(
            "AtRiskProjector.kt", "BriefFactsBuilder.kt", "BriefModel.kt", "BriefPrompt.kt",
            "BriefValidator.kt", "SeatExplainer.kt", "TemplateBriefWriter.kt", "TextChecks.kt",
        )
    }
}
