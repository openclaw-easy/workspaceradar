plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("plugin.spring") version "2.4.20"
    id("org.springframework.boot") version "3.3.5"
    id("io.spring.dependency-management") version "1.1.7"
    jacoco
}

group = "com.licencereclaim"
version = "0.1.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }

repositories { mavenCentral() }

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    // Health only (application.yml exposes nothing else): the load balancer's health check.
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    // Sessions in Postgres (V26), so a deploy signs nobody out. Version from the Boot BOM.
    implementation("org.springframework.session:spring-session-jdbc")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("com.google.auth:google-auth-library-oauth2-http:1.54.0")
    // AI insights (docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md §3.1): Anthropic's
    // Java SDK with its Bedrock backend. Only insight/ may use it (ArchitectureTest).
    implementation("com.anthropic:anthropic-java:2.68.0")
    implementation("com.anthropic:anthropic-java-bedrock:2.68.0")
    // Savings report (docs/superpowers/specs/2026-09-28-savings-report-pdf-design.md): XHTML to
    // PDF on Apache PDFBox 3. LGPL, used unmodified as a library. Tests read the PDF's text back
    // with the PDFBox it brings in.
    implementation("io.github.openhtmltopdf:openhtmltopdf-pdfbox:1.1.87")
    // Change digest email (docs/superpowers/specs/2026-09-28-change-digest-email-design.md): SES v2
    // in eu-west-1, on the AWS SDK version the Bedrock client already brings in. Only the digest
    // package may use it (ArchitectureTest).
    //
    // Its default HTTP clients are excluded on purpose. `apache5-client` puts Apache HttpClient 5
    // on the classpath, and Spring's RestClient then silently switches to it for every Google
    // call -- different retries, 404 handling and DEBUG wire logging (the log-leak guards in
    // GoogleOAuthServiceTest caught it). SES gets the SDK's JDK-based client instead.
    implementation(platform("software.amazon.awssdk:bom:2.55.11"))
    implementation("software.amazon.awssdk:sesv2") {
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
        exclude(group = "software.amazon.awssdk", module = "apache-client")
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:url-connection-client")
    // Legal pages (/privacy, /terms, /support, /dpa): docs/legal/*.md rendered to HTML at startup.
    // Raw HTML in the markdown is escaped and link URLs are sanitised (LegalPages).
    implementation("org.commonmark:commonmark:0.30.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.30.0")
    // Billing (docs/superpowers/specs/2026-10-10-billing-design.md §4): Stripe's official Java SDK.
    // Only the billing package may use it (ArchitectureTest), and only behind StripeGateway.
    implementation("com.stripe:stripe-java:34.0.0")
    // Mail DNS (docs/superpowers/specs/2026-11-20-hygiene-extras-design.md §3.1, ruling 414): separates NXDOMAIN, NODATA and
    // SERVFAIL, retries a truncated answer over TCP, takes a per-query timeout. 3.6.5 (2026-05-23) is the newest 3.6.x; 3.7.x is
    // under four weeks old. Only dns/DnsJavaResolver may import it (ArchitectureTest). Its JVM-wide resolver provider stays off
    // unless `org.dnsjava.spi.enable` is set, which nothing sets.
    implementation("dnsjava:dnsjava:3.6.5")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.assertj:assertj-core:3.27.7")
    testImplementation("org.testcontainers:postgresql:1.21.4")
    testImplementation("org.testcontainers:junit-jupiter:1.21.4")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    // Kotlin-friendly wrapper over the Mockito that spring-boot-starter-test already brings
    // in transitively -- Mockito's own any()/eq() return null under the hood, which trips
    // Kotlin's non-null parameter checks. Used once, in DormancyStageAtomicityTest, to force
    // a failure at a specific point in DormancyStage's save sequence -- there is no other way
    // to reach that scenario deterministically from the outside.
    testImplementation("org.mockito.kotlin:mockito-kotlin:5.4.0")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
        // Kotlin 2.2+ also puts an annotation on a constructor `val` onto its backing field, so
        // Spring would inject every `@Value` property twice (once more, by field). Keep Kotlin
        // 2.0's rule: the annotation stays on the constructor parameter only.
        freeCompilerArgs.add("-Xannotation-default-target=first-only")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
}

// The one legitimate exclusion in this build: `main()`, the Spring Boot entry point. It is a
// single call to `runApplication<LicenceReclaimApplication>(*args)` with no branch, no
// invariant, and nothing to assert against -- an integration test that boots the whole context
// just to mark this line green would be padding, not coverage. Everything `main` wires
// (`@EnableScheduling`, the bean graph) is already exercised by every `PostgresTestBase` test,
// which boots the real Spring context; only the literal JVM entry point itself is excluded.
val jacocoExcludes = listOf("com/licencereclaim/LicenceReclaimApplicationKt.class")

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
    classDirectories.setFrom(
        classDirectories.files.map { fileTree(it) { exclude(jacocoExcludes) } },
    )
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.jacocoTestReport)
    classDirectories.setFrom(
        classDirectories.files.map { fileTree(it) { exclude(jacocoExcludes) } },
    )
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = "0.80".toBigDecimal()
            }
        }
    }
}

tasks.check { dependsOn(tasks.jacocoTestCoverageVerification) }

