package com.licencereclaim.agent

import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.google.DeviceStatus
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.DeviceAccountState
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.MobileDeviceScanStatus
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Mobile devices spec §5 through the scan hook with the gate on: raised from the stored rows with their reviews, kept open by every
 * unknown (a failed read, a partial one that did not see the seat), updated from a partial read that did, resolved by a full read.
 */
class DeviceFindingFlowTest : DevicesOnTestBase() {
    @Autowired lateinit var hook: AgentScanHook
    @Autowired lateinit var findingRepo: FindingRepository
    @Autowired lateinit var proposalRepo: ProposalRepository

    private fun scanAgain(t: UUID): UUID = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY).id
    private fun open(t: UUID, kind: FindingKind) = findingRepo.openOfKind(t, kind)
    private fun reviews(t: UUID) = proposalRepo.open(t, Instant.now(), LocalDate.now()).filter { ProposalKey.about(it.key) in FindingKind.DEVICE_KINDS }

    @Test
    fun `raised with reviews, kept open by unknowns, updated by a partial read, resolved by a full one`() {
        val (t, j1) = runFixtureScan("devices-flow")
        // No credential in the fixture scan: the stage stored NOT_GRANTED, and nothing was raised.
        assertThat(deviceRepo.scan(t, j1)!!.status).isEqualTo(MobileDeviceScanStatus.NOT_GRANTED)
        val leaver = ReclamationCalculator.seatIdFor(t, "bs-suspended-0")
        val wipedLeaver = ReclamationCalculator.seatIdFor(t, "bs-suspended-1")
        val ann = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        val ben = ReclamationCalculator.seatIdFor(t, "bs-active-1")
        seedDevices(t, j1, listOf(
            row(leaver, DeviceAccountState.SUSPENDED),
            row(wipedLeaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.WIPED),
            row(ann, compromised = DeviceCompromised.COMPROMISED, model = "Galaxy S9"),
            row(ben),
        ))
        hook.afterScan(t, jobs.find(t, j1)!!)
        assertThat(open(t, FindingKind.DEVICE_ON_LEAVER).map { it.subjectId }).containsExactly(leaver)
        assertThat(open(t, FindingKind.DEVICE_COMPROMISED).map { it.subjectId }).containsExactly(ann)
        assertThat(reviews(t)).hasSize(2).allSatisfy {
            assertThat(it.reviewUrl).isEqualTo(ProposalRules.CONSOLE_DEVICES)
            assertThat(it.monthlyMinor).isNull()
        }
        val address = seats.emails(t).getValue(leaver)
        assertThat(reviews(t).single { it.subjectId == leaver }.explanation).contains(address, "a suspended account", "Radar never wipes")
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(home["findingCounts"]["DEVICE_ON_LEAVER"].asInt()).isOne()
        assertThat(home["findingCounts"]["DEVICE_COMPROMISED"].asInt()).isOne()

        // A failed read keeps both, whatever the rows (there are none).
        val j2 = scanAgain(t)
        seedDevices(t, j2, emptyList(), status = MobileDeviceScanStatus.FAILED, reason = "TRANSIENT_ERROR")
        hook.afterScan(t, jobs.find(t, j2)!!)
        assertThat(open(t, FindingKind.DEVICE_ON_LEAVER)).hasSize(1)
        assertThat(open(t, FindingKind.DEVICE_COMPROMISED)).hasSize(1)

        // A partial read that saw the leaver with two devices updates it ("at least"); ann, unseen, stays open.
        val j3 = scanAgain(t)
        seedDevices(t, j3, listOf(row(leaver, DeviceAccountState.SUSPENDED), row(leaver, DeviceAccountState.SUSPENDED, model = "iPad")), status = MobileDeviceScanStatus.PARTIAL)
        hook.afterScan(t, jobs.find(t, j3)!!)
        assertThat(open(t, FindingKind.DEVICE_ON_LEAVER).single().details).containsEntry("devices", 2).containsEntry("atLeast", true)
        assertThat(open(t, FindingKind.DEVICE_COMPROMISED).map { it.subjectId }).containsExactly(ann)
        assertThat(reviews(t).single { it.subjectId == leaver }.explanation).contains("at least 2 phones or tablets (Pixel 8, iPad)")

        // Review M-1 (ruling 1030): a full read where the leaver's device status and ann's flag are not known resolves neither.
        val j3b = scanAgain(t)
        seedDevices(t, j3b, listOf(row(leaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.UNKNOWN), row(ann, compromised = DeviceCompromised.UNKNOWN, model = "Galaxy S9"), row(ben)))
        hook.afterScan(t, jobs.find(t, j3b)!!)
        assertThat(open(t, FindingKind.DEVICE_ON_LEAVER)).hasSize(1)
        assertThat(open(t, FindingKind.DEVICE_COMPROMISED)).hasSize(1)

        // Review I-1 (ruling 1029): a full read in which no device matched a seat resolves nothing.
        val j3c = scanAgain(t)
        seedDevices(t, j3c, emptyList(), unmatched = 4)
        hook.afterScan(t, jobs.find(t, j3c)!!)
        assertThat(open(t, FindingKind.DEVICE_ON_LEAVER)).hasSize(1)
        assertThat(open(t, FindingKind.DEVICE_COMPROMISED)).hasSize(1)

        // Re-review R-1 (ruling 1038): ann's Galaxy is fixed and her iPhone reads "Undetected": a phone of another model cannot
        // hold the compromised finding open. The leaver's device is wiped. Both resolve, and their reviews go with them.
        val j4 = scanAgain(t)
        seedDevices(t, j4, listOf(
            row(leaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.WIPED), row(ann, model = "Galaxy S9"),
            row(ann, compromised = DeviceCompromised.UNKNOWN, model = "iPhone 15", type = com.licencereclaim.google.DeviceType.IOS),
        ))
        hook.afterScan(t, jobs.find(t, j4)!!)
        assertThat(open(t, FindingKind.DEVICE_ON_LEAVER)).isEmpty()
        assertThat(open(t, FindingKind.DEVICE_COMPROMISED)).isEmpty()
        assertThat(reviews(t)).isEmpty()
    }
}
