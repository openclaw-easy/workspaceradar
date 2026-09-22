# Batch 2 — Persistence, Pipeline, OAuth and API Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn Batch 1's pure engines into a running service that OAuths a real Google Workspace domain, scans it, persists every verdict with the evidence behind it, and serves the savings figure over JSON.

**Architecture:** A `RecordingGoogleWorkspaceClient` decorator wraps the real HTTP client so every Google request and response lands in `scan_evidence` without the calculator knowing. A two-stage scan job writes the roster first (so a real number is queryable within seconds) and fills in dormancy after. Repositories scope every query by `tenant_id`. The REST layer is thin — it reads what the pipeline wrote.

**Tech Stack:** Kotlin 2.0.21, Spring Boot 3.3.5, JDK 21, PostgreSQL + Flyway, Spring `JdbcClient`, `RestClient` + Jackson for Google, `google-auth-library-oauth2-http` for token refresh, Testcontainers, JUnit 5, AssertJ

**Spec:** [`docs/superpowers/specs/2026-09-21-licence-reclamation-design.md`](../specs/2026-09-21-licence-reclamation-design.md) — **read the 2026-09-22 amendments in §6 and §14 before Task 9.**

**Batch position:** Batch 2 of 3. Batch 1 (merged) supplies `Money`, the dormancy/pricing/savings engines, `GoogleWorkspaceClient`, `ActivitySignalMapper`, `SnapshotDateResolver` and `ReclamationCalculator`, all with 71 passing tests. Batch 3 is the React frontend against this batch's API.

## Global Constraints

Copied verbatim from the spec and from Batch 1's established interfaces. Every task's requirements implicitly include this section.

- **Money is integer minor units with an explicit currency. No floating point anywhere in the money path** — no `Double`, `Float` or `BigDecimal` in any money type, signature, column or JSON field. Money columns are `bigint` with a `char(3)` currency beside them.
- **Absence of data is `UNKNOWN`, never `DORMANT`.** Nothing in this batch may weaken that.
- **No savings type may expose an unqualified total** — including REST DTOs. A `Money`-typed field other than `realisableNow` / `realisableAtRenewal` is a spec violation. Batch 1's type-based reflection guard must be carried forward to the DTO.
- **Price per resolved SKU**, resolution admin override → list price → `UNPRICED` (null, never zero). No currency conversion.
- **Every figure carries a provenance tag** — `ADMIN_DECLARED` / `LIST_PRICE_ESTIMATE` / `UNPRICED`.
- **The usage snapshot date is never today.** `SnapshotDateResolver` owns this; do not bypass it.
- **We read; we do not delete.** No endpoint, no service method and no Google call may mutate a Google resource. No destructive endpoint of any kind exists in V1.
- **No restricted (content) OAuth scope.** Exactly these four: `https://www.googleapis.com/auth/admin.directory.user.readonly`, `https://www.googleapis.com/auth/admin.reports.usage.readonly`, `https://www.googleapis.com/auth/apps.licensing`, plus `openid email profile`.
- **Refresh tokens are encrypted at rest** (AES-GCM, key from environment, never in the repo or a log line).
- **Every repository query is scoped by `tenant_id` in the repository layer**, not in a controller.
- **Seat identity is stable across scans** (spec §6 amendment): `seat` has no `scan_job_id`; its id is `ReclamationCalculator.seatIdFor(googleUserId)`; per-scan truth lives in `seat_licence`, `seat_activity`, `dormancy_verdict`, `savings_line`, each keyed by `(scan_job_id, seat_id)`.
- Package root `com.licencereclaim`. Kotlin source `backend/src/main/kotlin`, tests `backend/src/test/kotlin`.
- **Valid user-usage application types are Accounts, Chat, Classroom, Drive/Docs, Gmail, Google+ only.** `calendar:` and `meet:` belong to the *customer* usage report and will be rejected — never add them to `DEFAULT_SIGNALS`.

## Review Focus

Five failure modes the spec implies that no task's happy path exercises. Each has a test pinned to the task that owns the code.

1. **A second scan of the same tenant.** Seat ids are deterministic, so the second scan must upsert seats rather than violate the primary key — the exact collision the spec amendment exists to prevent. *(Task 11)*
2. **A refresh token in a log line or an error message.** A token that reaches stdout is a credential leak that no test will notice unless one looks for it. *(Task 10)*
3. **Tenant A requesting tenant B's scan.** Must return 404, not another tenant's euro figure. *(Tasks 11 and 17)*
4. **Google returning 429 or 5xx mid-scan.** Must back off and retry, and a sample date that ultimately fails must degrade confidence — never silently become dormancy. *(Task 13)*
5. **A `sku_price` query returning rows in arbitrary order.** Without a deterministic `ORDER BY`, the headline figure varies between runs and Rule 9 traceability dies. *(Task 11)*

---

## File Structure

```
backend/src/main/kotlin/com/licencereclaim/
  config/
    DataSourceConfig.kt           Flyway + JdbcClient wiring
    AsyncConfig.kt                the scan executor
  persistence/
    TenantRepository.kt           tenant row + plan type + currency
    CredentialRepository.kt       encrypted refresh tokens
    ScanJobRepository.kt          job lifecycle and status
    SeatRepository.kt             upsert by (tenant_id, google_user_id)
    ScanResultRepository.kt       seat_licence, seat_activity, dormancy_verdict, savings_line
    SkuPriceRepository.kt         list prices + tenant overrides, deterministically ordered
    EvidenceRepository.kt         scan_evidence write + prune
  auth/
    TokenCipher.kt                AES-GCM encrypt/decrypt
    GoogleOAuthService.kt         authorization-code exchange + silent refresh
    OAuthController.kt            /oauth2/authorize, /oauth2/callback
    TenantProvisioner.kt          first-consent tenant creation
  google/
    HttpGoogleWorkspaceClient.kt  Directory + Licensing + Reports over RestClient
    RecordingGoogleWorkspaceClient.kt   decorator writing scan_evidence
    GoogleRetry.kt                backoff with jitter
  scan/
    ScanOrchestrator.kt           job creation, stage sequencing, status transitions
    RosterStage.kt                stage 1
    DormancyStage.kt              stage 2
  api/
    ScanController.kt  SavingsController.kt  SeatController.kt
    ExportController.kt  TenantSettingsController.kt  SessionController.kt
    dto/ScanDto.kt  SavingsDto.kt  SeatDto.kt  EvidenceDto.kt
  src/main/resources/db/migration/V1__init.sql
```

Each repository owns one table group and takes `tenant_id` as its first argument, so tenant scoping is a property of the type rather than a habit of the caller.

---

## Task 9: Schema and Testcontainers harness

**Files:**
- Create: `backend/src/main/resources/db/migration/V1__init.sql`
- Modify: `backend/build.gradle.kts`
- Create: `backend/src/main/kotlin/com/licencereclaim/config/DataSourceConfig.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/PostgresTestBase.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/persistence/MigrationTest.kt`

**Interfaces:**
- Consumes: nothing from Batch 1
- Produces: every table in spec §6 (as amended); `PostgresTestBase` giving subclasses a live Postgres and a clean schema per class

- [ ] **Step 1: Add the dependencies**