// ---------------------------------------------------------------------------------------
// Frontend bundle -> the Spring Boot jar (README known gap 3, closed).
//
// Until now `npm run build` produced `frontend/dist` and nothing ever copied it anywhere the
// backend serves, so the product had no single runnable artifact: `bootRun` served the API and
// the UI only existed behind Vite's dev server. This wires `frontend/dist` into the jar's
// `static/` directory, which Spring Boot serves at `/` with no controller and no new
// dependency.
//
// Deliberately attached to `bootJar`/`bootRun` ONLY, never to `processResources` or `check`.
// Wiring it into `processResources` would make `./gradlew test` -- and therefore CI, and every
// backend-only edit -- depend on Node being installed and on a full npm build running first.
// The release artifact needs the UI; the test run does not.
//
// `-PskipFrontend` opts out for a backend-only jar (e.g. a machine with no Node).
// ---------------------------------------------------------------------------------------
val frontendDir = rootProject.layout.projectDirectory.dir("../frontend")
val skipFrontend = providers.gradleProperty("skipFrontend").isPresent

val npmCommand = if (System.getProperty("os.name").lowercase().contains("windows")) "npm.cmd" else "npm"

val buildFrontend by tasks.registering(Exec::class) {
    group = "build"
    description = "Runs the frontend production build (npm ci && npm run build)."
    workingDir = frontendDir.asFile
    commandLine(npmCommand, "run", "build")
    // Inputs/outputs so Gradle can skip this entirely when nothing changed. node_modules is
    // excluded from the input set: it is an install artifact, not source, and including it
    // would make every `npm install` invalidate the build.
    inputs.files(frontendDir.file("package.json"), frontendDir.file("package-lock.json"))
    inputs.dir(frontendDir.dir("src"))
    inputs.file(frontendDir.file("index.html"))
    inputs.file(frontendDir.file("vite.config.ts"))
    outputs.dir(frontendDir.dir("dist"))
    onlyIf { !skipFrontend }
    doFirst {
        if (!frontendDir.dir("node_modules").asFile.exists()) {
            exec { workingDir = frontendDir.asFile; commandLine(npmCommand, "ci") }
        }
    }
}

val copyFrontend by tasks.registering(Copy::class) {
    group = "build"
    description = "Copies the built frontend into the jar's static/ directory."
    dependsOn(buildFrontend)
    from(frontendDir.dir("dist"))
    into(layout.buildDirectory.dir("frontend-static/static"))
    onlyIf { !skipFrontend }
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    if (!skipFrontend) {
        dependsOn(copyFrontend)
        from(layout.buildDirectory.dir("frontend-static")) { into("BOOT-INF/classes") }
    }
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    // Local defaults (DB on the compose port, localhost redirect) live in the dev profile only;
    // application.yml has none, so a deployed jar fails fast when one is missing (audit B17).
    if (System.getenv("SPRING_PROFILES_ACTIVE") == null) systemProperty("spring.profiles.active", "dev")
    if (!skipFrontend) {
        dependsOn(copyFrontend)
        classpath += files(layout.buildDirectory.dir("frontend-static"))
    }
}

// ---------------------------------------------------------------------------------------
// The legal pages are written once, in docs/legal/, and served from the jar (LegalPages). The
// Dockerfile copies docs/legal next to backend/ for the same reason. README.md there is notes
// for the operator, not a page.
// ---------------------------------------------------------------------------------------
tasks.named<ProcessResources>("processResources") {
    from(rootProject.layout.projectDirectory.dir("../docs/legal")) {
        include("*.md", "operator.properties")
        exclude("README.md")
        into("legal")
    }
}

// ---------------------------------------------------------------------------------------
// The local end-to-end harness (docs/E2E.md): the real app and the real frontend bundle on
// localhost, with only Google stood in for by a stub. Its own source set, not src/test, for
// three reasons: bootJar packages `main` only, so the jar cannot contain it; the test
// classpath's static/index.html would shadow the real bundle; and the test classpath's
// @Configuration classes would be scanned into the app.
//
// `check` compiles it, so a change in main that breaks the harness fails where it is made.
// ---------------------------------------------------------------------------------------
val e2e: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations.named("e2eImplementation") { extendsFrom(configurations.implementation.get()) }
configurations.named("e2eRuntimeOnly") { extendsFrom(configurations.runtimeOnly.get()) }

dependencies {
    "e2eImplementation"("org.testcontainers:postgresql:1.21.4")
}

tasks.check { dependsOn(e2e.classesTaskName) }

val e2eLauncher = javaToolchains.launcherFor(java.toolchain)
val e2eClasspath = e2e.runtimeClasspath + files(layout.buildDirectory.dir("frontend-static"))

val e2eServer by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Runs the real app on localhost with Google stubbed (docs/E2E.md). Blocks until stopped."
    dependsOn(copyFrontend, e2e.classesTaskName)
    javaLauncher = e2eLauncher
    classpath = e2eClasspath
    mainClass = "e2e.E2eServerKt"
    workingDir = projectDir
    // A signal is how it stops; that is not a failed build.
    isIgnoreExitValue = true
}

// For scripts/e2e-server.sh start: everything built, and the java command written down, so the server can
// run detached from Gradle and a `./gradlew test` beside it blocks on nothing.
val e2ePrepare by tasks.registering {
    group = "verification"
    description = "Builds the harness and writes build/e2e/launch.txt, for scripts/e2e-server.sh."
    dependsOn(copyFrontend, e2e.classesTaskName)
    val launchFile = layout.buildDirectory.file("e2e/launch.txt")
    outputs.file(launchFile)
    outputs.upToDateWhen { false }
    doLast {
        launchFile.get().asFile.apply {
            parentFile.mkdirs()
            writeText(e2eLauncher.get().executablePath.asFile.path + "\n" + e2eClasspath.asPath + "\n")
        }
    }
}
