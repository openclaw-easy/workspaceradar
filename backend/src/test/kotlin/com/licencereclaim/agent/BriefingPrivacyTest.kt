package com.licencereclaim.agent

import com.fasterxml.jackson.databind.ObjectMapper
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

class BriefingPrivacyTest {

    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-")

    @Test
    fun `serialised facts hold no address, no seat id and no name field`() {
        val tenant = UUID.randomUUID()
        val seat = UUID.randomUUID()
        val findingId = UUID.randomUUID()
        val now = Instant.parse("2026-10-21T06:00:00Z")
        val dirty = mapOf("email" to "jane.doe@example.test", "seatId" to seat.toString(), "daysInactive" to 94, "orgUnit" to "/Sales")
        val f = Finding(
            id = findingId, tenantId = tenant, kind = FindingKind.DORMANT_SEAT, subjectType = SubjectType.SEAT, subjectId = seat, skuId = "std",
            key = "k", monthlyMinor = 1380, currency = Currency.EUR, provenance = PriceProvenance.LIST_PRICE_ESTIMATE, confidence = Confidence.HIGH,
            details = dirty, firstSeenAt = now, lastSeenAt = now, firstScanJobId = UUID.randomUUID(), lastScanJobId = UUID.randomUUID(),
            resolvedAt = null, resolvedByScanJobId = null, adminState = AdminState.OPEN, snoozedUntil = null, ignoreReason = null,
        )
        val p = Proposal(
            id = UUID.randomUUID(), tenantId = tenant, kind = ProposalKind.RELEASE_LICENCE, subjectType = SubjectType.SEAT, subjectId = seat, skuId = "std",
            key = "pk", findingIds = listOf(findingId), monthlyMinor = 1380, currency = Currency.EUR, provenance = PriceProvenance.LIST_PRICE_ESTIMATE,
            realisable = Realisable.NOW, explanation = "jane.doe@example.test is idle", reviewUrl = null, state = ProposalState.PROPOSED,
            createdVia = CreatedVia.RULES, createdAt = now, expiresAt = now.plusSeconds(86400), decidedAt = null, decidedBy = null,
            decidedVia = null, declineReason = null, snoozedUntil = null, doneDeclaredAt = null,
        )
        val facts = BriefingFactsBuilder.build(BriefingInputs(
            primaryDomain = "example.test", planType = PlanType.FLEXIBLE, renewalDate = LocalDate.of(2026, 12, 1),
            summary = SavingsSummary(Currency.EUR, Money(1380, Currency.EUR), null, null, PlanType.FLEXIBLE, 1, 0, 0, 0, 5,
                mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to Money(1380, Currency.EUR))),
            scanStartedAt = now, thresholdDays = 60, zone = ZoneId.of("UTC"), openFindings = listOf(f), openProposals = listOf(p),
            skuNames = mapOf("std" to "Business Standard"), createdThisScan = listOf(f), latestChange = null,
            today = LocalDate.of(2026, 10, 28), sample = false,
        ))

        val json = ObjectMapper().findAndRegisterModules().writeValueAsString(facts)