```kotlin
// backend/build.gradle.kts — add to dependencies { }
implementation("org.springframework.boot:spring-boot-starter-jdbc")
implementation("org.flywaydb:flyway-core")
implementation("org.flywaydb:flyway-database-postgresql")
runtimeOnly("org.postgresql:postgresql")
testImplementation("org.testcontainers:postgresql:1.20.4")
testImplementation("org.testcontainers:junit-jupiter:1.20.4")
```

- [ ] **Step 2: Write the migration**

```sql
-- backend/src/main/resources/db/migration/V1__init.sql
create table tenant (
    id                uuid primary key,
    google_customer_id text        not null unique,
    primary_domain    text         not null,
    currency          char(3)      not null default 'EUR',
    plan_type         text         not null default 'UNKNOWN',
    plan_declared_at  timestamptz,
    renewal_date      date,
    created_at        timestamptz  not null default now(),
    constraint tenant_plan_type_ck check (plan_type in ('FLEXIBLE','ANNUAL_COMMITMENT','UNKNOWN'))
);

create table oauth_credential (
    tenant_id               uuid primary key references tenant(id) on delete cascade,
    admin_email             text        not null,
    refresh_token_encrypted bytea       not null,
    granted_scopes          text[]      not null,
    created_at              timestamptz not null default now(),
    updated_at              timestamptz not null default now()
);

create table scan_job (
    id                  uuid primary key,
    tenant_id           uuid        not null references tenant(id) on delete cascade,
    status              text        not null,
    usage_snapshot_date date,
    threshold_days      int         not null,
    started_at          timestamptz not null default now(),
    roster_ready_at     timestamptz,
    finished_at         timestamptz,
    error_code          text,
    error_detail        text,
    constraint scan_job_status_ck check (status in ('QUEUED','ROSTER_READY','COMPLETE','PARTIAL','FAILED'))
);
create index scan_job_tenant_idx on scan_job (tenant_id, started_at desc);

-- Seat identity is stable across scans (spec section 6 amendment, 2026-09-22).
create table seat (
    id              uuid primary key,
    tenant_id       uuid        not null references tenant(id) on delete cascade,
    google_user_id  text        not null,
    primary_email   text        not null,
    suspended       boolean     not null,
    archived        boolean     not null,
    org_unit_path   text        not null,
    creation_time   timestamptz not null,
    last_login_time timestamptz,
    first_seen_at   timestamptz not null default now(),
    last_seen_at    timestamptz not null default now(),
    unique (tenant_id, google_user_id)
);
create index seat_tenant_idx on seat (tenant_id);

create table seat_licence (
    id          uuid primary key,
    tenant_id   uuid not null references tenant(id) on delete cascade,
    scan_job_id uuid not null references scan_job(id) on delete cascade,
    seat_id     uuid not null references seat(id) on delete cascade,
    product_id  text not null,
    sku_id      text not null,
    sku_name    text not null,
    unique (scan_job_id, seat_id, sku_id)
);
create index seat_licence_scan_idx on seat_licence (scan_job_id);

create table seat_activity (
    id             uuid primary key,
    tenant_id      uuid        not null references tenant(id) on delete cascade,
    scan_job_id    uuid        not null references scan_job(id) on delete cascade,
    seat_id        uuid        not null references seat(id) on delete cascade,
    signal_key     text        not null,
    report_date    date        not null,
    last_active_at timestamptz,
    raw_value      text
);
create index seat_activity_scan_seat_idx on seat_activity (scan_job_id, seat_id);

create table dormancy_verdict (
    scan_job_id       uuid        not null references scan_job(id) on delete cascade,
    seat_id           uuid        not null references seat(id) on delete cascade,
    tenant_id         uuid        not null references tenant(id) on delete cascade,
    state             text        not null,
    last_activity_at  timestamptz,
    days_inactive     int,
    threshold_days    int         not null,
    determining_signal text,
    confidence        text        not null,
    suspended         boolean     not null,
    primary key (scan_job_id, seat_id),
    constraint dormancy_state_ck check (state in ('DORMANT','ACTIVE','UNKNOWN')),
    constraint dormancy_confidence_ck check (confidence in ('HIGH','DEGRADED'))
);

create table sku_price (
    sku_id                   text    not null,
    currency                 char(3) not null,
    monthly_list_price_minor bigint  not null check (monthly_list_price_minor >= 0),
    source                   text    not null,
    effective_from           date    not null,
    primary key (sku_id, currency, effective_from)
);

create table tenant_sku_price_override (
    tenant_id           uuid        not null references tenant(id) on delete cascade,
    sku_id              text        not null,
    currency            char(3)     not null,
    monthly_price_minor bigint      not null check (monthly_price_minor >= 0),
    declared_by         text        not null,
    declared_at         timestamptz not null default now(),
    primary key (tenant_id, sku_id)
);

create table savings_line (
    scan_job_id          uuid    not null references scan_job(id) on delete cascade,
    seat_id              uuid    not null references seat(id) on delete cascade,
    tenant_id            uuid    not null references tenant(id) on delete cascade,
    sku_id               text    not null,
    monthly_amount_minor bigint  check (monthly_amount_minor >= 0),
    currency             char(3) not null,
    price_provenance     text    not null,
    realisable_now       boolean not null,
    primary key (scan_job_id, seat_id, sku_id),
    constraint savings_provenance_ck check (price_provenance in ('ADMIN_DECLARED','LIST_PRICE_ESTIMATE','UNPRICED')),
    -- An amount is present exactly when the licence is priced. Mirrors PricedLicence's
    -- init invariant so the database cannot hold a state the domain forbids.
    constraint savings_amount_matches_provenance_ck
        check ((monthly_amount_minor is null) = (price_provenance = 'UNPRICED'))
);

create table scan_evidence (
    id             uuid primary key,
    tenant_id      uuid        not null references tenant(id) on delete cascade,
    scan_job_id    uuid        not null references scan_job(id) on delete cascade,
    api            text        not null,
    endpoint       text        not null,
    request_params jsonb       not null,
    response_body  jsonb       not null,
    http_status    int         not null,
    fetched_at     timestamptz not null default now()
);
create index scan_evidence_scan_idx on scan_evidence (scan_job_id);
create index scan_evidence_fetched_idx on scan_evidence (fetched_at);
```

- [ ] **Step 3: Configure Flyway and JdbcClient**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/config/DataSourceConfig.kt
package com.licencereclaim.config

import org.springframework.context.annotation.Configuration

/**
 * Flyway and JdbcClient are both auto-configured by Spring Boot from
 * spring.datasource.* and spring.flyway.*; this class exists as the documented
 * home for any future datasource tuning rather than to add wiring we do not need.
 */
@Configuration
class DataSourceConfig
```

Add to `backend/src/main/resources/application.yml` (create it):

```yaml
spring:
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/licencereclaim}
    username: ${DB_USER:postgres}
    password: ${DB_PASSWORD:postgres}
  flyway:
    enabled: true
    locations: classpath:db/migration
```

- [ ] **Step 4: Write the Testcontainers base class**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/PostgresTestBase.kt
package com.licencereclaim

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Testcontainers

@SpringBootTest
@Testcontainers
abstract class PostgresTestBase {
    companion object {
        @JvmStatic
        protected val postgres: PostgreSQLContainer<*> =
            PostgreSQLContainer("postgres:16-alpine").apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }
}
```

