package e2e

import com.licencereclaim.LicenceReclaimApplication
import com.licencereclaim.dns.DnsJavaResolver
import com.licencereclaim.dns.MailDnsResolver
import com.licencereclaim.scan.MailDnsStage
import org.springframework.aop.framework.Advised
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.web.client.ClientHttpRequestFactories
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.io.ClassPathResource
import org.testcontainers.containers.PostgreSQLContainer
import java.io.File
import java.net.InetAddress
import java.net.spi.InetAddressResolverProvider
import java.security.SecureRandom
import java.util.Base64
import java.util.ServiceLoader
import kotlin.system.exitProcess

private const val CLIENT_ID = "e2e-client-id"
private const val CLIENT_SECRET = "e2e-client-secret"

/**
 * The real app on localhost with only Google stood in for. See docs/E2E.md. It lives in its own source set, `src/e2e`, so the
 * production jar cannot contain it, and so it does not share the test classpath, whose `static/index.html` would shadow the real
 * bundle and whose `@Configuration` classes would be scanned in. This package is outside `com.licencereclaim` for the same reason:
 * the app's component scan never finds it unless this `main` hands it over.
 */
fun main() {
    val port = System.getenv("E2E_PORT")?.toInt() ?: 8080
    val stubPort = System.getenv("E2E_STUB_PORT")?.toInt() ?: 8089
    val baseUrl = "http://localhost:$port"
    val stubUrl = "http://127.0.0.1:$stubPort"
    val securityReads = securityReadsFlag()
    val driveSharing = driveSharingFlag()
    val tokenLog = tokenLogFlag()
    val alertCenter = alertCenterFlag()
    val mobileDevices = mobileDevicesFlag()
    val adminLogPoll = adminLogPollFlag()
    val groupsAudit = groupsAuditFlag()
    val dataTransfer = dataTransferFlag()

    requireRealBundle()
    requireGuardIsTheJvmResolver()
    requireOutboundGuard()

    val postgres = PostgreSQLContainer<Nothing>("postgres:16-alpine").apply { start() }
    val clock = MutableClock()
    val stub = GoogleStub(stubPort, clock, CLIENT_ID, CLIENT_SECRET).apply { start() }
    val mail = CapturingMailSender()
    val dns = FixtureDnsResolver(stub::dnsFixture)

    // Command-line arguments: they outrank the environment, so a production secret in this shell cannot reach the harness.
    val properties = listOf(
        "server.address=127.0.0.1",
        "server.port=$port",
        // Deviation from production, the only one a browser forces: a `__Host-`, `Secure` cookie is refused on plain http.
        "server.servlet.session.cookie.name=E2E-SESSION",
        "server.servlet.session.cookie.secure=false",
        "spring.datasource.url=${postgres.jdbcUrl}",
        "spring.datasource.username=${postgres.username}",
        "spring.datasource.password=${postgres.password}",
        "licencereclaim.token-key=${randomKey()}",
        "licencereclaim.oauth.client-id=$CLIENT_ID",
        "licencereclaim.oauth.client-secret=$CLIENT_SECRET",
        "licencereclaim.oauth.redirect-uri=$baseUrl/oauth2/callback",
        // As production since 2026-10-31, suspensions off since 2026-11-03.
        "agent.enabled=true",
        "agent.actions-enabled=true",
        "agent.suspensions-enabled=false",
        // Settings audit (spec 2026-11-20 §6.2): the reads are on here unless E2E_SECURITY_READS=false (the flag-off walk,
        // docs/E2E.md); the incremental grant goes to the consent stand-in.
        "licencereclaim.security-reads.enabled=$securityReads",
        "licencereclaim.oauth.authorization-endpoint=$baseUrl/__e2e/consent",
        // Drive sharing (spec 2026-11-21 §9): on here unless E2E_DRIVE_SHARING=false (the flag-off walk, docs/E2E.md step 15).
        // Off in production until the owner's live checks pass.
        "licencereclaim.drive-sharing.enabled=$driveSharing",
        // Token log (spec 2026-11-21 token log §7): on here unless E2E_TOKEN_LOG=false (the flag-off walk, docs/E2E.md step 16).
        // Off in production until the owner's live checks pass.
        "licencereclaim.token-log.enabled=$tokenLog",
        // Google's alerts (spec 2026-11-21 alert center §8): on here unless E2E_ALERT_CENTER=false (the flag-off walk, docs/E2E.md
        // step 18); the grant of apps.alerts goes to the consent stand-in. Off in production until the owner's live checks.
        "licencereclaim.alert-center.enabled=$alertCenter",
        // Phones and tablets (mobile devices spec 2026-11-21 §8): on here unless E2E_MOBILE_DEVICES=false (the flag-off walk, docs/E2E.md
        // step 20). Off in production until Google verifies the scope and the owner's live checks pass.
        "licencereclaim.mobile-devices.enabled=$mobileDevices",
        // The daily admin-log read (spec 2026-11-21 admin-log poll): on here unless E2E_ADMIN_LOG_POLL=false (the flag-off walk,
        // docs/E2E.md step 17). Off in production until the owner's live checks. Its sweep waits a day: the walk runs it by hand.
        "licencereclaim.admin-log-poll.enabled=$adminLogPoll",
        // Groups audit (spec 2026-11-21 groups audit §7): on here unless E2E_GROUPS_AUDIT=false (the flag-off walk, docs/E2E.md
        // step 19). Off in production until the owner's live checks and Google's review; the grant goes to the consent stand-in.
        "licencereclaim.groups-audit.enabled=$groupsAudit",
        "licencereclaim.admin-log-poll.sweep-interval-ms=86400000",
        // Data transfers (spec 2026-11-21 data transfer §9): on here unless E2E_DATA_TRANSFER=false (the flag-off walk, docs/E2E.md
        // step 21). Off in production until the owner's live checks. Its poll waits a day: the walk runs it by hand.
        "licencereclaim.data-transfer.enabled=$dataTransfer",
        "agent.transfer-poll-interval-ms=86400000",
        "agent.name=Radar",
        "agent.from=radar@${StubDomain.DOMAIN}",
        // AgentProperties insists on https; links in captured mail are served with http by /__e2e/mail/{n}.html.
        "agent.app-base-url=https://localhost:$port",
        "agent.link-key=${randomKey()}",
        // Billing on and charging, with the domain complimentary: the entitlement rules are the real ones. Nothing here reaches Stripe.
        "billing.enabled=true",
        "billing.charges-from=2026-01-01",
        "billing.comp-customer-ids=${StubDomain.CUSTOMER_ID}",
        "billing.preview-customer-ids=",
        "billing.stripe-secret-key=sk_e2e_not_a_key",
        "billing.stripe-webhook-secret=whsec_e2e_not_a_secret",
        "billing.app-base-url=$baseUrl",
        "billing.stripe-api-base=http://127.0.0.1:1",
        "ai.enabled=false",
        "contact.enabled=false",
        "analytics.ga4.measurement-id=",
        "analytics.ga4.api-secret=",
        // A second scan has to be reachable without waiting 10 minutes. The 30-minute reuse window stays: send {"force":true}.
        "scan.force-cooldown=PT0S",
        "e2e.stub-url=$stubUrl",
    ).map { "--$it" }.toTypedArray()

    val context = SpringApplicationBuilder(E2eConfig::class.java, LicenceReclaimApplication::class.java)
        .initializers(ApplicationContextInitializer<ConfigurableApplicationContext> { ctx ->
            // Singletons, so they exist before any condition is evaluated: MailConfig's @ConditionalOnMissingBean steps aside.
            ctx.beanFactory.registerSingleton("e2eClock", clock)
            ctx.beanFactory.registerSingleton("e2eMail", mail)
            // The same for DNS: MailDnsResolverConfig's @ConditionalOnMissingBean sees this one, so no DnsJavaResolver is created (ruling 488).
            ctx.beanFactory.registerSingleton("e2eDns", dns)
            ctx.beanFactory.registerSingleton("e2eGoogleStub", stub)
        })
        .run(*properties)

    try {
        requireFixtureDns(context, dns)
    } catch (e: IllegalStateException) {
        System.err.println("[e2e] REFUSING TO RUN: ${e.message}")
        context.close()
        stub.stop()
        postgres.stop()
        exitProcess(1)
    }

    Runtime.getRuntime().addShutdownHook(Thread {
        stub.stop()
        postgres.stop()
    })
    writePid()
    printBanner(baseUrl, stubUrl, securityReads, driveSharing, tokenLog, adminLogPoll, alertCenter, mobileDevices, groupsAudit, dataTransfer)
    check(context.isRunning) { "the application did not start" }
}

