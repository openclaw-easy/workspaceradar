plugins {
    kotlin("jvm") version "2.0.21"
    kotlin("plugin.spring") version "2.0.21"
    id("org.springframework.boot") version "3.3.5"
    id("io.spring.dependency-management") version "1.1.6"
    jacoco
}

group = "com.licencereclaim"
version = "0.1.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }

repositories { mavenCentral() }

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("com.google.auth:google-auth-library-oauth2-http:1.30.1")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.assertj:assertj-core:3.26.3")
    testImplementation("org.testcontainers:postgresql:1.20.4")
    testImplementation("org.testcontainers:junit-jupiter:1.20.4")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // Kotlin-friendly wrapper over the Mockito that spring-boot-starter-test already brings
    // in transitively -- Mockito's own any()/eq() return null under the hood, which trips
    // Kotlin's non-null parameter checks. Used once, in DormancyStageAtomicityTest, to force
    // a failure at a specific point in DormancyStage's save sequence -- there is no other way
    // to reach that scenario deterministically from the outside.
    testImplementation("org.mockito.kotlin:mockito-kotlin:5.4.0")
}

kotlin { compilerOptions { freeCompilerArgs.add("-Xjsr305=strict") } }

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