        assertThat(facts.proposals.single().daysInactive).isEqualTo(94)
        assertThat(json).doesNotContain("jane.doe").doesNotContain("/Sales")
        assertThat(json.replace("example.test", "")).doesNotContain("@")
        listOf("email", "seatId", "subjectId", "orgUnit").forEach { assertThat(json).doesNotContain("\"$it\"") }
        assertThat(json).contains("\"id\":\"${facts.proposals.single().id}\"")
        assertThat(json.replace(Regex("\"id\":\"[0-9a-f-]{36}\""), "")).doesNotContainPattern(uuid.pattern)
    }

    @Test
    fun `the admin log part is counts, flags and a date, never a name, address, app name or setting value`() {
        val facts = BriefingFixtures.priced().copy(adminLog = BriefingAdminLog(
            autoLicensing = 1, emailMonitors = 1, adminGrants = 2, apiClientsDelegated = 1, appsInstalled = 1, appSettings = 3, apps = 2,
            since = LocalDate.of(2026, 11, 12), incomplete = true, adminAccessRead = true,
        ))
        val json = ObjectMapper().findAndRegisterModules().writeValueAsString(facts.adminLog)
        assertThat(json).doesNotContain("@")
        assertThat(ObjectMapper().readTree(json).fieldNames().asSequence().toSet()).containsExactlyInAnyOrder(
            "autoLicensing", "emailMonitors", "mailboxExports", "adminGrants", "apiClientsDelegated", "twoSvOff", "signInSettings", "appsInstalled",
            "suspended", "deleted", "transfers", "appSettings", "apps", "since", "firstLook", "incomplete", "adminAccessRead", "unreadWhole", "empty",
        )
    }

    @Test
    fun `Google's account warnings part is counts, flags and a date, never an address`() {
        val facts = BriefingFixtures.priced().copy(flagged = BriefingFlagged(
            passwordLeak = 1, hijacked = 1, spam = 1, otherDisabled = 1, govAttack = 1, suspicious = 2, suspiciousSession = 1,
            since = LocalDate.of(2026, 11, 12), incomplete = true,
        ))
        val json = ObjectMapper().findAndRegisterModules().writeValueAsString(facts)
        assertThat(json).doesNotContain("@")
        assertThat(ObjectMapper().readTree(json)["flagged"].fieldNames().asSequence().toSet()).containsExactlyInAnyOrder(
            "passwordLeak", "hijacked", "spam", "otherDisabled", "govAttack", "suspicious", "suspiciousSession", "since", "firstLook", "incomplete", "empty",
        )
        assertThat(BriefingTemplate.flaggedLead(facts.flagged)).doesNotContain("@")
    }

    @Test
    fun `the scheduled part is counts, dates, SKU names and proposal ids, never an address or a seat id`() {
        val now = Instant.parse("2026-12-14T06:00:00Z")
        val seat = UUID.randomUUID()
        val zone = ZoneId.of("Europe/Berlin")
        val s = Schedule(LocalDate.of(2026, 12, 15), zone, Instant.parse("2026-12-15T05:00:00Z"), Instant.parse("2026-12-18T05:00:00Z"), PlanType.FLEXIBLE, null, now)
        val p = Proposal(
            id = UUID.randomUUID(), tenantId = UUID.randomUUID(), kind = ProposalKind.RELEASE_LICENCE, subjectType = SubjectType.SEAT, subjectId = seat, skuId = "std",
            key = "pk", findingIds = emptyList(), monthlyMinor = 1380, currency = Currency.EUR, provenance = PriceProvenance.LIST_PRICE_ESTIMATE,
            realisable = Realisable.NOW, explanation = "jane.doe@example.test is idle", reviewUrl = null, state = ProposalState.APPROVED,
            createdVia = CreatedVia.RULES, createdAt = now, expiresAt = now.plusSeconds(86400 * 30), decidedAt = now, decidedBy = "jane.admin@example.test",
            decidedVia = DecisionChannel.APP, declineReason = null, snoozedUntil = null, doneDeclaredAt = null, schedule = s,
        )
        val scheduled = BriefingFactsBuilder.scheduled(listOf(p), now, mapOf("std" to "Business Standard"))
        val json = ObjectMapper().findAndRegisterModules().writeValueAsString(scheduled)
        assertThat(json).doesNotContain("jane").doesNotContain(seat.toString()).doesNotContain("@")
        assertThat(json).contains("\"id\":\"${p.id}\"").contains("Business Standard")
        assertThat(json.replace(Regex("\"id\":\"[0-9a-f-]{36}\""), "")).doesNotContainPattern(uuid.pattern)
        assertThat(BriefingTemplate.scheduledLead(scheduled)).doesNotContain("@")
    }

    @Test
    fun `the Drive part is counts, flags, a date and product names, never an address, an outside domain or a file`() {
        val facts = BriefingFixtures.priced().copy(drive = BriefingDrive(
            public = 1, published = 1, link = 2, outside = 3, outsideDomains = 2, members = 1, since = LocalDate.of(2026, 11, 12),
            incomplete = true, silentSkus = listOf("Google Workspace Business Starter"), unreadSkus = listOf("Google Workspace Business Plus"),
        ))
        val json = ObjectMapper().findAndRegisterModules().writeValueAsString(facts)
        assertThat(json.replace("example.test", "")).doesNotContain("@").doesNotContain(".example").doesNotContain("gmail")
        assertThat(ObjectMapper().readTree(json)["drive"].fieldNames().asSequence().toSet()).containsExactlyInAnyOrder(
            "public", "published", "link", "outside", "outsideDomains", "members", "since", "firstLook", "incomplete", "silentSkus", "unreadSkus",
            "unreadWhole", "empty",
        )
        assertThat(BriefingTemplate.driveLead(facts.drive)).doesNotContain("@")
        // A message queued before the field reads as before: no part.
        val old = ObjectMapper().findAndRegisterModules().registerModule(com.fasterxml.jackson.module.kotlin.KotlinModule.Builder().build())
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .readValue(json.replace(Regex(",\\s*\"drive\":\\{[^}]*\\}"), ""), BriefingFacts::class.java)
        assertThat(old.drive).isEqualTo(BriefingDrive.NONE)
    }
}
