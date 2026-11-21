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
        assertThat(TransferStatus.entries.filter { it.final }).containsExactlyInAnyOrder(
            TransferStatus.COMPLETED, TransferStatus.FAILED, TransferStatus.NOT_SENT, TransferStatus.REFUSED, TransferStatus.NOT_LISTED, TransferStatus.UNRESOLVED,
        )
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
        assertThat(DataTransferRules.party(Party.SOURCE, 200, u(archived = true), "a@x.test")).describedAs("N-6").isEqualTo(FreshParty.SOURCE_ARCHIVED)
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

    @Test
    fun `overall completed is done only when every requested application agrees (ruling 1090)`() {
        val both = DataTransferRules.applicationIds(includeCalendar = true)
        fun t(drive: String?, cal: String?) = DataTransferRules.parseTransfer(
            """{"overallTransferStatusCode":"completed","applicationDataTransfers":[""" +
                listOfNotNull(drive?.let { """{"applicationId":"55656082996","applicationTransferStatus":"$it"}""" }, cal?.let { """{"applicationId":"435070579839","applicationTransferStatus":"$it"}""" }).joinToString(",") + "]}",
        )!!
        assertThat(t("completed", "completed").statusFor(both)).isEqualTo(TransferStatus.COMPLETED)
        assertThat(t(null, null).statusFor(both)).describedAs("absent statuses do not disagree").isEqualTo(TransferStatus.COMPLETED)
        assertThat(t("completed", "failed").statusFor(both)).isEqualTo(TransferStatus.UNRECOGNISED)
        assertThat(t("completed", "failed").statusFor(DataTransferRules.applicationIds(false))).describedAs("not asked for").isEqualTo(TransferStatus.COMPLETED)
        assertThat(DataTransferRules.parseTransfer("""{"overallTransferStatusCode":"inProgress"}""")!!.statusFor(both)).isEqualTo(TransferStatus.IN_PROGRESS)
    }

    @Test
    fun `a settled list is not listed only when it is whole and dates every transfer to the recipient, and known ids are not ours (rulings 1066, 1091)`() {
        fun page(json: String) = DataTransferRules.parseList(json)!!
        val dated = page("""{"dataTransfers":[{"id":"x","newOwnerUserId":"222","requestTime":"2026-11-20T10:00:00Z"}]}""")
        assertThat(DataTransferRules.settle(dated, "222", t0)).isEqualTo(DataTransferRules.Settlement.NotListed)
        assertThat(DataTransferRules.settle(page("""{"dataTransfers":[{"id":"x","newOwnerUserId":"222"}]}"""), "222", t0)).isEqualTo(DataTransferRules.Settlement.Undecided)
        assertThat(DataTransferRules.settle(page("""{"dataTransfers":[],"nextPageToken":"n"}"""), "222", t0)).isEqualTo(DataTransferRules.Settlement.Undecided)
        val recent = page("""{"dataTransfers":[{"id":"mine","newOwnerUserId":"222","requestTime":"2026-11-21T10:00:30Z"}]}""")
        assertThat(DataTransferRules.settle(recent, "222", t0)).isInstanceOf(DataTransferRules.Settlement.Found::class.java)
        assertThat(DataTransferRules.settle(recent, "222", t0, knownIds = setOf("mine"))).describedAs("N-7").isEqualTo(DataTransferRules.Settlement.NotListed)
    }

    @Test
    fun `a final transfer, or an unknown one whose reads ended, no longer blocks another (ruling 1088)`() {
        val now = t0.plus(Duration.ofDays(1))
        assertThat(DataTransferRules.blocksAnother(TransferStatus.IN_PROGRESS, t0, t0, now)).isTrue()
        assertThat(DataTransferRules.blocksAnother(TransferStatus.UNRECOGNISED, t0, t0, now)).isTrue()
        assertThat(DataTransferRules.blocksAnother(TransferStatus.UNRECOGNISED, null, t0, now)).isFalse()
        assertThat(DataTransferRules.blocksAnother(TransferStatus.REFUSED, null, t0, now)).isFalse()
        assertThat(DataTransferRules.blocksAnother(TransferStatus.WAITING, null, t0, now)).isTrue()
        // Ruling 1100 (R-1): every unfinished status stops blocking at 14 days, whatever it says.
        for (s in listOf(TransferStatus.WAITING, TransferStatus.REQUESTED, TransferStatus.IN_PROGRESS, TransferStatus.UNCONFIRMED, TransferStatus.UNRECOGNISED)) {
            assertThat(DataTransferRules.blocksAnother(s, t0, t0, t0.plus(DataTransferRules.UNRESOLVED_AFTER))).describedAs("$s at 14 days").isFalse()
            assertThat(DataTransferRules.blocksAnother(s, t0, t0, t0.plus(DataTransferRules.UNRESOLVED_AFTER).minusSeconds(1))).describedAs("$s just before").isTrue()
        }
        assertThat(TransferStatus.UNRESOLVED.final).isTrue()
    }
}
