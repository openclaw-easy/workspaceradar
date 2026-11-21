package com.licencereclaim.agent

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Alert center spec §5.2-§5.3, rulings 910, 911: the `ALERT_CENTER` part, template only, counts only, and every other part as it was. */
class BriefingAlertsTest {
    private val since = LocalDate.of(2026, 11, 14)
    private val some = BriefingAlerts(alerts = 3, types = 2, high = 1, since = since)
    private val links = BriefingEmail.Links("https://app.test/home", { "https://app.test/p/$it" }, "https://app.test/u", "https://app.test/settings")

    @Test
    fun `the lead says how many, of how many types, how many high, since the date`() {
        assertThat(BriefingTemplate.alertsLead(some)).isEqualTo(
            "In Google's alert center since 14 November 2026: 3 new alerts of 2 types, 1 of high severity. Open the alert center in the Admin console for the details.",
        )
        assertThat(BriefingTemplate.alertsLead(BriefingAlerts(alerts = 1, types = 1, since = since))).isEqualTo(
            "In Google's alert center since 14 November 2026: 1 new alert. Open the alert center in the Admin console for the details.",
        )
    }

    @Test
    fun `a first look and a partial read say so`() {
        assertThat(BriefingTemplate.alertsLead(BriefingAlerts(alerts = 2, types = 1, firstLook = true, partial = true))).isEqualTo(
            "In Google's alert center in the 30 days before this scan: at least 2 new alerts. Open the alert center in the Admin console for " +
                "the details. Part of the alert list could not be read on this scan, so there may be more.",
        )
    }

    @Test
    fun `the part sits between DRIVE_SHARING and PROPOSE, only with something to say, and is the template's alone`() {
        assertThat(BriefingPart.entries.indexOf(BriefingPart.ALERT_CENTER)).isEqualTo(BriefingPart.entries.indexOf(BriefingPart.DRIVE_SHARING) + 1)
        assertThat(BriefingPart.entries.indexOf(BriefingPart.PROPOSE)).isEqualTo(BriefingPart.entries.indexOf(BriefingPart.ALERT_CENTER) + 1)
        val f = BriefingFixtures.everything().copy(alerts = some)
        assertThat(f.parts()).containsSubsequence(BriefingPart.ALERT_CENTER, BriefingPart.PROPOSE)
        assertThat(BriefingFixtures.everything().copy(alerts = BriefingAlerts(unreadWhole = true, since = since)).parts()).doesNotContain(BriefingPart.ALERT_CENTER)
        assertThat(BriefingPart.ALERT_CENTER).isNotIn(BriefingTemplate.MODEL_PARTS)
        assertThat(f.stable().alerts).isEqualTo(BriefingAlerts.NONE)
        val model = BriefingText("h", mapOf(BriefingPart.ALERT_CENTER to "model words"))
        assertThat(BriefingTemplate.complete(f, model).leads[BriefingPart.ALERT_CENTER]).isEqualTo(BriefingTemplate.alertsLead(some))
    }

    @Test
    fun `every other part, the headline and the email are byte for byte what they were without it`() {
        for (base in listOf(BriefingFixtures.everything(), BriefingFixtures.priced(), BriefingFixtures.proposeOnly(), BriefingFixtures.changesOnly())) {
            val with = base.copy(alerts = some)
            val before = BriefingTemplate.write(base)
            val after = BriefingTemplate.write(with)
            assertThat(after.headline).isEqualTo(before.headline)
            assertThat(after.leads - BriefingPart.ALERT_CENTER).isEqualTo(before.leads)
            val plain = BriefingEmail.render(base, before, emptyMap(), links, "Radar", "a@x.test").text
            val alerts = BriefingEmail.render(with, after, emptyMap(), links, "Radar", "a@x.test").text
            assertThat(alerts.replace(BriefingTemplate.alertsLead(some) + "\n\n", "")).isEqualTo(plain)
        }
    }

    @Test
    fun `alone it has its own headline, a change email names it, and it is worth sending`() {
        val f = BriefingFixtures.empty().copy(alerts = some)
        assertThat(BriefingTemplate.write(f).headline).isEqualTo("Google's alerts on example.test")
        assertThat(BriefingEmail.subject(f, BriefingTemplate.write(f).headline, RoutineKind.CHANGES)).isEqualTo("What changed on example.test: Google's alerts")
        assertThat(BriefingTemplate.write(f.copy(drive = BriefingDrive(public = 1))).headline).describedAs("after the Drive part, as the lead order is").isEqualTo("Files shared outside example.test")
        assertThat(ChangesRoutine.worthSending(f, findingsMoved = false)).isTrue()
    }

    @Test
    fun `a read not available is said under the coverage note, and the email names nobody`() {
        val unread = BriefingFixtures.priced().copy(alerts = BriefingAlerts(unreadWhole = true))
        val text = BriefingEmail.render(unread, BriefingTemplate.write(unread), emptyMap(), links, "Radar", "a@x.test").text
        assertThat(text).contains("Google's alert center was not available on this scan.\n\n")
        val withSome = BriefingFixtures.priced().copy(alerts = some)
        assertThat(BriefingEmail.render(withSome, BriefingTemplate.write(withSome), emptyMap(), links, "Radar", "a@x.test").text.replace("a@x.test", "")).doesNotContain("@")
    }

    @Test
    fun `the facts are counts, flags and a date, and a message queued before the field reads as none`() {
        val json = ObjectMapper().findAndRegisterModules().writeValueAsString(BriefingFixtures.priced().copy(alerts = some))
        assertThat(ObjectMapper().readTree(json)["alerts"].fieldNames().asSequence().toSet()).containsExactlyInAnyOrder(
            "alerts", "types", "high", "since", "firstLook", "partial", "unreadWhole", "empty",
        )
        val old = ObjectMapper().findAndRegisterModules().registerModule(com.fasterxml.jackson.module.kotlin.KotlinModule.Builder().build())
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .readValue(json.replace(Regex(",\\s*\"alerts\":\\{[^}]*\\}"), ""), BriefingFacts::class.java)
        assertThat(old.alerts).isEqualTo(BriefingAlerts.NONE)
    }

    @Test
    fun `a week with the part is never quiet`() {
        val previous = Instant.parse("2026-10-14T06:00:00Z")
        fun facts(alerts: BriefingAlerts) = BriefingFactsBuilder.build(
            BriefingInputs(
                primaryDomain = "example.test", planType = com.licencereclaim.savings.PlanType.FLEXIBLE, renewalDate = null,
                summary = com.licencereclaim.savings.SavingsSummary(com.licencereclaim.money.Currency.EUR, com.licencereclaim.money.Money(1380, com.licencereclaim.money.Currency.EUR), null, null, com.licencereclaim.savings.PlanType.FLEXIBLE, 1, 0, 0, 0, 5, emptyMap()),
                scanStartedAt = Instant.parse("2026-10-21T06:00:00Z"), thresholdDays = 90, zone = ZoneId.of("UTC"), openFindings = emptyList(),
                openProposals = emptyList(), skuNames = emptyMap(), createdThisScan = emptyList(), latestChange = null, today = LocalDate.of(2026, 10, 21),
                sample = false, previousBriefingAt = previous, alerts = alerts,
            ),
        )
        assertThat(facts(BriefingAlerts.NONE).quiet).isTrue()
        assertThat(facts(some).quiet).isFalse()
        assertThat(facts(some).alerts).isEqualTo(some)
    }
}
