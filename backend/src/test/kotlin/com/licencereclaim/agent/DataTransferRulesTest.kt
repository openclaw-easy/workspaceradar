package com.licencereclaim.agent

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.agent.DataTransferRules.AppCheck
import com.licencereclaim.agent.DataTransferRules.FreshParty
import com.licencereclaim.agent.DataTransferRules.ListCheck
import com.licencereclaim.agent.DataTransferRules.Party
import com.licencereclaim.agent.DataTransferRules.TransferStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class DataTransferRulesTest {
    private val t0 = Instant.parse("2026-11-21T10:00:00Z")

    @Test
    fun `the request asks for every Drive file, and the calendar only when ticked, in Google's documented shape`() {
        val body = ObjectMapper().writeValueAsString(DataTransferRules.requestBody("111", "222", DataTransferRules.applications(includeCalendar = true)))
        assertThat(body).isEqualTo(
            """{"oldOwnerUserId":"111","newOwnerUserId":"222","applicationDataTransfers":[""" +
                """{"applicationId":"55656082996","applicationTransferParams":[{"key":"PRIVACY_LEVEL","value":["PRIVATE","SHARED"]}]},""" +
                """{"applicationId":"435070579839","applicationTransferParams":[{"key":"RELEASE_RESOURCES","value":["TRUE"]}]}]}""",
        )
        assertThat(DataTransferRules.applications(includeCalendar = false).map { it.applicationId }).containsExactly(DataTransferRules.DRIVE_APP_ID)
    }

    @Test
    fun `only Google's own completed is done, and an unknown status is never final`() {
        assertThat(DataTransferRules.statusOf("completed")).isEqualTo(TransferStatus.COMPLETED)
        assertThat(DataTransferRules.statusOf("COMPLETED")).isEqualTo(TransferStatus.COMPLETED)
        assertThat(DataTransferRules.statusOf("failed")).isEqualTo(TransferStatus.FAILED)
        assertThat(DataTransferRules.statusOf("inProgress")).isEqualTo(TransferStatus.IN_PROGRESS)
        assertThat(DataTransferRules.statusOf("IN_PROGRESS")).isEqualTo(TransferStatus.IN_PROGRESS)
        assertThat(DataTransferRules.statusOf("new")).isEqualTo(TransferStatus.REQUESTED)
        assertThat(DataTransferRules.statusOf("pending")).isEqualTo(TransferStatus.REQUESTED)
        assertThat(DataTransferRules.statusOf("done")).isEqualTo(TransferStatus.UNRECOGNISED)
        assertThat(DataTransferRules.statusOf(null)).isEqualTo(TransferStatus.UNRECOGNISED)
        assertThat(TransferStatus.entries.filter { it.final }).containsExactlyInAnyOrder(TransferStatus.COMPLETED, TransferStatus.FAILED, TransferStatus.NOT_SENT)
    }

    @Test
    fun `a transfer is parsed defensively, with numeric or string application ids`() {
        val p = DataTransferRules.parseTransfer(
            """{"id":"T1","oldOwnerUserId":"111","newOwnerUserId":"222","overallTransferStatusCode":"inProgress","requestTime":"2026-11-21T10:00:01.000Z",
               "applicationDataTransfers":[{"applicationId":55656082996,"applicationTransferStatus":"completed"},{"applicationId":"435070579839"}]}""",
        )!!
        assertThat(p.id).isEqualTo("T1")
        assertThat(p.status).isEqualTo(TransferStatus.IN_PROGRESS)
        assertThat(p.apps).containsEntry("55656082996", "completed").containsEntry("435070579839", null)
        assertThat(p.requestTime).isEqualTo(Instant.parse("2026-11-21T10:00:01Z"))
        assertThat(DataTransferRules.parseTransfer("""{"requestTime":"yesterday"}""")!!.requestTime).isNull()
        assertThat(DataTransferRules.parseTransfer("[1]")).isNull()
        assertThat(DataTransferRules.parseTransfer("not json")).isNull()
        assertThat(DataTransferRules.parseTransfer(null)).isNull()
    }

    @Test
    fun `the list check sends nothing while any transfer from the leaver is unfinished or unknown, or more than a page exists`() {
        assertThat(DataTransferRules.listCheck(200, """{"kind":"admin#datatransfer#dataTransfersList"}""")).isEqualTo(ListCheck.CLEAR)
        assertThat(DataTransferRules.listCheck(200, """{"dataTransfers":[{"overallTransferStatusCode":"completed"},{"overallTransferStatusCode":"failed"}]}""")).isEqualTo(ListCheck.CLEAR)
        assertThat(DataTransferRules.listCheck(200, """{"dataTransfers":[{"overallTransferStatusCode":"inProgress"}]}""")).isEqualTo(ListCheck.IN_PROGRESS)
        assertThat(DataTransferRules.listCheck(200, """{"dataTransfers":[{"overallTransferStatusCode":"something"}]}""")).isEqualTo(ListCheck.IN_PROGRESS)
        assertThat(DataTransferRules.listCheck(200, """{"dataTransfers":[],"nextPageToken":"p2"}""")).isEqualTo(ListCheck.TOO_MANY)
        assertThat(DataTransferRules.listCheck(200, """{"dataTransfers":{}}""")).isEqualTo(ListCheck.UNREADABLE)
        assertThat(DataTransferRules.listCheck(403, """{"error":{}}""")).isEqualTo(ListCheck.UNREADABLE)
        assertThat(DataTransferRules.listCheck(200, "<html>")).isEqualTo(ListCheck.UNREADABLE)
    }

    @Test
    fun `the applications check needs Drive, and Calendar only when asked for`() {
        val both = """{"applications":[{"id":"55656082996","name":"Drive and Docs"},{"id":435070579839,"name":"Calendar"}]}"""
        val driveOnly = """{"applications":[{"id":"55656082996"}]}"""
        assertThat(DataTransferRules.appCheck(200, both, includeCalendar = true)).isEqualTo(AppCheck.OK)
        assertThat(DataTransferRules.appCheck(200, driveOnly, includeCalendar = false)).isEqualTo(AppCheck.OK)
        assertThat(DataTransferRules.appCheck(200, driveOnly, includeCalendar = true)).isEqualTo(AppCheck.CALENDAR_MISSING)
        assertThat(DataTransferRules.appCheck(200, """{"applications":[{"id":"810260081642"}]}""", includeCalendar = false)).isEqualTo(AppCheck.DRIVE_MISSING)
        assertThat(DataTransferRules.appCheck(200, "{}", includeCalendar = false)).isEqualTo(AppCheck.DRIVE_MISSING)
        assertThat(DataTransferRules.appCheck(500, both, includeCalendar = false)).isEqualTo(AppCheck.UNREADABLE)
        assertThat(DataTransferRules.appCheck(200, "nope", includeCalendar = false)).isEqualTo(AppCheck.UNREADABLE)
    }

    @Test
    fun `the leaver must still be suspended and the recipient active, both under the chosen address`() {
        fun u(email: String = "a@x.test", suspended: Boolean? = true, archived: Boolean? = null) =
            """{"id":"1","primaryEmail":"$email"${suspended?.let { ",\"suspended\":$it" } ?: ""}${archived?.let { ",\"archived\":$it" } ?: ""}}"""
        assertThat(DataTransferRules.party(Party.SOURCE, 200, u(), "A@x.test ")).isEqualTo(FreshParty.FINE)
        assertThat(DataTransferRules.party(Party.SOURCE, 200, u(suspended = false), "a@x.test")).isEqualTo(FreshParty.SOURCE_NOT_SUSPENDED)
        assertThat(DataTransferRules.party(Party.SOURCE, 200, u(suspended = null), "a@x.test")).isEqualTo(FreshParty.UNREADABLE)
        assertThat(DataTransferRules.party(Party.SOURCE, 200, u(email = "b@x.test"), "a@x.test")).isEqualTo(FreshParty.ADDRESS_CHANGED)
        assertThat(DataTransferRules.party(Party.SOURCE, 404, null, "a@x.test")).isEqualTo(FreshParty.GONE)
        assertThat(DataTransferRules.party(Party.SOURCE, 503, null, "a@x.test")).isEqualTo(FreshParty.UNREADABLE)
        assertThat(DataTransferRules.party(Party.RECIPIENT, 200, u(suspended = false), "a@x.test")).isEqualTo(FreshParty.FINE)
        assertThat(DataTransferRules.party(Party.RECIPIENT, 200, u(suspended = false, archived = false), "a@x.test")).isEqualTo(FreshParty.FINE)
        assertThat(DataTransferRules.party(Party.RECIPIENT, 200, u(suspended = true), "a@x.test")).isEqualTo(FreshParty.RECIPIENT_NOT_ACTIVE)
        assertThat(DataTransferRules.party(Party.RECIPIENT, 200, u(suspended = false, archived = true), "a@x.test")).isEqualTo(FreshParty.RECIPIENT_NOT_ACTIVE)
        assertThat(DataTransferRules.party(Party.RECIPIENT, 200, """{"suspended":false}""", "a@x.test")).isEqualTo(FreshParty.UNREADABLE)
    }

    @Test
    fun `the status is asked often at first, then less, then not at all after 14 days`() {
        assertThat(DataTransferRules.nextCheck(t0, t0.plusSeconds(60))).isEqualTo(t0.plusSeconds(60).plus(Duration.ofMinutes(5)))
        assertThat(DataTransferRules.nextCheck(t0, t0.plus(Duration.ofHours(3)))).isEqualTo(t0.plus(Duration.ofHours(3)).plus(Duration.ofMinutes(30)))
        assertThat(DataTransferRules.nextCheck(t0, t0.plus(Duration.ofDays(3)))).isEqualTo(t0.plus(Duration.ofDays(3)).plus(Duration.ofHours(6)))
        assertThat(DataTransferRules.nextCheck(t0, t0.plus(Duration.ofDays(14)))).isNull()
    }

    @Test
    fun `an unknown outcome is settled only by a transfer to the same recipient requested since the claim`() {
        val page = DataTransferRules.parseList(
            """{"dataTransfers":[
                 {"id":"old","newOwnerUserId":"222","requestTime":"2026-11-20T10:00:00Z","overallTransferStatusCode":"completed"},
                 {"id":"other","newOwnerUserId":"333","requestTime":"2026-11-21T10:01:00Z"},
                 {"id":"undated","newOwnerUserId":"222"},
                 {"id":"ours","newOwnerUserId":"222","requestTime":"2026-11-21T09:58:00Z","overallTransferStatusCode":"new"}]}""",
        )!!
        assertThat(DataTransferRules.settledBy(page, "222", t0)?.id).isEqualTo("ours")
        assertThat(DataTransferRules.settledBy(page, "444", t0)).isNull()
        assertThat(DataTransferRules.settledBy(page, "222", t0.plus(Duration.ofMinutes(10)))).isNull()
    }
}