The container is started once per JVM and shared; Flyway runs per context.

- [ ] **Step 5: Write the migration test**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/persistence/MigrationTest.kt
package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

class MigrationTest(@Autowired val jdbc: JdbcClient) : PostgresTestBase() {

    @Test
    fun `every table in the spec exists`() {
        val tables = jdbc.sql("select table_name from information_schema.tables where table_schema = 'public'")
            .query(String::class.java).list()
        assertThat(tables).contains(
            "tenant", "oauth_credential", "scan_job", "seat", "seat_licence",
            "seat_activity", "dormancy_verdict", "sku_price",
            "tenant_sku_price_override", "savings_line", "scan_evidence",
        )
    }

    @Test
    fun `seat has no scan_job_id, so identity is stable across scans`() {
        val columns = jdbc.sql("select column_name from information_schema.columns where table_name = 'seat'")
            .query(String::class.java).list()
        assertThat(columns).doesNotContain("scan_job_id")
        assertThat(columns).contains("google_user_id", "first_seen_at", "last_seen_at")
    }

    @Test
    fun `money columns are bigint, never floating point`() {
        val types = jdbc.sql(
            """select data_type from information_schema.columns
               where column_name like '%_minor'""",
        ).query(String::class.java).list()
        assertThat(types).isNotEmpty()
        assertThat(types).allMatch { it == "bigint" }
    }

    @Test
    fun `a savings line cannot hold an amount that contradicts its provenance`() {
        val tenant = seedTenant()
        assertThatThrownBy {
            jdbc.sql(
                """insert into savings_line
                   (scan_job_id, seat_id, tenant_id, sku_id, monthly_amount_minor, currency,
                    price_provenance, realisable_now)
                   values (?, ?, ?, 'sku', 0, 'EUR', 'UNPRICED', true)""",
            ).params(UUID.randomUUID(), UUID.randomUUID(), tenant).update()
        }.isInstanceOf(Exception::class.java)
    }

    private fun seedTenant(): UUID {
        val id = UUID.randomUUID()
        jdbc.sql("insert into tenant (id, google_customer_id, primary_domain) values (?, ?, ?)")
            .params(id, "C$id", "example.test").update()
        return id
    }
}
```

- [ ] **Step 6: Run the tests**

Run: `cd backend && ./gradlew test --tests '*MigrationTest*'`
Expected: PASS, 4 tests. Docker must be running for Testcontainers; if it is not, the failure is environmental — report it rather than stubbing the database.

- [ ] **Step 7: Commit**

```bash
git add backend/
git commit -m "Add Postgres schema, Flyway migration and Testcontainers harness"
```

---

## Task 10: Tenant provisioning and encrypted credentials

A refresh token is a standing key to a customer's directory. It is encrypted at rest and must never reach a log line — **Review Focus 2** is pinned here.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/auth/TokenCipher.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/TenantRepository.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/CredentialRepository.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/auth/TokenCipherTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/persistence/CredentialRepositoryTest.kt`

**Interfaces:**
- Consumes: `Currency` (Batch 1), `PlanType` (Batch 1)
- Produces:
  - `class TokenCipher(keyBase64: String) { fun encrypt(plaintext: String): ByteArray; fun decrypt(cipher: ByteArray): String }`
  - `data class Tenant(val id: UUID, val googleCustomerId: String, val primaryDomain: String, val currency: Currency, val planType: PlanType, val renewalDate: LocalDate?)`
  - `class TenantRepository { fun create(googleCustomerId, primaryDomain): Tenant; fun findByGoogleCustomerId(id): Tenant?; fun find(tenantId): Tenant?; fun updatePlan(tenantId, planType, renewalDate) }`
  - `class CredentialRepository { fun save(tenantId, adminEmail, refreshToken: String, scopes: List<String>); fun refreshToken(tenantId): String? }`

- [ ] **Step 1: Write the failing cipher tests**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/auth/TokenCipherTest.kt
package com.licencereclaim.auth

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Base64

class TokenCipherTest {

    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
    private val cipher = TokenCipher(key)
    private val token = "1//0eXaMpLe-refresh-token-value"

    @Test
    fun `round trips a token`() {
        assertThat(cipher.decrypt(cipher.encrypt(token))).isEqualTo(token)
    }

    @Test
    fun `the stored bytes are not the plaintext`() {
        val bytes = cipher.encrypt(token)
        assertThat(String(bytes, Charsets.ISO_8859_1)).doesNotContain(token)
    }

    @Test
    fun `encrypting twice gives different ciphertext`() {
        assertThat(cipher.encrypt(token)).isNotEqualTo(cipher.encrypt(token))
    }

    @Test
    fun `rejects tampered ciphertext rather than returning garbage`() {
        val bytes = cipher.encrypt(token)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()
        assertThatThrownBy { cipher.decrypt(bytes) }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `rejects a key that is not 32 bytes`() {
        val short = Base64.getEncoder().encodeToString(ByteArray(16))
        assertThatThrownBy { TokenCipher(short) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `never puts the token in its own exception messages`() {
        val other = TokenCipher(Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() }))
        val bytes = cipher.encrypt(token)
        val message = runCatching { other.decrypt(bytes) }.exceptionOrNull()?.toString().orEmpty()
        assertThat(message).doesNotContain(token)
    }
}
```

- [ ] **Step 2: Run to verify they fail**

Run: `cd backend && ./gradlew test --tests '*TokenCipherTest*'` → FAIL, unresolved `TokenCipher`.

- [ ] **Step 3: Write the cipher**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/auth/TokenCipher.kt
package com.licencereclaim.auth

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-GCM encryption for refresh tokens at rest.
 *
 * The stored value is `iv || ciphertext`, with a fresh random IV per call, so the same token
 * never produces the same bytes twice. Nothing in this class puts plaintext into a message,
 * a toString, or an exception -- a token in a log line is a credential leak.
 */
class TokenCipher(keyBase64: String) {

    private val key = SecretKeySpec(Base64.getDecoder().decode(keyBase64), "AES").also {
        require(it.encoded.size == KEY_BYTES) { "token key must be $KEY_BYTES bytes, was ${it.encoded.size}" }
    }
    private val random = SecureRandom()

    fun encrypt(plaintext: String): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        }
        return iv + cipher.doFinal(plaintext.toByteArray())
    }

    fun decrypt(stored: ByteArray): String {
        require(stored.size > IV_BYTES) { "stored value is too short to contain an IV" }
        val cipher = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, stored, 0, IV_BYTES))
        }
        return String(cipher.doFinal(stored, IV_BYTES, stored.size - IV_BYTES))
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
```

- [ ] **Step 4: Write the repositories**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/persistence/TenantRepository.kt
package com.licencereclaim.persistence

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.UUID

data class Tenant(
    val id: UUID,
    val googleCustomerId: String,
    val primaryDomain: String,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
)

@Repository
class TenantRepository(private val jdbc: JdbcClient) {

