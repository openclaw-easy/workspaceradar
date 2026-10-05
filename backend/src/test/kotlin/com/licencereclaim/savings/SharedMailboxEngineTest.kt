package com.licencereclaim.savings

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

class SharedMailboxEngineTest {

    private val engine = SharedMailboxEngine()
    private val received = SharedMailboxEngine.RECEIVED
    private val driveCreated = SharedMailboxEngine.DRIVE_CREATED
    private val chatSent = SharedMailboxEngine.CHAT_SENT

    private fun seat(
        email: String,
        state: DormancyState = DormancyState.ACTIVE,
        suspended: Boolean = false,
        activeOn: Set<String> = setOf(received),
        fetched: Set<String> = setOf(received, driveCreated, chatSent),
        price: Long? = 1360,
    ) = MailboxSeat(
        seatId = UUID.nameUUIDFromBytes(email.toByteArray()),
        primaryEmail = email,
        state = state,
        suspended = suspended,
        signalsFetched = fetched,
        signalsActive = activeOn,
        monthlyMinor = price,
        provenance = if (price == null) PriceProvenance.UNPRICED else PriceProvenance.LIST_PRICE_ESTIMATE,
    )

    @Test
    fun `a role address that receives mail but creates nothing looks like a shared mailbox`() {
        val r = engine.find(listOf(seat("info@example.com"), seat("anna.becker@example.com")), PlanType.FLEXIBLE)

        assertThat(r.candidates.map { it.primaryEmail }).containsExactly("info@example.com")
        assertThat(r.monthlyMinor).isEqualTo(1360)
    }

    @Test
    fun `role words in English and German, with a suffix, count -- 'admin' does not`() {
        val emails = listOf("office@x.de", "Kontakt@x.de", "buchhaltung@x.de", "sales-de@x.de", "support2@x.de", "admin@x.de", "infos.max@x.de")
        val r = engine.find(emails.map { seat(it) }, PlanType.FLEXIBLE)

        assertThat(r.candidates.map { it.primaryEmail })
            .containsExactlyInAnyOrder("office@x.de", "Kontakt@x.de", "buchhaltung@x.de", "sales-de@x.de", "support2@x.de")
    }

    @Test
    fun `creating Drive files or sending Chat messages means a person uses it`() {
        val r = engine.find(
            listOf(seat("info@x.de", activeOn = setOf(received, driveCreated)), seat("sales@x.de", activeOn = setOf(received, chatSent))),
            PlanType.FLEXIBLE,
        )
        assertThat(r.candidates).isEmpty()
    }

    @Test
    fun `a role address that receives no mail is not a mailbox in use -- dormancy covers it`() {
        assertThat(engine.find(listOf(seat("info@x.de", activeOn = emptySet())), PlanType.FLEXIBLE).candidates).isEmpty()
    }

    @Test
    fun `dormant, unknown and suspended seats are left to the idle-seat figure, never counted twice`() {
        val r = engine.find(
            listOf(seat("info@x.de", state = DormancyState.DORMANT), seat("office@x.de", state = DormancyState.UNKNOWN), seat("sales@x.de", suspended = true)),
            PlanType.FLEXIBLE,
        )
        assertThat(r.candidates).isEmpty()
    }

    @Test
    fun `without a Drive or Chat reading there is no evidence that nobody works in it`() {
        assertThat(engine.find(listOf(seat("info@x.de", fetched = setOf(received))), PlanType.FLEXIBLE).candidates).isEmpty()
    }

    @Test
    fun `an unpriced licence is listed but adds no money, and none priced is no figure`() {
        val r = engine.find(listOf(seat("info@x.de", price = null)), PlanType.ANNUAL_COMMITMENT)

        assertThat(r.candidates).hasSize(1)
        assertThat(r.monthlyMinor).isNull()
        assertThat(r.unpricedCount).isEqualTo(1)
        assertThat(r.realisation).isEqualTo(com.licencereclaim.history.BankedRealisation.AT_RENEWAL)
    }

    @Test
    fun `candidates come most expensive first, then by address`() {
        val r = engine.find(listOf(seat("office@x.de", price = 680), seat("info@x.de", price = 2110), seat("hello@x.de", price = 680)), PlanType.FLEXIBLE)

        assertThat(r.candidates.map { it.primaryEmail }).containsExactly("info@x.de", "hello@x.de", "office@x.de")
        assertThat(r.byProvenance[PriceProvenance.LIST_PRICE_ESTIMATE]).isEqualTo(3470)
    }
}
