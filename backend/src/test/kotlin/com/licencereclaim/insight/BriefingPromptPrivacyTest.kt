package com.licencereclaim.insight

import com.licencereclaim.agent.BriefingFactsBuilder
import com.licencereclaim.agent.BriefingInputs
import com.licencereclaim.agent.AdminState
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsSummary
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class BriefingPromptPrivacyTest {
    @Test fun `the briefing request carries no email, no details field and no seat id`() {
        val seat = UUID.randomUUID()
        val now = Instant.parse("2026-10-21T06:00:00Z")
        val f = Finding(
            id = UUID.randomUUID(), tenantId = UUID.randomUUID(), kind = FindingKind.DORMANT_SEAT, subjectType = SubjectType.SEAT, subjectId = seat, skuId = "std",
            key = "k", monthlyMinor = 1380, currency = Currency.EUR, provenance = PriceProvenance.LIST_PRICE_ESTIMATE, confidence = Confidence.HIGH,
            details = mapOf("email" to "jane.doe@example.test", "seatId" to seat.toString(), "daysInactive" to 94, "orgUnit" to "/Sales"),
            firstSeenAt = now, lastSeenAt = now, firstScanJobId = UUID.randomUUID(), lastScanJobId = UUID.randomUUID(),
            resolvedAt = null, resolvedByScanJobId = null, adminState = AdminState.OPEN, snoozedUntil = null, ignoreReason = null,
        )
        val facts = BriefingFactsBuilder.build(BriefingInputs(
            primaryDomain = "example.test", planType = PlanType.FLEXIBLE, renewalDate = LocalDate.of(2026, 12, 1),
            summary = SavingsSummary(Currency.EUR, Money(1380, Currency.EUR), null, null, PlanType.FLEXIBLE, 1, 0, 0, 0, 5,
                mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to Money(1380, Currency.EUR))),
            scanStartedAt = now, thresholdDays = 60, zone = ZoneId.of("UTC"), openFindings = listOf(f), openProposals = emptyList(),
            skuNames = mapOf("std" to "Business Standard"), createdThisScan = listOf(f), latestChange = null,
            today = LocalDate.of(2026, 10, 28), sample = false,
        ))
        val user = BriefingPrompt.userMessage(facts)
        assertThat(user).contains("\"parts\"").doesNotContain("jane.doe").doesNotContain("/Sales").doesNotContain(seat.toString())
        assertThat(user.replace("example.test", "")).doesNotContain("@")
        assertThat(user).doesNotContain("\"details\"")
        assertThat(BriefingPrompt.SYSTEM + user).doesNotContain("jane.doe")
    }
}