/** A harness serving no page, or a placeholder, would prove nothing about the page. `-PskipFrontend` has no place here. */
private fun requireRealBundle() {
    val index = ClassPathResource("static/index.html")
    check(index.exists()) { "no static/index.html on the classpath: run through `./gradlew e2eServer` or scripts/e2e-server.sh, which build the frontend" }
    val html = index.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    check(Regex("/assets/[^\"']+\\.js").containsMatchIn(html)) { "static/index.html has no built /assets/*.js: it is not the production bundle" }
}

/**
 * Spec 2026-11-20 §3.1: dnsjava ships its own `InetAddressResolverProvider` (`org.xbill.DNS.spi.DnsjavaInetAddressResolverProvider`)
 * in the same service file the guard uses, and the JDK takes the first one `ServiceLoader` finds. Today the harness's own
 * resources come first on the classpath, and dnsjava's provider hands back the JDK's resolver unless `org.dnsjava.spi.enable`
 * is set; either changing would put a resolver that is not the guard in charge of every lookup. Both are asserted, then the
 * guard's refusal is ([requireOutboundGuard]).
 */
private fun requireGuardIsTheJvmResolver() {
    check(System.getProperty("org.dnsjava.spi.enable") == null) { "org.dnsjava.spi.enable is set: dnsjava would resolve names for the whole JVM, past the guard" }
    val first = ServiceLoader.load(InetAddressResolverProvider::class.java).findFirst().orElse(null)
    check(first is LocalhostOnlyResolverProvider) {
        "the JVM's resolver provider is ${first?.javaClass?.name ?: "the JDK's built-in one"}, not LocalhostOnlyResolverProvider: refusing to start"
    }
}

