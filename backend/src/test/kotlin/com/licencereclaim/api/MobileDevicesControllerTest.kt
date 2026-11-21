package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.AgentScanHook
import com.licencereclaim.agent.DevicesOnTestBase
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.google.DeviceEncryption
import com.licencereclaim.google.DeviceStatus
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.DeviceAccountState
import com.licencereclaim.persistence.MobileDeviceScanStatus
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import org.springframework.web.util.UriComponentsBuilder
import java.time.Instant
import java.util.UUID

/** Mobile devices spec §6-§7, rulings 1008, 1018, 1020, 1027: the endpoint in each state, People's count, the session and the grant. */
class MobileDevicesControllerTest : DevicesOnTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var hook: AgentScanHook

    private fun get(t: UUID, job: UUID): JsonNode =
        objectMapper.readTree(mockMvc.get("/api/v1/scans/$job/mobile-devices") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private fun grant(t: UUID, held: Boolean) =
        credentials.save(t, "admin@x.test", "rt", OAuthScopes.SENSITIVE + if (held) listOf(OAuthScopes.DEVICES_READ) else emptyList())

    @Test
    fun `OFFER without the scope, WAITING with it before a read, then READ with counts, order, addresses and reviews`() {
        val (t, j) = runFixtureScan("md-api-read")
        tenants.setTimeZone(t, java.time.ZoneId.of("Europe/Berlin"))
        grant(t, held = false)
        get(t, j).let {
            assertThat(it["state"].asText()).isEqualTo("OFFER")
            assertThat(it["grantUrl"].asText()).isEqualTo("/oauth2/grant?feature=DEVICES_READ&return=%2Fsecurity%3Fgrant%3DDEVICES_READ%23phones")
            assertThat(it["devices"]).isEmpty()
        }
        grant(t, held = true)
        get(t, j).let {
            assertThat(it["state"].asText()).describedAs("the scan stored NOT_GRANTED; the scope is held now").isEqualTo("WAITING")
            assertThat(it["grantUrl"].isNull).isTrue()
        }

        val leaver = ReclamationCalculator.seatIdFor(t, "bs-suspended-0")
        val ann = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        val ben = ReclamationCalculator.seatIdFor(t, "bs-active-1")
        seedDevices(t, j, unmatched = 2, readAt = Instant.parse("2026-11-21T08:00:00Z"), rows = listOf(
            row(ben, lastSync = Instant.parse("2026-07-01T10:00:00Z"), encryption = DeviceEncryption.NOT_ENCRYPTED),
            row(ben, status = DeviceStatus.PENDING, lastSync = null),
            row(ann, compromised = DeviceCompromised.COMPROMISED),
            row(leaver, DeviceAccountState.SUSPENDED, lastSync = Instant.parse("2026-11-17T23:30:00Z")),
        ))
        hook.afterScan(t, jobs.find(t, j)!!)
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("READ")
        assertThat(dto["readOn"].asText()).isEqualTo("2026-11-21")
        val c = dto["counts"]
        assertThat(listOf("devices", "devicesSeen", "people", "onLeavers", "compromised", "pending", "stale", "notEncrypted", "unmatched").map { c[it].asInt() })
            .containsExactly(4, 6, 3, 1, 1, 1, 1, 1, 2)
        assertThat(c["atLeast"].asBoolean()).isFalse()
        val rows = dto["devices"].toList()
        assertThat(rows.map { it["seatId"].asText() }).containsExactly(leaver.toString(), ann.toString(), ben.toString(), ben.toString())
        assertThat(rows[0]["onLeaver"].asBoolean()).isTrue()
        assertThat(rows[0]["lastSyncOn"].asText()).describedAs("the tenant's zone").isEqualTo("2026-11-18")
        assertThat(rows[0]["email"].asText()).isEqualTo(seats.emails(t).getValue(leaver))
        assertThat(rows[0]["reviewId"].isTextual).isTrue()
        assertThat(rows[1]["reviewId"].isTextual).describedAs("ann's compromised review").isTrue()
        assertThat(rows[2]["status"].asText()).isEqualTo("PENDING")
        assertThat(rows[2]["stale"].asBoolean()).describedAs("no last sync is not known, never stale").isFalse()
        assertThat(rows[3]["stale"].asBoolean()).isTrue()
        assertThat(rows[3]["reviewId"].isNull).isTrue()
        assertThat(rows[2]["reviewId"].isNull).describedAs("ben has no finding").isTrue()
        assertThat(dto.toString()).doesNotContain("resourceId", "imei", "serial")

        // People: the count per seat, only seats with one, and the read's state.
        val pages = (0..1).map { n -> objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/seats?size=200&page=$n") { signedIn(t) }.andReturn().response.contentAsString) }
        assertThat(pages).allSatisfy { assertThat(it["devicesRead"].asText()).isEqualTo("READ") }
        val counts = pages.flatMap { p -> p["devices"].properties().map { it.key to it.value.asInt() } }.toMap()
        assertThat(counts).isEqualTo(mapOf(ben.toString() to 2, leaver.toString() to 1, ann.toString() to 1))
        // Review M-3 (ruling 1032): the leaver's checklist says what the read saw, and no longer that devices are not read.
        val leaverEntry = pages.first()["leavers"].single { it["seatId"].asText() == leaver.toString() }
        val notVisible = leaverEntry["steps"].single { it["step"].asText() == "NOT_VISIBLE" }["lines"].map { it.asText() }
        assertThat(notVisible).containsExactly(
            "Google lists 1 phone or tablet for this account that was not wiped.", com.licencereclaim.adminlog.LeaverChecklist.NOT_VISIBLE_DEVICES_READ_LINE,
        )
    }

    @Test
    fun `review I-1 - devices listed but none matched, zero rows with devicesSeen above zero, and a healthy second phone carries no review`() {
        val (t, j) = runFixtureScan("md-api-unmatched")
        grant(t, held = true)
        seedDevices(t, j, emptyList(), unmatched = 3)
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("READ")
        assertThat(dto["counts"]["devices"].asInt()).isZero()
        assertThat(dto["counts"]["devicesSeen"].asInt()).isEqualTo(3)
        assertThat(dto["counts"]["unmatched"].asInt()).isEqualTo(3)

        val ann = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        seedDevices(t, j, listOf(row(ann, compromised = DeviceCompromised.COMPROMISED, model = "Rooted"), row(ann, model = "Fine")))
        hook.afterScan(t, jobs.find(t, j)!!)
        val rows = get(t, j)["devices"].toList()
        assertThat(rows.single { it["model"].asText() == "Rooted" }["reviewId"].isTextual).isTrue()
        assertThat(rows.single { it["model"].asText() == "Fine" }["reviewId"].isNull).describedAs("review N-4").isTrue()
    }

    @Test
    fun `review M-4 - Google's PERMISSION_DENIED offers the grant again even with the scope on record`() {
        val (t, j) = runFixtureScan("md-api-denied")
        grant(t, held = true)
        seedDevices(t, j, emptyList(), status = MobileDeviceScanStatus.REFUSED, reason = "PERMISSION_DENIED")
        assertThat(get(t, j)["grantUrl"].asText()).contains("feature=DEVICES_READ")
    }

    @Test
    fun `review N-3 - People's count leaves out wiped devices`() {
        val (t, j) = runFixtureScan("md-api-wiped")
        grant(t, held = true)
        val leaver = ReclamationCalculator.seatIdFor(t, "bs-suspended-0")
        seedDevices(t, j, listOf(row(leaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.WIPED), row(leaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.WIPING)))
        val pages = (0..1).map { n -> objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/seats?size=200&page=$n") { signedIn(t) }.andReturn().response.contentAsString) }
        assertThat(pages.filter { it.has("devices") }).isEmpty()
        assertThat(pages.first()["devicesRead"].asText()).isEqualTo("READ")
    }

    @Test
    fun `an empty read is READ with zero counts, never a failure`() {
        val (t, j) = runFixtureScan("md-api-empty")
        grant(t, held = true)
        seedDevices(t, j, emptyList())
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("READ")
        assertThat(dto["counts"]["devices"].asInt()).isZero()
        assertThat(dto["devices"]).isEmpty()
    }

    @Test
    fun `PARTIAL says at least, REFUSED offers the grant again only without the scope, FAILED keeps its code, a running scan is PENDING`() {
        val (t, j) = runFixtureScan("md-api-states")
        grant(t, held = true)
        seedDevices(t, j, listOf(row(ReclamationCalculator.seatIdFor(t, "bs-active-0"))), status = MobileDeviceScanStatus.PARTIAL, reason = "PAGE_CAP")
        get(t, j).let {
            assertThat(it["state"].asText()).isEqualTo("PARTIAL")
            assertThat(it["counts"]["atLeast"].asBoolean()).isTrue()
            assertThat(it["reason"].asText()).isEqualTo("PAGE_CAP")
        }
        seedDevices(t, j, emptyList(), status = MobileDeviceScanStatus.REFUSED, reason = "REFUSED:HTTP_403:forbidden")
        get(t, j).let {
            assertThat(it["state"].asText()).isEqualTo("REFUSED")
            assertThat(it["reason"].asText()).isEqualTo("REFUSED:HTTP_403:forbidden")
            assertThat(it["grantUrl"].isNull).isTrue()
        }
        grant(t, held = false)
        assertThat(get(t, j)["grantUrl"].asText()).contains("feature=DEVICES_READ")
        grant(t, held = true)
        seedDevices(t, j, emptyList(), status = MobileDeviceScanStatus.FAILED, reason = "TRANSIENT_ERROR")
        get(t, j).let {
            assertThat(it["state"].asText()).isEqualTo("FAILED")
            assertThat(it["reason"].asText()).isEqualTo("TRANSIENT_ERROR")
        }
        val page = objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/seats") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(page["devicesRead"].asText()).isEqualTo("FAILED")
        assertThat(page.has("devices")).describedAs("no count from a failed read, and no empty key").isFalse()

        val running = jobs.create(t, 90)
        assertThat(get(t, running.id)["state"].asText()).isEqualTo("PENDING")
        grant(t, held = false)
        assertThat(get(t, running.id)["state"].asText()).describedAs("a running scan without the scope reads nothing: the offer").isEqualTo("OFFER")
    }

    @Test
    fun `another tenant's scan is 404, no session is 401, and the session says the read is on`() {
        val (t, j) = runFixtureScan("md-api-own")
        val (other, _) = runFixtureScan("md-api-other")
        mockMvc.get("/api/v1/scans/$j/mobile-devices") { signedIn(other) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/scans/$j/mobile-devices").andExpect { status { isUnauthorized() } }
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session["mobileDevicesEnabled"].asBoolean()).isTrue()
    }

    @Test
    fun `the grant asks Google for the connect scopes plus the device scope only`() {
        val (t, _) = runFixtureScan("md-api-grant")
        grant(t, held = false)
        val location = mockMvc.get("/oauth2/grant?feature=DEVICES_READ&return=%2Fsecurity%23phones") {
            signedIn(t); sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@x.test")
        }.andExpect { status { is3xxRedirection() } }.andReturn().response.redirectedUrl!!
        val scopes = UriComponentsBuilder.fromUriString(location).build(true).queryParams.getFirst("scope")!!
            .let { java.net.URLDecoder.decode(it, "UTF-8") }.split(" ")
        assertThat(scopes).containsExactlyElementsOf(GoogleOAuthService.SCOPES + OAuthScopes.DEVICES_READ)
        assertThat(location).contains("include_granted_scopes=true")
    }
}
