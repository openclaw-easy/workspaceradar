package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.DriveOnTestBase
import com.licencereclaim.api.dto.DriveOwnerDto
import com.licencereclaim.api.dto.DriveSharingDto
import com.licencereclaim.ask.AskQuestion
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuCoverage
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.Instant
import java.util.UUID
import kotlin.reflect.full.memberProperties

/** Drive sharing spec §5, §6.5, §7.2: Security's Drive endpoint in each state, tenant-scoped, and the Ask chip, with the gate on. */
class DriveSharingControllerTest : DriveOnTestBase() {
    @org.springframework.beans.factory.annotation.Autowired lateinit var hook: com.licencereclaim.agent.AgentScanHook

    private fun get(t: UUID, job: UUID): JsonNode =
        objectMapper.readTree(mockMvc.get("/api/v1/scans/$job/drive-sharing") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    @Test
    fun `READ lists every owner, the most exposed first, with addresses, dates in the tenant's zone and the review`() {
        val (t, j) = runFixtureScan("drive-api-read")
        tenants.setTimeZone(t, java.time.ZoneId.of("Europe/Berlin"))
        val alice = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        val bob = ReclamationCalculator.seatIdFor(t, "bs-active-1")
        val emails = seats.emails(t)
        seedDrive(t, j, coverage = mapOf(FixtureDomain.SKU_STANDARD to SkuCoverage.LOGGED), owners = listOf(
            OwnerSeed(DriveOwnerKind.SEAT, bob, outside = 2, domains = listOf("gmail.com", "partner.example")),
            OwnerSeed(DriveOwnerKind.SEAT, alice, public = 1, link = 2, viaFolder = 1, folders = 1, firstAt = Instant.parse("2026-11-04T23:30:00Z")),
            OwnerSeed(DriveOwnerKind.SHARED_DRIVE, bob, link = 1, members = 1, memberDomains = listOf("agency.example")),
            OwnerSeed(DriveOwnerKind.UNMATCHED, null, published = 1),
        ))
        // The hook raises the finding and its review from the rows; the row links it.
        hook.afterScan(t, jobs.find(t, j)!!)
        val dto = get(t, j)
        assertThat(dto["state"].asText()).isEqualTo("READ")
        assertThat(dto["windowStart"].asText()).isEqualTo("2026-10-22")
        val rows = dto["rows"]
        assertThat(rows.map { it["kind"].asText() to it["email"]?.takeIf { e -> !e.isNull }?.asText() }).containsExactly(
            "SEAT" to emails[alice], "SHARED_DRIVE" to emails[bob], "UNMATCHED" to null, "SEAT" to emails[bob],
        )
        assertThat(rows[0]["firstOn"].asText()).describedAs("23:30 UTC is the next day in Berlin").isEqualTo("2026-11-05")
        assertThat(rows[0]["reviewId"].isNull).isFalse()
        assertThat(rows[3]["outsideFileDomains"].map { it.asText() }).containsExactly("gmail.com", "partner.example")
        assertThat(rows[1]["memberDomains"].map { it.asText() }).containsExactly("agency.example")
        assertThat(rows[1]["outsideFileDomains"]).describedAs("a member's domain is never one files were shared with").isEmpty()
        assertThat(rows.map { it["openFiles"].asInt() }).describedAs("the files still open to anyone, for the screen's tone (ruling 738)")
            .containsExactly(3, 1, 1, 0)
        assertThat(dto["partialKinds"]).isEmpty()
        assertThat(dto["refusedReason"].isNull).isTrue()
        assertThat(dto["settingsDriveOpen"].asBoolean()).isFalse()

        // The Ask chip exists with the gate on, and answers from the same rows.
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(home["ask"].map { it["id"].asText() }).contains(AskQuestion.DRIVE_SHARED_OUTSIDE.name)
        val ask = objectMapper.readTree(mockMvc.get("/api/v1/agent/ask/DRIVE_SHARED_OUTSIDE?jobId=$j") { signedIn(t) }.andExpect { status { isOk() } }
            .andReturn().response.contentAsString)
        assertThat(ask["state"].asText()).isEqualTo("ANSWERED")
        assertThat(ask["sentence"].asText()).startsWith("At least 3 people made files public")
        assertThat(ask["related"].map { it["id"].asText() }).containsExactly("FORWARDING_OUTSIDE")
        val forwarding = objectMapper.readTree(mockMvc.get("/api/v1/agent/ask/FORWARDING_OUTSIDE?jobId=$j") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(forwarding["related"].map { it["id"].asText() }).contains("DRIVE_SHARED_OUTSIDE")
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session["driveSharingEnabled"].asBoolean()).isTrue()
    }

    @Test
    fun `PARTIAL says what could not be finished in words, REFUSED Google's code, UNREAD and no row nothing, WAITING before the end`() {
        val (t, j) = runFixtureScan("drive-api-states")
        val alice = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        seedDrive(
            t, j, partial = setOf(DriveLogEvents.USER_ACCESS, DriveLogEvents.ACCESS_SCOPE_HR),
            coverage = mapOf(FixtureDomain.SKU_STANDARD to SkuCoverage.SILENT, FixtureDomain.SKU_PLUS to SkuCoverage.UNREAD, FixtureDomain.SKU_FRONTLINE to SkuCoverage.NO_SIGNAL),
            owners = listOf(OwnerSeed(DriveOwnerKind.SEAT, alice, link = 1)),
        )
        val partial = get(t, j)
        assertThat(partial["state"].asText()).isEqualTo("PARTIAL")
        assertThat(partial["partialKinds"].map { it.asText() }).containsExactly("sharing with people outside your domain", "changes through folders")
        val names = results.skuNames(t, j)
        assertThat(partial["notCovered"].map { it.asText() }).containsExactly(names[FixtureDomain.SKU_STANDARD] ?: FixtureDomain.SKU_STANDARD)
        assertThat(partial["unreadCoverage"].map { it.asText() }).containsExactly(names[FixtureDomain.SKU_PLUS] ?: FixtureDomain.SKU_PLUS)
        assertThat(partial["noSignal"].map { it.asText() }).containsExactly(names[FixtureDomain.SKU_FRONTLINE] ?: FixtureDomain.SKU_FRONTLINE)
        assertThat(partial["rows"]).hasSize(1)
        assertThat(partial["uncoveredAccounts"].asInt()).isEqualTo(0)
        // Final review 10: accounts no coverage entry speaks for are counted for the screen.
        jdbc.sql("update drive_sharing_scan set uncovered_seats = 2 where scan_job_id = ?").param(j).update()
        assertThat(get(t, j)["uncoveredAccounts"].asInt()).isEqualTo(2)

        seedDrive(t, j, fetched = false, read = emptySet(), reason = "REFUSED:HTTP_403:forbidden")
        val refused = get(t, j)
        assertThat(refused["state"].asText()).isEqualTo("REFUSED")
        assertThat(refused["refusedReason"].asText()).isEqualTo("403 forbidden")
        assertThat(refused["rows"]).isEmpty()

        seedDrive(t, j, fetched = false, read = emptySet(), reason = "PERMISSION_DENIED", owners = listOf(OwnerSeed(DriveOwnerKind.SEAT, alice, link = 1)))
        val unread = get(t, j)
        assertThat(unread["state"].asText()).isEqualTo("UNREAD")
        assertThat(unread["rows"]).describedAs("a read not fetched shows no rows, whatever is stored").isEmpty()
        assertThat(unread["refusedReason"].isNull).isTrue()

        jdbc.sql("delete from drive_sharing_scan where scan_job_id = ?").param(j).update()
        assertThat(get(t, j)["state"].asText()).describedAs("a finished scan with no Drive row (ruling 717)").isEqualTo("UNREAD")

        val running = jobs.create(t, 90)
        assertThat(get(t, running.id)["state"].asText()).isEqualTo("WAITING")
        jobs.markFinished(t, running.id, ScanStatus.FAILED, null)
        mockMvc.get("/api/v1/scans/${running.id}/drive-sharing") { signedIn(t) }.andExpect { status { isConflict() } }
    }

    @Test
    fun `another tenant's scan is 404, no session is 401, and the DTO has no field that could carry a file or a shared drive`() {
        val (t, j) = runFixtureScan("drive-api-iso")
        seedDrive(t, j, owners = listOf(OwnerSeed(DriveOwnerKind.UNMATCHED, null, public = 1)))
        val other = tenants.create("C-drive-api-other", "drive-api-other.test")
        mockMvc.get("/api/v1/scans/$j/drive-sharing") { signedIn(other.id) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/scans/$j/drive-sharing").andExpect { status { isUnauthorized() } }
        assertThat(DriveSharingDto::class.memberProperties.map { it.name }).containsExactlyInAnyOrder(
            "state", "windowStart", "rows", "partialKinds", "notCovered", "unreadCoverage", "noSignal", "uncoveredAccounts", "refusedReason", "settingsDriveOpen",
        )
        assertThat(DriveOwnerDto::class.memberProperties.map { it.name }).containsExactlyInAnyOrder(
            "kind", "seatId", "email", "publicFiles", "publishedFiles", "linkFiles", "outsideFiles", "viaFolder", "folders", "restrictedAgain",
            "outsideMembers", "outsideFileDomains", "moreFileDomains", "memberDomains", "moreMemberDomains", "openFiles", "openViaFolder", "openFolders",
            "firstOn", "lastOn", "reviewId",
        )
    }
}