/**
 * Spec 2026-11-20 §3.1: `DnsJavaResolver` sends UDP straight to the system resolver's address, which no JVM resolver sees. So
 * the only `MailDnsResolver` in the context must be the fixture's, and the one `MailDnsStage` actually holds must be it too.
 */
private fun requireFixtureDns(context: ConfigurableApplicationContext, fixture: FixtureDnsResolver) {
    val resolvers = context.getBeansOfType(MailDnsResolver::class.java).values
    check(resolvers.none { it is DnsJavaResolver }) { "DnsJavaResolver is a bean: it would query real DNS from this machine" }
    check(resolvers.size == 1 && resolvers.single() === fixture) { "the MailDnsResolver beans are ${resolvers.map { it.javaClass.name }}, not the fixture's alone" }
    val bean = context.getBean(MailDnsStage::class.java)
    val stage = (bean as? Advised)?.targetSource?.target ?: bean
    val held = MailDnsStage::class.java.getDeclaredField("resolver").apply { isAccessible = true }.get(stage)
    check(held === fixture) { "MailDnsStage holds ${held?.javaClass?.name}, not FixtureDnsResolver" }
}

/** The guard is a service file on the classpath: if it ever stopped loading, nothing else would say so. `.invalid` is reserved, so this asks nobody. */
private fun requireOutboundGuard() {
    val probe = "e2e-guard-check.invalid"
    runCatching { InetAddress.getByName(probe) }
    check(OutboundGuard.violations.removeIf { probe in it }) { "the outbound guard is not installed: refusing to start" }
}

private fun randomKey(): String = Base64.getEncoder().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

private fun writePid() {
    File("build/e2e").mkdirs()
    File("build/e2e/server.pid").writeText(ProcessHandle.current().pid().toString())
}

/** `E2E_SECURITY_READS`: unset or `true` turns the settings audit on, `false` off; anything else refuses to start. */
private fun securityReadsFlag(): Boolean = when (val raw = System.getenv("E2E_SECURITY_READS")?.trim()?.lowercase()) {
    null, "", "true" -> true
    "false" -> false
    else -> error("E2E_SECURITY_READS must be true or false, not '$raw'")
}

/** `E2E_ADMIN_LOG_POLL`: unset or `true` turns the daily admin-log read on, `false` off; anything else refuses to start. */
private fun adminLogPollFlag(): Boolean = when (val raw = System.getenv("E2E_ADMIN_LOG_POLL")?.trim()?.lowercase()) {
    null, "", "true" -> true
    "false" -> false
    else -> error("E2E_ADMIN_LOG_POLL must be true or false, not '$raw'")
}

/** `E2E_DRIVE_SHARING`: unset or `true` turns the Drive sharing read on, `false` off; anything else refuses to start. */
private fun driveSharingFlag(): Boolean = when (val raw = System.getenv("E2E_DRIVE_SHARING")?.trim()?.lowercase()) {
    null, "", "true" -> true
    "false" -> false
    else -> error("E2E_DRIVE_SHARING must be true or false, not '$raw'")
}

