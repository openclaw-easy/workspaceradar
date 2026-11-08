/** Agent test support: DTOs with sensible defaults. */
import type { ActionDto, HomeDto, ProfileDto, ProposalDto, RoutineDto } from "../api/types";

export function proposalDto(over: Partial<ProposalDto> = {}): ProposalDto {
  return {
    id: "p1",
    kind: "RELEASE_LICENCE",
    subjectType: "SEAT",
    seatId: "seat-1",
    primaryEmail: "alex@example.com",
    skuId: "1010020027",
    skuName: "Business Standard",
    monthlyMinor: 1440,
    currency: "EUR",
    provenance: "ADMIN_DECLARED",
    realisable: "NOW",
    explanation: "No activity for 94 days. Releasing the licence stops the charge.",
    reviewUrl: null,
    state: "PROPOSED",
    createdVia: "RULES",
    createdAt: "2026-10-26T07:00:00Z",
    expiresAt: "2026-11-09T07:00:00Z",
    daysInactive: 94,
    findingIds: ["f1"],
    snoozedUntil: null,
    decidedAt: null,
    decidedBy: null,
    declineReason: null,
    holdReason: null,
    latestAction: null,
    undoOfActionId: null,
    withdrawable: over.state === "APPROVED" && over.holdReason !== "UNKNOWN_OUTCOME",
    ...over,
  };
}

export function actionDto(over: Partial<ActionDto> = {}): ActionDto {
  return {
    id: "a1",
    proposalId: "p1",
    kind: "RELEASE_LICENCE",
    seatId: "seat-1",
    primaryEmail: "alex@example.com",
    skuId: "1010020027",
    skuName: "Business Standard",
    monthlyMinor: 1440,
    currency: "EUR",
    outcome: "DONE",
    reason: null,
    approvedBy: "admin@example.com",
    approvedAt: "2026-10-30T09:00:00Z",
    startedAt: "2026-10-30T09:00:01Z",
    finishedAt: "2026-10-30T09:00:02Z",
    undoable: true,
    undoOfActionId: null,
    undoneByActionId: null,
    precheck: null,
    write: null,
    ...over,
  };
}

export function routineDto(over: Partial<RoutineDto> = {}): RoutineDto {
  return {
    kind: "WEEKLY_BRIEFING",
    enabled: false,
    recipient: null,
    lastRunAt: null,
    available: true,
    unavailableReason: null,
    nextRunAt: null,
    firstSendSoon: false,
    enabledVia: "APP",
    enabledAt: null,
    ...over,
  };
}

export function homeDto(over: Partial<HomeDto> = {}): HomeDto {
  return {
    enabled: true,
    actionsEnabled: false,
    agentName: "Radar",
    namesInEmail: false,
    timeZone: "Europe/Berlin",
    jobId: "job-1",
    scanStatus: "COMPLETE",
    scanOn: "2026-10-26",
    scanAgeDays: 2,
    stale: false,
    lead: {
      headline: "Four seats are idle",
      text: "You're paying 54.00 EUR a month for 4 seats with no activity in 90 days.",
      writtenBy: "TEMPLATE",
    },
    number: {
      count: 4,
      monthlyMinor: 5400,
      currency: "EUR",
      unpricedCount: 0,
      estimated: false,
      ignoredCount: 0,
      realisableNowMinor: 5400,
      realisableAtRenewalMinor: null,
      planType: "FLEXIBLE",
      renewalDate: null,
      thresholdDays: 90,
    },
    coverageNote: null,
    proposals: [proposalDto()],
    proposalCount: 1,
    releaseCount: 1,
    openReleaseCount: over.releaseCount ?? 1,
    releaseMonthlyMinor: 1440,
    releaseEstimated: false,
    currency: "EUR",
    changes: [],
    watch: [],
    findingCounts: {},
    routines: [routineDto()],
    sampleSentAt: null,
    recentActions: [],
    canSuspend: false,
    ...over,
  };
}

export function profileDto(over: Partial<ProfileDto> = {}): ProfileDto {
  return {
    answered: false,
    skus: [
      { skuId: "1010020027", name: "Business Standard", count: 12 },
      { skuId: "1010020028", name: "Business Plus", count: 3 },
    ],
    seats: 16,
    notJudged: 1,
    adminRoles: 3,
    soleSuperAdmin: true,
    planType: "UNKNOWN",
    renewalDate: null,
    idleSeats: [],
    ...over,
  };
}