    fun create(googleCustomerId: String, primaryDomain: String): Tenant {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into tenant (id, google_customer_id, primary_domain) values (?, ?, ?)
               on conflict (google_customer_id) do nothing""",
        ).params(id, googleCustomerId, primaryDomain).update()
        return findByGoogleCustomerId(googleCustomerId)!!
    }

    fun findByGoogleCustomerId(googleCustomerId: String): Tenant? =
        jdbc.sql("$SELECT where google_customer_id = ?").param(googleCustomerId).query(::map).optional().orElse(null)

    fun find(tenantId: UUID): Tenant? =
        jdbc.sql("$SELECT where id = ?").param(tenantId).query(::map).optional().orElse(null)

    fun updatePlan(tenantId: UUID, planType: PlanType, renewalDate: LocalDate?) {
        jdbc.sql(
            """update tenant set plan_type = ?, renewal_date = ?, plan_declared_at = now()
               where id = ?""",
        ).params(planType.name, renewalDate, tenantId).update()
    }

    private fun map(rs: java.sql.ResultSet, @Suppress("UNUSED_PARAMETER") rowNum: Int) = Tenant(
        id = rs.getObject("id", UUID::class.java),
        googleCustomerId = rs.getString("google_customer_id"),
        primaryDomain = rs.getString("primary_domain"),
        currency = Currency.valueOf(rs.getString("currency").trim()),
        planType = PlanType.valueOf(rs.getString("plan_type")),
        renewalDate = rs.getDate("renewal_date")?.toLocalDate(),
    )

    private companion object {
        const val SELECT = """select id, google_customer_id, primary_domain, currency,
                                     plan_type, renewal_date from tenant"""
    }
}
```

```kotlin
// backend/src/main/kotlin/com/licencereclaim/persistence/CredentialRepository.kt
package com.licencereclaim.persistence

import com.licencereclaim.auth.TokenCipher
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

/**
 * Refresh tokens never leave this class in plaintext except through [refreshToken], and are
 * never logged. The encrypted bytes are what the database holds.
 */
@Repository
class CredentialRepository(private val jdbc: JdbcClient, private val cipher: TokenCipher) {

    fun save(tenantId: UUID, adminEmail: String, refreshToken: String, scopes: List<String>) {
        jdbc.sql(
            """insert into oauth_credential
               (tenant_id, admin_email, refresh_token_encrypted, granted_scopes)
               values (?, ?, ?, ?)
               on conflict (tenant_id) do update set
                 admin_email = excluded.admin_email,
                 refresh_token_encrypted = excluded.refresh_token_encrypted,
                 granted_scopes = excluded.granted_scopes,
                 updated_at = now()""",
        ).params(tenantId, adminEmail, cipher.encrypt(refreshToken), scopes.toTypedArray()).update()
    }

    fun refreshToken(tenantId: UUID): String? =
        jdbc.sql("select refresh_token_encrypted from oauth_credential where tenant_id = ?")
            .param(tenantId)
            .query(ByteArray::class.java)
            .optional()
            .map(cipher::decrypt)
            .orElse(null)
}
```

Register the cipher as a bean in `DataSourceConfig.kt` (or a new `SecurityConfig.kt`):

```kotlin
@Bean
fun tokenCipher(@Value("\${licencereclaim.token-key}") keyBase64: String) = TokenCipher(keyBase64)
```

and add to `application.yml`:

```yaml
licencereclaim:
  token-key: ${LR_TOKEN_KEY:}
```

- [ ] **Step 5: Write the persistence test, including the log-leak guard**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/persistence/CredentialRepositoryTest.kt
package com.licencereclaim.persistence

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient

class CredentialRepositoryTest(
    @Autowired val credentials: CredentialRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private val token = "1//0eXaMpLe-refresh-token-value"

    @Test
    fun `round trips a refresh token`() {
        val tenant = tenants.create("C-round", "round.test")
        credentials.save(tenant.id, "admin@round.test", token, listOf("scope-a"))
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo(token)
    }

    @Test
    fun `the stored bytes are not the plaintext token`() {
        val tenant = tenants.create("C-bytes", "bytes.test")
        credentials.save(tenant.id, "admin@bytes.test", token, listOf("scope-a"))
        val stored = jdbc.sql("select refresh_token_encrypted from oauth_credential where tenant_id = ?")
            .param(tenant.id).query(ByteArray::class.java).single()
        assertThat(String(stored, Charsets.ISO_8859_1)).doesNotContain(token)
    }

    @Test
    fun `re-consent replaces the token rather than creating a second row`() {
        val tenant = tenants.create("C-again", "again.test")
        credentials.save(tenant.id, "admin@again.test", token, listOf("scope-a"))
        credentials.save(tenant.id, "admin@again.test", "1//second-token", listOf("scope-a", "scope-b"))
        assertThat(credentials.refreshToken(tenant.id)).isEqualTo("1//second-token")
        val rows = jdbc.sql("select count(*) from oauth_credential where tenant_id = ?")
            .param(tenant.id).query(Int::class.java).single()
        assertThat(rows).isEqualTo(1)
    }

    @Test
    fun `no refresh token reaches a log line`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(appender)
        try {
            val tenant = tenants.create("C-log", "log.test")
            credentials.save(tenant.id, "admin@log.test", token, listOf("scope-a"))
            credentials.refreshToken(tenant.id)
        } finally {
            root.detachAppender(appender)
        }
        assertThat(appender.list.map { it.formattedMessage + it.throwableProxy?.message.orEmpty() })
            .noneMatch { it.contains(token) }
    }
}
```

- [ ] **Step 6: Run the tests**

Run: `cd backend && ./gradlew test --tests '*TokenCipherTest*' --tests '*CredentialRepositoryTest*'`
Expected: PASS, 10 tests. Set `LR_TOKEN_KEY` for the test context via a test property in `PostgresTestBase` (`registry.add("licencereclaim.token-key") { Base64 32 zero bytes }`).

- [ ] **Step 7: Commit**

```bash
git add backend/
git commit -m "Add token encryption, tenant and credential repositories"
```

---

## Task 11: Scan repositories with tenant scoping

**Review Focus 1, 3 and 5** all land here: the second scan must upsert rather than collide, one tenant must never read another's rows, and price selection must be deterministically ordered.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanJobRepository.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/SeatRepository.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/ScanResultRepository.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/SkuPriceRepository.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/persistence/ScanRepositoriesTest.kt`

**Interfaces:**
- Consumes: `GoogleUser`, `LicenceAssignment` (Batch 1 `google`); `DormancyVerdict`, `ActivitySignal` (Batch 1 `dormancy`); `PricedLicence`, `SkuPrice`, `PriceOverride` (Batch 1 `pricing`); `Money`, `Currency`
- Produces:
  - `enum class ScanStatus { QUEUED, ROSTER_READY, COMPLETE, PARTIAL, FAILED }`
  - `data class ScanJob(val id: UUID, val tenantId: UUID, val status: ScanStatus, val usageSnapshotDate: LocalDate?, val thresholdDays: Int, val errorCode: String?)`
  - `ScanJobRepository`: `create(tenantId, thresholdDays): ScanJob`, `find(tenantId, jobId): ScanJob?`, `markRosterReady(jobId)`, `markFinished(jobId, status, snapshotDate)`, `markFailed(jobId, errorCode, detail)`, `latest(tenantId): ScanJob?`
  - `SeatRepository`: `upsertAll(tenantId, users: List<GoogleUser>): Map<String, UUID>` returning google user id → seat id, `count(tenantId): Int`
  - `ScanResultRepository`: `saveLicences`, `saveActivity`, `saveVerdicts`, `saveSavingsLines`, plus readers `verdicts(tenantId, jobId)`, `savingsLines(tenantId, jobId)`, `seatRows(tenantId, jobId, state?, page)`
  - `SkuPriceRepository`: `listPrices(currency, asOf): List<SkuPrice>` **ordered deterministically**, `overrides(tenantId): Map<String, PriceOverride>`, `upsertOverride(tenantId, skuId, money, declaredBy)`

- [ ] **Step 1: Write the failing tests**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/persistence/ScanRepositoriesTest.kt
package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.LocalDate

class ScanRepositoriesTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val prices: SkuPriceRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private fun user(id: String, suspended: Boolean = false) = GoogleUser(
        id = id, primaryEmail = "$id@t.test", suspended = suspended, archived = false,
        orgUnitPath = "/", creationTime = Instant.parse("2024-01-01T00:00:00Z"), lastLoginTime = null,
    )

    @Test
    fun `a second scan upserts seats rather than colliding`() {
        val tenant = tenants.create("C-second", "second.test")
        val first = seats.upsertAll(tenant.id, listOf(user("u1"), user("u2")))
        val second = seats.upsertAll(tenant.id, listOf(user("u1", suspended = true), user("u2")))
        assertThat(second).containsExactlyInAnyOrderEntriesOf(first)
        assertThat(seats.count(tenant.id)).isEqualTo(2)
        val suspended = jdbc.sql("select suspended from seat where tenant_id = ? and google_user_id = 'u1'")
            .param(tenant.id).query(Boolean::class.java).single()
        assertThat(suspended).isTrue()
    }

    @Test
    fun `a seat id is the deterministic id the calculator derives`() {
        val tenant = tenants.create("C-det", "det.test")
        val ids = seats.upsertAll(tenant.id, listOf(user("u-stable")))
        assertThat(ids["u-stable"])
            .isEqualTo(com.licencereclaim.scan.ReclamationCalculator.seatIdFor("u-stable"))
    }

    @Test
    fun `one tenant cannot read another tenant's scan job`() {
        val a = tenants.create("C-a", "a.test")
        val b = tenants.create("C-b", "b.test")
        val job = jobs.create(a.id, 90)
        assertThat(jobs.find(a.id, job.id)).isNotNull()
        assertThat(jobs.find(b.id, job.id)).isNull()
    }

    @Test
    fun `list prices come back in a deterministic order`() {
        jdbc.sql(
            """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
               values ('sku', 'EUR', 1600, 'source-b', date '2025-01-01'),
                      ('sku', 'EUR', 1500, 'source-a', date '2025-01-01')""",
        ).update()
        val first = prices.listPrices(Currency.EUR, LocalDate.of(2026, 9, 22))
        val again = prices.listPrices(Currency.EUR, LocalDate.of(2026, 9, 22))
        assertThat(first.map { it.source }).isEqualTo(again.map { it.source })
        assertThat(first.map { it.source }).isSorted()
    }

    @Test
    fun `an override round trips as admin declared money`() {
        val tenant = tenants.create("C-ovr", "ovr.test")
        prices.upsertOverride(tenant.id, "sku", Money(1000, Currency.EUR), "admin@ovr.test")
        assertThat(prices.overrides(tenant.id)["sku"]?.monthlyPrice).isEqualTo(Money(1000, Currency.EUR))
    }

    @Test
    fun `job status transitions are recorded`() {
        val tenant = tenants.create("C-status", "status.test")
        val job = jobs.create(tenant.id, 90)
        assertThat(job.status).isEqualTo(ScanStatus.QUEUED)
        jobs.markRosterReady(job.id)
        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.ROSTER_READY)
        jobs.markFinished(job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 9, 16))
        val done = jobs.find(tenant.id, job.id)!!
        assertThat(done.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(done.usageSnapshotDate).isEqualTo(LocalDate.of(2026, 9, 16))
    }
}
```

- [ ] **Step 2: Run to verify they fail** — unresolved repository types.

- [ ] **Step 3: Write `SeatRepository` with the upsert**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/persistence/SeatRepository.kt
package com.licencereclaim.persistence

import com.licencereclaim.google.GoogleUser
import com.licencereclaim.scan.ReclamationCalculator
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.util.UUID

/**
 * A seat's identity is stable across scans (spec section 6 amendment): the id is derived
 * deterministically from the Google user id, so a rescan updates the row rather than
 * inserting a duplicate. Mutable attributes are the CURRENT values; whatever was true
 * during a given scan is preserved in that scan's dormancy_verdict and seat_licence rows.
 */
@Repository
class SeatRepository(private val jdbc: JdbcClient) {

    fun upsertAll(tenantId: UUID, users: List<GoogleUser>): Map<String, UUID> {
        users.forEach { user ->
            jdbc.sql(
                """insert into seat (id, tenant_id, google_user_id, primary_email, suspended,
                                     archived, org_unit_path, creation_time, last_login_time)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                   on conflict (tenant_id, google_user_id) do update set
                     primary_email = excluded.primary_email,
                     suspended = excluded.suspended,
                     archived = excluded.archived,
                     org_unit_path = excluded.org_unit_path,
                     last_login_time = excluded.last_login_time,
                     last_seen_at = now()""",
            ).params(
                ReclamationCalculator.seatIdFor(user.id), tenantId, user.id, user.primaryEmail,
                user.suspended, user.archived, user.orgUnitPath,
                Timestamp.from(user.creationTime), user.lastLoginTime?.let(Timestamp::from),
            ).update()
        }
        return users.associate { it.id to ReclamationCalculator.seatIdFor(it.id) }
    }

    fun count(tenantId: UUID): Int =
        jdbc.sql("select count(*) from seat where tenant_id = ?").param(tenantId)
            .query(Int::class.java).single()
}
```

- [ ] **Step 4: Write `ScanJobRepository`, `ScanResultRepository` and `SkuPriceRepository`**

Every read method takes `tenantId` first and includes `where tenant_id = ?`, so scoping cannot be forgotten at a call site. `SkuPriceRepository.listPrices` **must** end with `order by effective_from, source` — without it the resolved price depends on Postgres's row order and the headline figure stops being reproducible.

```kotlin
// backend/src/main/kotlin/com/licencereclaim/persistence/SkuPriceRepository.kt  (key method)
fun listPrices(currency: Currency, asOf: LocalDate): List<SkuPrice> =
    jdbc.sql(
        """select sku_id, currency, monthly_list_price_minor, source, effective_from
           from sku_price
           where currency = ? and effective_from <= ?
           order by effective_from, source""",   // deterministic: see Review Focus 5
    ).params(currency.name, asOf).query { rs, _ ->
        SkuPrice(
            skuId = rs.getString("sku_id"),
            monthlyPrice = Money(rs.getLong("monthly_list_price_minor"), Currency.valueOf(rs.getString("currency").trim())),
            source = rs.getString("source"),
            effectiveFrom = rs.getDate("effective_from").toLocalDate(),
        )
    }.list()
```

Write the remaining repositories in the same shape: `ScanJobRepository` maps the `scan_job` row to `ScanJob`; `ScanResultRepository` batch-inserts licences, activity, verdicts and savings lines keyed by `(scan_job_id, seat_id)` and reads them back joined to `seat` for the API.

- [ ] **Step 5: Run the tests** — expect PASS, 6 tests.

- [ ] **Step 6: Commit**

```bash
git add backend/
git commit -m "Add scan repositories with tenant scoping and stable seat identity"
```

---

## Task 12: Evidence capture and pruning

Rule 9 says a savings figure must be traceable to the API responses that produced it. This task makes that literal, without the calculator knowing it is being recorded.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/persistence/EvidenceRepository.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/google/RecordingGoogleWorkspaceClient.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/google/RecordingGoogleWorkspaceClientTest.kt`

**Interfaces:**
- Consumes: `GoogleWorkspaceClient` and its model (Batch 1)
- Produces:
  - `class RecordingGoogleWorkspaceClient(delegate: GoogleWorkspaceClient, evidence: EvidenceRepository, tenantId: UUID, scanJobId: UUID) : GoogleWorkspaceClient`
  - `EvidenceRepository`: `record(tenantId, scanJobId, api, endpoint, params, responseJson, httpStatus)`, `forSeat(tenantId, seatId, jobId)`, `prune(olderThan: Instant): Int`

- [ ] **Step 1: Write the failing tests**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/google/RecordingGoogleWorkspaceClientTest.kt
package com.licencereclaim.google

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.persistence.ScanJobRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalDate

class RecordingGoogleWorkspaceClientTest(
    @Autowired val evidence: EvidenceRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
) : PostgresTestBase() {

    @Test
    fun `every call is recorded with its parameters and response`() {
        val tenant = tenants.create("C-ev", "ev.test")
        val job = jobs.create(tenant.id, 90)
        val recording = RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id)

        recording.listUsers()
        recording.getUserUsageReport(FixtureDomain.SNAPSHOT_DATE, listOf("accounts:last_login_time"))

        val rows = evidence.all(tenant.id, job.id)
        assertThat(rows.map { it.api }).contains("directory", "reports")
        assertThat(rows.first { it.api == "reports" }.requestParams)
            .contains(FixtureDomain.SNAPSHOT_DATE.toString())
    }

    @Test
    fun `recording does not change what the caller sees`() {
        val tenant = tenants.create("C-passthru", "passthru.test")
        val job = jobs.create(tenant.id, 90)
        val recording = RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id)
        assertThat(recording.listUsers()).isEqualTo(FixtureDomain.client.listUsers())
    }

    @Test
    fun `pruning removes evidence past the retention window and nothing newer`() {
        val tenant = tenants.create("C-prune", "prune.test")
        val job = jobs.create(tenant.id, 90)
        evidence.record(tenant.id, job.id, "reports", "/x", "{}", "{}", 200)
        evidence.backdate(job.id, Instant.now().minusSeconds(31L * 24 * 3600))
        evidence.record(tenant.id, job.id, "reports", "/y", "{}", "{}", 200)

        val removed = evidence.prune(Instant.now().minusSeconds(30L * 24 * 3600))
        assertThat(removed).isEqualTo(1)
        assertThat(evidence.all(tenant.id, job.id)).hasSize(1)
    }
}
```

- [ ] **Step 2: Run to verify they fail.**

- [ ] **Step 3: Write the decorator**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/google/RecordingGoogleWorkspaceClient.kt
package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.persistence.EvidenceRepository
import java.time.LocalDate
import java.util.UUID

/**
 * Wraps any [GoogleWorkspaceClient] and writes each call's request and response to
 * scan_evidence, so a figure shown to an admin can be traced back to the exact responses
 * that produced it (Rule 9). The delegate is unaware; the calculator is unchanged.
 *
 * Read-only like everything else here: this decorator adds no method the interface lacks.
 */
class RecordingGoogleWorkspaceClient(
    private val delegate: GoogleWorkspaceClient,
    private val evidence: EvidenceRepository,
    private val tenantId: UUID,
    private val scanJobId: UUID,
    private val json: ObjectMapper = ObjectMapper().findAndRegisterModules(),
) : GoogleWorkspaceClient {

    override fun listUsers(): List<GoogleUser> =
        delegate.listUsers().also { record("directory", "users.list", emptyMap<String, Any>(), it) }

    override fun listLicenceAssignments(): List<LicenceAssignment> =
        delegate.listLicenceAssignments()
            .also { record("licensing", "licenseAssignments.listForProduct", emptyMap<String, Any>(), it) }

    override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport =
        delegate.getUserUsageReport(date, parameters)
            .also { record("reports", "userUsageReport.get", mapOf("date" to date.toString(), "parameters" to parameters), it) }

    private fun record(api: String, endpoint: String, params: Any, response: Any) {
        evidence.record(
            tenantId, scanJobId, api, endpoint,
            json.writeValueAsString(params), json.writeValueAsString(response), 200,
        )
    }
}
```

- [ ] **Step 4: Write `EvidenceRepository`** with `record`, `all(tenantId, jobId)`, `forSeat`, `prune(olderThan)` and a test-only `backdate`. Store `request_params` and `response_body` as `jsonb` via `?::jsonb` casts.

- [ ] **Step 5: Run the tests** — expect PASS, 3 tests.

- [ ] **Step 6: Commit**

```bash
git add backend/
git commit -m "Record every Google call as scan evidence, with 30-day pruning"
```

---

## Task 13: HTTP Google client, retry, and the read-only guard

**Review Focus 4** lands here. This is also where Batch 1's structural read-only guarantee becomes an enforced test rather than a property of an interface nobody has implemented against a real API yet.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/google/HttpGoogleWorkspaceClient.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/google/GoogleRetry.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/google/GoogleClientContractTest.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/ArchitectureTest.kt`
- Modify: `backend/build.gradle.kts`

**Interfaces:**
- Consumes: `GoogleWorkspaceClient` and model (Batch 1)
- Produces: `HttpGoogleWorkspaceClient(restClient, accessTokenSupplier: () -> String, customerId: String)`; `GoogleRetry.withBackoff(maxAttempts, block)`

**Parameter names are settled — do not re-derive them.** Spec §14 risk 1 was closed on 2026-09-22 from Google's published reference: `drive:timestamp_last_active_usage` is correct, and **Calendar and Meet are not user-usage application types** — sending a `calendar:` parameter in a `userUsageReport` request is rejected and would fail the whole call. `DEFAULT_SIGNALS` is already correct; do not add to it.

- [ ] **Step 1: Add dependencies**

```kotlin
implementation("com.google.auth:google-auth-library-oauth2-http:1.30.1")
testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
```

- [ ] **Step 2: Write the contract test suite, run against BOTH implementations**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/google/GoogleClientContractTest.kt
package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * One contract, two implementations. Anything asserted here must hold for the fake the
 * tests rely on and for the HTTP client that talks to Google, or the fixture stops
 * predicting production behaviour.
 */
abstract class GoogleClientContractTest {

    abstract fun client(): GoogleWorkspaceClient
    abstract fun knownDateWithData(): LocalDate
    abstract fun knownDateWithoutData(): LocalDate

    @Test
    fun `lists users with the fields the pipeline needs`() {
        val users = client().listUsers()
        assertThat(users).isNotEmpty()
        assertThat(users).allSatisfy {
            assertThat(it.id).isNotBlank()
            assertThat(it.primaryEmail).contains("@")
        }
    }

    @Test
    fun `lists licence assignments carrying a sku`() {
        assertThat(client().listLicenceAssignments()).allSatisfy {
            assertThat(it.skuId).isNotBlank()
            assertThat(it.userId).isNotBlank()
        }
    }

    @Test
    fun `a date with data reports hasData`() {
        assertThat(client().getUserUsageReport(knownDateWithData(), listOf("accounts:last_login_time")).hasData).isTrue()
    }

    @Test
    fun `a date without data returns an empty report rather than throwing`() {
        val report = client().getUserUsageReport(knownDateWithoutData(), listOf("accounts:last_login_time"))
        assertThat(report.hasData).isFalse()
        assertThat(report.rows).isEmpty()
    }
}

class FakeGoogleClientContractTest : GoogleClientContractTest() {
    override fun client() = FixtureDomain.client
    override fun knownDateWithData() = FixtureDomain.SNAPSHOT_DATE
    override fun knownDateWithoutData() = FixtureDomain.SNAPSHOT_DATE.minusDays(7)
}
```

The HTTP subclass runs against MockWebServer with canned Google payloads — real response shapes, no network.

- [ ] **Step 3: Write the retry helper**

```kotlin
// backend/src/main/kotlin/com/licencereclaim/google/GoogleRetry.kt
package com.licencereclaim.google

import org.slf4j.LoggerFactory
import kotlin.random.Random

/**
 * Google rate-limits aggressively on Reports. Retries 429 and 5xx with exponential backoff
 * and jitter; a 4xx other than 429 is a real error and is not retried.
 *
 * A date that ultimately cannot be fetched is dropped by the caller, which degrades the
 * scan's confidence. It must never be allowed to look like an empty report, because an
 * empty report means "no activity" and would manufacture dormancy.
 */
object GoogleRetry {
    private val log = LoggerFactory.getLogger(GoogleRetry::class.java)

    fun <T> withBackoff(maxAttempts: Int = 5, block: () -> T): T {
        var lastFailure: RuntimeException? = null
        repeat(maxAttempts) { attempt ->
            try {
                return block()
            } catch (e: RetryableGoogleException) {
                lastFailure = e
                val backoffMs = (1L shl attempt) * 250L + Random.nextLong(250L)
                log.warn("Google call failed (attempt {}/{}), retrying in {}ms", attempt + 1, maxAttempts, backoffMs)
                Thread.sleep(backoffMs)
            }
        }
        throw lastFailure ?: IllegalStateException("retry exhausted without a recorded failure")
    }
}

class RetryableGoogleException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
class PermanentGoogleException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
```

- [ ] **Step 4: Write `HttpGoogleWorkspaceClient`**

Three calls, all paginated via `nextPageToken`, all read-only:
- `GET https://admin.googleapis.com/admin/directory/v1/users?customer={customerId}&maxResults=500&projection=full`
- `GET https://licensing.googleapis.com/apps/licensing/v1/product/{productId}/users?customerId={customerId}&maxResults=100` for each Workspace product id
- `GET https://admin.googleapis.com/admin/reports/v1/usage/users/all/dates/{yyyy-MM-dd}?parameters={csv}&maxResults=1000`

Map 429 and 5xx to `RetryableGoogleException`, other 4xx to `PermanentGoogleException`, and wrap each call in `GoogleRetry.withBackoff`. A `404`/empty `usageReports` array becomes `UsageReport(date, emptyList())` — the "data has not landed" case the resolver depends on.

- [ ] **Step 5: Write the architecture test**

```kotlin
// backend/src/test/kotlin/com/licencereclaim/ArchitectureTest.kt
package com.licencereclaim

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * "We read; we do not delete." The interface declares no mutating method, but the HTTP client
 * could still reach a mutating endpoint by URL. This fails the build if one appears.
 */
class ArchitectureTest {

    private val mainSources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()

    @Test
    fun `no source performs a mutating HTTP call`() {
        val offenders = mainSources.filter { file ->
            val text = file.readText()
            listOf(".delete(", ".put(", ".patch(", ".post(").any { it in text } &&
                "googleapis.com" in text
        }
        assertThat(offenders).describedAs("mutating Google call").isEmpty()
    }

    @Test
    fun `no source mentions a restricted content scope`() {
        val restricted = listOf("auth/gmail.", "auth/drive", "auth/calendar")
        val offenders = mainSources.filter { file -> restricted.any { it in file.readText() } }
        assertThat(offenders).describedAs("restricted OAuth scope").isEmpty()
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
}
```

The `post(` check deliberately allows the OAuth token exchange, which is not a `googleapis.com` resource mutation — verify that holds once Task 16 lands, and if the OAuth host trips it, narrow the check to the three API hosts rather than deleting the test.

- [ ] **Step 6: Run the tests, then commit**

```bash
git add backend/ && git commit -m "Add HTTP Google client, retry with backoff, and read-only architecture guard"
```

---

## Task 14: Stage 1 — the roster scan

This is what keeps the zero-friction promise honest: Directory and Licensing finish in seconds, so a real number is queryable before any dormancy work begins.

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/scan/RosterStage.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/scan/RosterStageTest.kt`

**Interfaces:**
- Consumes: `SeatRepository`, `ScanResultRepository`, `SkuPriceRepository`, `PricingEngine`, `GoogleWorkspaceClient`
- Produces: `class RosterStage { fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient): RosterResult }`, `data class RosterResult(val seatCount: Int, val monthlyCommitted: Money, val unpricedSeats: Int)`

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test
fun `publishes a real committed figure before any dormancy work`() {
    val result = rosterStage.run(tenant, job, FixtureDomain.client)
    assertThat(result.seatCount).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
    // 204 standard + 80 plus + 30 enterprise, priced; 2 frontline unpriced
    assertThat(result.monthlyCommitted)
        .isEqualTo(Money(204 * 1380L + 80 * 2200L + 30 * 2530L, Currency.EUR))
    assertThat(result.unpricedSeats).isEqualTo(2)
    assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.ROSTER_READY)
}

@Test
fun `a rescan replaces that scan's licences without duplicating seats`() { /* run twice, assert seat count stable and licence rows scoped per job */ }

@Test
fun `records evidence for the directory and licensing calls`() { /* assert scan_evidence has both APIs */ }
```

- [ ] **Step 2–4:** run red, implement (`listUsers` → `SeatRepository.upsertAll`; `listLicenceAssignments` → `seat_licence` for this job; price each licence via `PricingEngine` with `SkuPriceRepository` data; write `savings_line` rows with `realisable_now` from the tenant's plan; `jobs.markRosterReady(job.id)`), run green.

- [ ] **Step 5: Commit** — `git commit -m "Add stage 1 roster scan publishing the committed spend figure"`

---

## Task 15: Stage 2 — dormancy, and scan orchestration

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/scan/DormancyStage.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/scan/ScanOrchestrator.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/config/AsyncConfig.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/scan/DormancyStageTest.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/scan/ScanOrchestratorTest.kt`

**Interfaces:**
- Produces: `DormancyStage.run(tenant, job, client): ReclamationResult`; `ScanOrchestrator.start(tenantId, thresholdDays): ScanJob` (async), `ScanOrchestrator.runNow(...)` for tests

- [ ] **Step 1: Write the failing tests — the guard first**

```kotlin
@Test
fun `a domain whose every sampled report is empty FAILS the scan, never reports mass dormancy`() {
    val empty = FakeGoogleWorkspaceClient(
        FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
        usageByDate = emptyMap(),
    )
    orchestrator.runNow(tenant.id, 90, empty)
    val job = jobs.latest(tenant.id)!!
    assertThat(job.status).isEqualTo(ScanStatus.FAILED)
    assertThat(job.errorCode).isEqualTo("NO_USAGE_DATA")
    assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
}

@Test
fun `the fixture domain persists a 916_90 EUR figure end to end`() {
    orchestrator.runNow(tenant.id, 90, FixtureDomain.client)
    val job = jobs.latest(tenant.id)!!
    assertThat(job.status).isEqualTo(ScanStatus.COMPLETE)
    val lines = results.savingsLines(tenant.id, job.id)
    val dormantTotal = lines.filter { it.monthlyAmount != null }
        .fold(Money.zero(Currency.EUR)) { acc, l -> acc + l.monthlyAmount!! }
    assertThat(dormantTotal).isEqualTo(Money(FixtureDomain.EXPECTED_REALISABLE_MINOR, Currency.EUR))
}

@Test
fun `a missed sample date finishes PARTIAL with degraded verdicts, not COMPLETE`() { /* availableDates minus one */ }

@Test
fun `re-running a stage overwrites its own rows and nothing else`() { /* idempotency by scan_job_id */ }
```

- [ ] **Step 2–4:** run red, implement, run green. `DormancyStage` wraps the client in `RecordingGoogleWorkspaceClient`, calls `ReclamationCalculator.calculate`, persists `seat_activity`, `dormancy_verdict` and refreshed `savings_line` rows, and returns the result. `ScanOrchestrator` catches `NoUsageDataException` → `markFailed(job, "NO_USAGE_DATA", …)`, sets `COMPLETE` when `fetchedDates` covers `sampledDates` and `PARTIAL` otherwise, and runs on the `AsyncConfig` executor for the real path while `runNow` executes inline for tests.

- [ ] **Step 5: Commit** — `git commit -m "Add stage 2 dormancy scan and job orchestration"`

---

## Task 16: Google OAuth and tenant provisioning

**Files:** `auth/GoogleOAuthService.kt`, `auth/OAuthController.kt`, `auth/TenantProvisioner.kt`, tests `auth/OAuthScopeTest.kt`, `auth/GoogleOAuthServiceTest.kt`

**Interfaces:** `GoogleOAuthService.authorizationUrl(state): String`, `exchange(code): TokenResponse`, `accessToken(tenantId): String` (silent refresh); `OAuthController` exposing `GET /oauth2/authorize` and `GET /oauth2/callback`

- [ ] **Step 1: Write the scope test first — it is the cheapest guard on the batch's biggest cost risk**

```kotlin
class OAuthScopeTest {
    @Test
    fun `requests exactly the four sensitive scopes and no restricted scope`() {
        assertThat(GoogleOAuthService.SCOPES).containsExactlyInAnyOrder(
            "https://www.googleapis.com/auth/admin.directory.user.readonly",
            "https://www.googleapis.com/auth/admin.reports.usage.readonly",
            "https://www.googleapis.com/auth/apps.licensing",
            "openid", "email", "profile",
        )
    }

    @Test
    fun `no scope is a Gmail, Drive or Calendar content scope`() {
        assertThat(GoogleOAuthService.SCOPES).noneMatch {
            it.contains("auth/gmail.") || it.contains("auth/drive") || it.contains("auth/calendar")
        }
    }
}
```

Adding a restricted scope is a **budget decision** ($500–$4,500/yr CASA), not a technical one. This test is the tripwire.

- [ ] **Steps 2–5:** authorization-code flow against MockWebServer (no live Google in tests); `access_type=offline&prompt=consent` so a refresh token is issued; on callback, read the customer id from the ID token / Directory, provision the tenant, store the encrypted refresh token, put `tenantId` in the `HttpSession`. Silent refresh exchanges the stored refresh token for an access token and never logs either. Commit.

---

## Task 17: REST API

**Files:** `api/SessionController.kt`, `ScanController.kt`, `SavingsController.kt`, `SeatController.kt`, `api/dto/*.kt`, tests `api/ApiTest.kt`, `api/SavingsDtoTest.kt`

Endpoints per spec §10. Every handler resolves `tenantId` from the session and passes it to the repository — no controller builds SQL.

- [ ] **Step 1: Carry Batch 1's reflection guard forward to the DTO** — this is the field that can actually leak an unqualified total to a human:

```kotlin
@Test
fun `the savings DTO exposes no unqualified money field`() {
    val moneyFields = SavingsDto::class.memberProperties
        .filter { it.returnType.classifier == MoneyDto::class }
        .map { it.name }
    assertThat(moneyFields).containsExactlyInAnyOrder("realisableNow", "realisableAtRenewal")
}
```

- [ ] **Step 2: Pin cross-tenant isolation at the HTTP layer**

```kotlin
@Test
fun `tenant B gets 404 for tenant A's scan`() {
    mockMvc.get("/api/v1/scans/${tenantAJobId}") { sessionAttr("tenantId", tenantB.id) }
        .andExpect { status { isNotFound() } }
}
```

- [ ] **Steps 3–6:** DTOs carry `snapshotDate`, `confidence` and the provenance breakdown on every savings response; `GET /api/v1/seats/{id}/evidence` returns the `scan_evidence` rows behind that seat's verdict. Run, commit.

---

## Task 18: CSV export and tenant settings

**Files:** `api/ExportController.kt`, `api/TenantSettingsController.kt`, tests `api/ExportTest.kt`, `api/SettingsTest.kt`

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test
fun `declaring a price override changes the figure and flips its provenance without a rescan`() {
    val before = savings(jobId)
    mockMvc.put("/api/v1/tenant/prices/1010020027") { content = """{"monthlyPriceMinor":1000,"currency":"EUR"}""" }
    val after = savings(jobId)
    assertThat(after.realisableNow).isNotEqualTo(before.realisableNow)
    assertThat(after.byProvenance).containsKey("ADMIN_DECLARED")
}

@Test
fun `no destructive endpoint exists`() {
    val mappings = handlerMapping.handlerMethods.keys.flatMap { it.methodsCondition.methods }
    assertThat(mappings).doesNotContain(RequestMethod.DELETE)
}
```

The second test is Rule 8 made mechanical: V1 reports and exports, and removes nothing.

- [ ] **Steps 2–5:** CSV export streams the seat list with state, SKU, amount and provenance columns; settings endpoints write `tenant.plan_type` / `renewal_date` and `tenant_sku_price_override`, then recompute `savings_line` for the latest job. Run the full suite, commit.

---

## Batch 2 done when

- The full suite is green, including Batch 1's 71 tests unchanged.
- A scan of the fixture domain persists a **916.90 EUR** figure, reachable over HTTP.
- A domain with no usage data yields a `FAILED` job, not a domain of dormant seats.
- Tenant B gets 404 for tenant A's scan, asserted at both the repository and HTTP layers.
- `ArchitectureTest` passes: no mutating Google call, no restricted scope, no floating-point money.
- No refresh token appears in any log line.
- No `DELETE` endpoint exists anywhere in the application.

**Batch 3** (React frontend) consumes this batch's DTOs and needs no further backend change.