/** `E2E_GROUPS_AUDIT`: unset or `true` turns the groups audit on, `false` off; anything else refuses to start. */
private fun groupsAuditFlag(): Boolean = when (val raw = System.getenv("E2E_GROUPS_AUDIT")?.trim()?.lowercase()) {
    null, "", "true" -> true
    "false" -> false
    else -> error("E2E_GROUPS_AUDIT must be true or false, not '$raw'")
}

/** `E2E_DATA_TRANSFER`: unset or `true` turns data transfers on, `false` off; anything else refuses to start. */
private fun dataTransferFlag(): Boolean = when (val raw = System.getenv("E2E_DATA_TRANSFER")?.trim()?.lowercase()) {
    null, "", "true" -> true
    "false" -> false
    else -> error("E2E_DATA_TRANSFER must be true or false, not '$raw'")
}

/** `E2E_TOKEN_LOG`: unset or `true` turns the token log read on, `false` off; anything else refuses to start. */
private fun tokenLogFlag(): Boolean = when (val raw = System.getenv("E2E_TOKEN_LOG")?.trim()?.lowercase()) {
    null, "", "true" -> true
    "false" -> false
    else -> error("E2E_TOKEN_LOG must be true or false, not '$raw'")
}

/** `E2E_ALERT_CENTER`: unset or `true` turns Google's alerts on, `false` off; anything else refuses to start. */
private fun alertCenterFlag(): Boolean = when (val raw = System.getenv("E2E_ALERT_CENTER")?.trim()?.lowercase()) {
    null, "", "true" -> true
    "false" -> false
    else -> error("E2E_ALERT_CENTER must be true or false, not '$raw'")
}

/** `E2E_MOBILE_DEVICES`: unset or `true` turns the mobile device read on, `false` off; anything else refuses to start. */
private fun mobileDevicesFlag(): Boolean = when (val raw = System.getenv("E2E_MOBILE_DEVICES")?.trim()?.lowercase()) {
    null, "", "true" -> true
    "false" -> false
    else -> error("E2E_MOBILE_DEVICES must be true or false, not '$raw'")
}

private fun printBanner(
    baseUrl: String,
    stubUrl: String,
    securityReads: Boolean,
    driveSharing: Boolean,
    tokenLog: Boolean,
    adminLogPoll: Boolean,
    alertCenter: Boolean,
    mobileDevices: Boolean,
    groupsAudit: Boolean,
    dataTransfer: Boolean,
) {
    println(
        """

        ============================== WorkspaceRadar E2E harness ==============================
          Sign in:       $baseUrl/__e2e/login          (then the app, as admin@${StubDomain.DOMAIN})
          App:           $baseUrl/
          Status:        $baseUrl/__e2e/status
          Mail capture:  $baseUrl/__e2e/mail
          Routines:      curl -X POST $baseUrl/__e2e/routines/run
          Clock:         curl -X POST '$baseUrl/__e2e/clock?date=2027-01-15'
          Stub log:      $stubUrl/__stub/log
          Stub fixture:  $stubUrl/__stub/fixture
          Second scan:   curl -X POST $stubUrl/__stub/scenario/next
          Mail DNS:      FixtureDnsResolver (no real DNS); curl -X POST $stubUrl/__stub/scenario/dns-clean
          Security reads: ${if (securityReads) "on" else "off (E2E_SECURITY_READS=false)"}
          Drive sharing: ${if (driveSharing) "on" else "off (E2E_DRIVE_SHARING=false)"}
          Token log:     ${if (tokenLog) "on" else "off (E2E_TOKEN_LOG=false)"}
          Google's alerts: ${if (alertCenter) "on (grant apps.alerts from Security first)" else "off (E2E_ALERT_CENTER=false)"}
          Mobile devices: ${if (mobileDevices) "on" else "off (E2E_MOBILE_DEVICES=false)"}
          Groups audit:  ${if (groupsAudit) "on (grant it on Security, Groups)" else "off (E2E_GROUPS_AUDIT=false)"}
          Daily admin-log read: ${if (adminLogPoll) "on (run it: curl -X POST $baseUrl/__e2e/admin-log-poll/run)" else "off (E2E_ADMIN_LOG_POLL=false)"}
          Data transfers: ${if (dataTransfer) "on (poll it: curl -X POST $baseUrl/__e2e/transfers/run)" else "off (E2E_DATA_TRANSFER=false)"}
          HTTP client:   ${ClientHttpRequestFactories.get(ClientHttpRequestFactorySettings.DEFAULTS).javaClass.name}
          Stop:          Ctrl-C, or scripts/e2e-server.sh stop
        ========================================================================================
        """.trimIndent(),
    )
}
