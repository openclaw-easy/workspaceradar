/**
 * TypeScript mirrors of every DTO served under `/api/v1/**` -- read from
 * `backend/src/main/kotlin/com/licencereclaim/api/dto/*.kt` directly rather than guessed, per
 * the Task 20 dispatch note ("the code is the truth").
 *
 * The load-bearing rule throughout this file: **where the Kotlin type is nullable, the
 * TypeScript type is nullable.** Widening a `Money?` to `Money` here is how a `null` -- "not
 * computed" -- silently becomes a rendered zero three screens later (see `src/format/money.ts`).
 * Every field below carries `| null` exactly where its Kotlin counterpart carries `?`, no more
 * and no less.
 */

// ---------------------------------------------------------------------------
// Enums (Kotlin `enum class`, serialised by Jackson as their bare name)
// ---------------------------------------------------------------------------

/** money/Money.kt: `enum class Currency { EUR, USD, GBP }` */
export type Currency = "EUR" | "USD" | "GBP";

/** dormancy/DormancyModel.kt: `enum class DormancyState { DORMANT, ACTIVE, UNKNOWN }` */
export type DormancyState = "DORMANT" | "ACTIVE" | "UNKNOWN";

/** dormancy/DormancyModel.kt: `enum class Confidence { HIGH, DEGRADED }` */
export type Confidence = "HIGH" | "DEGRADED";

/** persistence/ScanJobRepository.kt: `enum class ScanStatus { QUEUED, ROSTER_READY, COMPLETE, PARTIAL, FAILED }` */
export type ScanStatus = "QUEUED" | "ROSTER_READY" | "COMPLETE" | "PARTIAL" | "FAILED";

/** pricing/PricingModel.kt: `enum class PriceProvenance { ADMIN_DECLARED, LIST_PRICE_ESTIMATE, UNPRICED }` */
export type PriceProvenance = "ADMIN_DECLARED" | "LIST_PRICE_ESTIMATE" | "UNPRICED";

/** savings/SavingsModel.kt: `enum class PlanType { FLEXIBLE, ANNUAL_COMMITMENT, UNKNOWN }` */
export type PlanType = "FLEXIBLE" | "ANNUAL_COMMITMENT" | "UNKNOWN";

// ---------------------------------------------------------------------------
// MoneyDto.kt
// ---------------------------------------------------------------------------

/**
 * `MoneyDto(minorUnits: Long, currency: Currency)` -- money on the wire, and the only shape it
 * is ever allowed to take: integer minor units plus an explicit currency. Never a decimal
 * number, never a formatted string. A `Money`-typed field in a DTO below is `Money | null`
 * exactly where the Kotlin field is `MoneyDto?`.
 */
export interface Money {
  minorUnits: number;
  currency: Currency;
}

// ---------------------------------------------------------------------------
// ScanDto.kt
// ---------------------------------------------------------------------------

/** `POST /api/v1/scans` request body. */
export interface ScanCreateRequestDto {
  thresholdDays?: number | null;
  /** Opts out of scan reuse and always starts a fresh scan. Absent means false, so a caller
   *  that knows nothing about this flag gets the quota-safe behaviour. */
  force?: boolean;
}

/** `POST /api/v1/scans` response body -- 202 Accepted.
 *
 *  `reused` is true when the backend handed back a scan this tenant already had rather than
 *  starting a new one (see `ScanJobRepository.reusableJob`). The status code is 202 either
 *  way and the polling contract is identical, so a caller may ignore it -- but it is the
 *  difference between "we just scanned your domain" and "this is your scan from earlier",
 *  and the UI must not imply the first when the second is true. */
export interface ScanCreatedDto {
  jobId: string;
  reused: boolean;
}

/** `GET /api/v1/scans`: the scan to look at when none may be started. Null: this domain has no scan. */
export interface LatestScanDto {
  jobId: string | null;
}

/** `GET /api/v1/scans/{id}` -- status, stage, snapshot date, confidence. */
export interface ScanStatusDto {
  jobId: string;
  status: ScanStatus;
  thresholdDays: number;
  snapshotDate: string | null;
  seatCount: number | null;
  committedMonthly: Money | null;
  unpricedSeatCount: number | null;
  degradedVerdictCount: number;
  errorCode: string | null;
}

// ---------------------------------------------------------------------------
// SavingsDto.kt
// ---------------------------------------------------------------------------

/**
 * `GET /api/v1/scans/{id}/savings` -- the headline figure and its provenance breakdown. Carries
 * no unqualified money field: `realisableNow` and `realisableAtRenewal` are both qualified by
 * realisability, and both nullable -- see the Kotlin KDoc on `SavingsDto.notYetComputed`: a
 * `null` here must never be rendered as "EUR 0.00 saved".
 */
export interface SavingsDto {
  jobId: string;
  status: ScanStatus;
  snapshotDate: string | null;
  currency: Currency;
  realisableNow: Money | null;
  realisableAtRenewal: Money | null;
  renewalDate: string | null;
  planType: PlanType;
  dormantSeatCount: number;
  unpricedDormantSeatCount: number;
  suspendedDormantSeatCount: number;
  unknownSeatCount: number;
  activeSeatCount: number;
  byProvenance: Partial<Record<PriceProvenance, Money>>;
  degradedVerdictCount: number;
  pricedAt: string | null;
  /**
   * Seats this scan judged ACTIVE, with a real activity signal behind that verdict, whose
   * `lastLoginTime` alone would have put them outside the window -- i.e. seats a last-login
   * tool would have told the admin to reclaim.
   *
   * The only figure on this screen that is not money, and the only one that says what the
   * product's method is actually *for*. Zero is a legitimate answer and renders nothing.
   */
  lastLoginMisleadingCount: number;
}

/** Body for the 409 a `FAILED` job's savings request gets instead of a `SavingsDto`. */
export interface ScanFailedDto {
  jobId: string;
  status: ScanStatus;
  errorCode: string | null;
}

// ---------------------------------------------------------------------------
// SeatDto.kt
// ---------------------------------------------------------------------------

/**
 * One row of `GET /api/v1/scans/{id}/seats`. `monthlyLicenceCost` is present only when this
 * seat's licences resolved to a single, priced total -- `null` for an ACTIVE/UNKNOWN seat, which
 * has no `savings_line` row at all. Deliberately not framed as a saving here: whether it can
 * actually be released this month depends on the envelope's `planType`, not this row.
 */
export interface SeatDto {
  seatId: string;
  primaryEmail: string;
  orgUnitPath: string;
  state: DormancyState;
  confidence: Confidence;
  suspended: boolean;
  daysInactive: number | null;
  lastActivityAt: string | null;
  skuIds: string[];
  monthlyLicenceCost: Money | null;
  provenance: PriceProvenance | null;
  unpricedSkuCount: number;
  /** True for a seat the dashboard's last-login divergence count includes. Computed by the same
   *  backend predicate as that count, so a filtered list of these seats always has exactly as
   *  many rows as the dashboard sentence claims. */
  lastLoginMisleading: boolean;
  /** Plain-language reason for the verdict, from a template (never AI) -- AI insights spec §2.1. */
  why: string;
  /** A projection (AI insights spec §2.2), never a verdict; never part of a savings figure. */
  atRisk: AtRiskDto | null;
  /** Licence first seen 30+ days ago on a seat with no recorded activity at all (AI insights
   *  spec §2.3). */
  neverUsed: boolean;
  /** Spec 2026-11-19 §2: licensed, unsuspended, Google says nobody ever completed a first sign-in, and no use. */
  neverSignedIn: boolean;
}

/** A projection (AI insights spec §2.2), never a verdict; never part of a savings figure. */
export interface AtRiskDto {
  projectedDormantOn: string;
  beforeRenewal: boolean;
}

/** Paginated response envelope for `GET /api/v1/scans/{id}/seats`. `page` is 0-based. */
export interface SeatPageDto {
  jobId: string;
  status: ScanStatus;
  snapshotDate: string | null;
  degradedVerdictCount: number;
  planType: PlanType;
  renewalDate: string | null;
  page: number;
  size: number;
  totalCount: number;
  seats: SeatDto[];
  /** Archived users this scan did not judge (audit B6). */
  archivedSkippedCount: number;
  /** Google's own product name for each SKU id on this page. */
  skuNames: Record<string, string>;
  /** Spec 2026-11-19 §3: the add-on licences of the seats on this page, by seat id. */
  addOns?: Record<string, AddOnChipDto[]>;
  /** False: this scan could not read add-ons at all ("could not check", never none). */
  addOnsRead?: boolean | null;
  /** Products this scan could not read, by name. */
  addOnsUnread?: string[];
  archivedAccounts?: InventoryAccountDto[];
  vaultFormerEmployees?: InventoryAccountDto[];
  leavers?: LeaverDto[];
  /** Ruling 260: the leaver checklist could not be built right now; `leavers` is then empty and is not "no leavers". */
  leaversUnavailable?: boolean;
  /**
   * Mobile devices spec §1 (ruling 1018): phones and tablets per seat on this page, only seats with one or more, only when the
   * read is on and this scan read them. Absent is never "none".
   */
  devices?: Record<string, number>;
  /** The device read's state on this scan (`READ`, `PARTIAL`, ...); null or absent with the read off or not run. */
  devicesRead?: string | null;
}

export type LeaverStepStatus = "SEEN" | "NOT_SEEN" | "UNKNOWN" | "INFO";

export interface LeaverSummaryDto {
  seen: number;
  total: number;
  unknown: number;
  logRead: boolean;
}

export interface LeaverStepDto {
  step: string;
  title: string;
  status: LeaverStepStatus;
  lines: string[];
  links: { label: string; url: string }[];
}

/** Spec 2026-11-19 (admin log) §3: one leaver's offboarding steps as Google's admin log shows them. */
export interface LeaverDto {
  seatId: string;
  email: string;
  kind: "SUSPENDED" | "GONE";
  summary: LeaverSummaryDto;
  steps: LeaverStepDto[];
  /** Data transfer spec §7.2: absent while the feature is off for the tenant, and on a deleted leaver. */
  dataTransfer?: LeaverTransferDto;
}

/** `agent/DataTransferRules.kt`: where a transfer stands, as Radar says it. Only COMPLETED is done, on Google's own word. */
export type TransferStatus =
  | "WAITING"
  | "REQUESTED"
  | "IN_PROGRESS"
  | "COMPLETED"
  | "FAILED"
  | "NOT_SENT"
  | "REFUSED"
  | "NOT_LISTED"
  | "UNCONFIRMED"
  | "UNRECOGNISED"
  | "UNRESOLVED";

/** One transfer (`api/dto/DataTransferDto.kt`): Google's own codes beside Radar's status. */
export interface TransferDto {
  proposalId: string;
  seatId: string;
  recipientSeatId: string;
  recipientEmail: string | null;
  includeCalendar: boolean;
  status: TransferStatus;
  googleStatus: string | null;
  driveStatus: string | null;
  calendarStatus: string | null;
  approvedBy: string | null;
  approvedAt: string | null;
  requestedAt: string | null;
  checkedAt: string | null;
  finishedAt: string | null;
  actionId: string | null;
  holdReason: HoldReason | null;
  withdrawable: boolean;
  /** The action's reason when it did not go through (`HTTP_400`, `SOURCE_NOT_SUSPENDED`, ...). */
  reason?: string | null;
  /** When an approval that has not reached Google lapses; absent once it ran. */
  expiresAt?: string | null;
  /** Not over, and its status cannot be read for want of the Data Transfer permission. */
  needsGrant?: boolean;
}

/** A suspended leaver's transfer on the checklist: whether one can be approved now, and the newest one. */
export interface LeaverTransferDto {
  offer: boolean;
  latest?: TransferDto;
}

/** `GET /api/v1/agent/transfers/options?seatId=`. */
export interface TransferOptionsDto {
  unavailable: string | null;
  recipients: { seatId: string; email: string }[];
  needsGrant: boolean;
  paid: boolean;
}

/** `POST /api/v1/agent/transfers`'s answer. */
export interface TransferApprovalDto {
  transfer: TransferDto;
  grantUrl: string | null;
}

/** Spec 2026-11-19 §3: one add-on licence a seat holds. */
export interface AddOnChipDto {
  productId: string;
  skuId: string;
  skuName: string;
  monthlyCost: Money | null;
  provenance: PriceProvenance;
  /** What it is to the agent: an INVENTORY licence (AppSheet Core, Archived User, ...) is never asked to be priced. */
  treatment: AddOnTreatment;
}

export type AddOnTreatment = "RELEASABLE" | "REVIEW" | "INVENTORY";

/** An archived account with its Archived User SKU, or a Vault Former Employee seat: inventory only. */
export interface InventoryAccountDto {
  seatId: string;
  email: string;
  skuName: string;
}

/**
 * One activity signal read from one fetched report, as `GET /api/v1/seats/{id}/signals` serves
 * it. `lastActiveAt` null means the report covered this seat and showed no interaction. This
 * type only ever appears inside a `SampledDateDto` whose `fetched` is `true`.
 */
export interface SignalDto {
  signalKey: string;
  lastActiveAt: string | null;
}

/**
 * One date `GET /api/v1/seats/{id}/signals` sampled for this seat. `fetched`/`signals` are
 * deliberately two different SHAPES for "never fetched" (fetched=false, signals=[]) versus
 * "fetched, no interaction shown" (fetched=true, every signal's lastActiveAt null) -- see the
 * Kotlin KDoc: "absence of data is not absence of activity". Do not collapse these into a
 * sentinel; render off `fetched`, never off `signals.length === 0` alone.
 *
 * `partial`: fetched, but Google flagged the report as only partly landed. Its activity happened;
 * a signal with no activity on it may simply not have landed, so it is never shown as "no activity".
 */
export interface SampledDateDto {
  reportDate: string;
  fetched: boolean;
  signals: SignalDto[];
  partial: boolean;
}

/**
 * `GET /api/v1/seats/{id}/signals` -- the full per-seat evidence trail behind one verdict.
 * `sampledDates` is ordered oldest to newest.
 */
export interface SeatSignalsDto {
  seatId: string;
  jobId: string;
  primaryEmail: string;
  state: DormancyState;
  confidence: Confidence;
  daysInactive: number | null;
  lastActivityAt: string | null;
  determiningSignal: string | null;
  sampledDates: SampledDateDto[];
  /** False when this scan's usage reads could not include the mail-app keys (IMAP, POP, web). */
  mailAppSignalsRead: boolean;
  /** The plain-language "why" behind [state], built with the per-app detail line. */
  why: string;
}

// ---------------------------------------------------------------------------
// EvidenceDto.kt
// ---------------------------------------------------------------------------

/**
 * One row of a job's evidence bundle -- a raw request/response Google returned for one call. `api` "dns" (spec
 * 2026-11-20 §3.3) is a public DNS lookup, not a Google call: its `httpStatus` is 0 and means nothing.
 */
export interface EvidenceRowDto {
  id: string;
  api: string;
  endpoint: string;
  requestParams: unknown;
  responseBody: unknown;
  httpStatus: number;
  fetchedAt: string;
}

/**
 * `GET /api/v1/seats/{id}/evidence` -- the job's evidence bundle, paginated. `jobId` is `null`,
 * and `rows` empty, when this seat has never been judged by any scan yet.
 */
export interface JobEvidenceDto {
  seatId: string;
  jobId: string | null;
  page: number;
  size: number;
  totalCount: number;
  rows: EvidenceRowDto[];
  /** True when `rows` are only the Google responses that name this seat (the default); false
   *  for `?scope=job`, the whole scan's bundle. */
  scopedToSeat: boolean;
}

// ---------------------------------------------------------------------------
// SessionDto.kt
// ---------------------------------------------------------------------------

/**
 * `GET /api/v1/session` -- the current admin, tenant and plan. `adminEmail` is null only in the
 * narrow window between tenant provisioning and the credential row landing.
 */
export interface SessionDto {
  tenantId: string;
  adminEmail: string | null;
  primaryDomain: string;
  currency: Currency;
  planType: PlanType;
  renewalDate: string | null;
  /** Whether the agent (Home, Activity, briefings) is switched on for this deployment. */
  agentEnabled: boolean;
  /** Whether the app may suspend users: off until Google has verified `admin.directory.user`. */
  suspensionsEnabled: boolean;
  /** Settings audit spec §4.2: whether Security offers the settings, org-unit and admin-role reads to this tenant.
   *  Absent from a server older than the feature, which reads as off. */
  securityReadsEnabled?: boolean;
  /** Drive sharing spec §7.2: whether Security shows "Files shared outside your domain" (`DRIVE_SHARING_ENABLED`).
   *  Absent from a server older than the feature, which reads as off. */
  driveSharingEnabled?: boolean;
  /** Token log spec §5: whether Security shows "App requests and recent access changes" (`TOKEN_LOG_ENABLED`).
   *  Absent from a server older than the feature, which reads as off. */
  tokenLogEnabled?: boolean;
  /** Alert center spec §5: whether Security shows "Google's alerts" and offers its permission (`ALERT_CENTER_ENABLED`).
   *  Absent from a server older than the feature, which reads as off. */
  alertCenterEnabled?: boolean;
  /** Mobile devices spec §6: whether Security shows "Phones and tablets" and People its count (`MOBILE_DEVICES_ENABLED`).
   *  Absent from a server older than the feature, which reads as off. */
  mobileDevicesEnabled?: boolean;
  /** Groups audit spec §5: whether Security shows "Groups" and its grant (`GROUPS_AUDIT_ENABLED` or its preview list).
   *  Absent from a server older than the feature, which reads as off. */
  groupsAuditEnabled?: boolean;
  /** The agent's persona name; null while it is switched off. */
  agentName: string | null;
}

// ---------------------------------------------------------------------------
// SettingsDto.kt
// ---------------------------------------------------------------------------

/** `PUT /api/v1/tenant/plan` request body -- the admin's declared plan. */
export interface PlanUpdateRequestDto {
  planType: PlanType;
  renewalDate: string | null;
}

/** `PUT /api/v1/tenant/prices/{skuId}` request body -- a rate the admin told us they actually pay. */
/** `PUT /api/v1/tenant/currency`: the currency the tenant's Google invoice is in. */
export interface CurrencyUpdateRequestDto {
  currency: Currency;
}

export interface PriceOverrideRequestDto {
  monthlyPriceMinor: number;
  currency: Currency;
}

/** `GET /api/v1/tenant/prices`: every SKU the domain holds, with the price each is costed at. A
 *  declared price wins over the list price; both null means unpriced, never zero. */
export interface TenantPricesDto {
  currency: Currency;
  skus: TenantSkuPriceDto[];
}

export interface TenantSkuPriceDto {
  skuId: string;
  /** Google's own product name. */
  skuName: string;
  seatCount: number;
  listPrice: Money | null;
  declaredPrice: Money | null;
  /** Seats the admin says they pay for (from their invoice); null when not declared. */
  committedSeats: number | null;
  /** False for an add-on: the server takes no seat count for it (ruling 184, amended). Absent means true. */
  seatsDeclarable?: boolean;
  /** Ruling 228: an Archived User SKU offered for pricing only. Absent means false. */
  archivedUserOption?: boolean;
  /** Ruling 274: false for a licence listed only for its declared rate or an open add-on finding. Absent means true. */
  seenOnLatestScan?: boolean;
  notSeen?: "PRODUCT_UNREAD" | "NOT_HELD" | null;
  /** Ruling 292: the add-on product's name, for the not-seen line. */
  productName?: string | null;
}

/** Whether an unassigned licence costs money: until renewal (annual), never (Flexible), unknown. */
export type UnassignedRealisation = "AT_RENEWAL" | "NOT_BILLED" | "DEPENDS_ON_PLAN";

export interface UnassignedLineDto {
  skuId: string;
  skuName: string;
  committed: number;
  assigned: number;
  unassigned: number;
  monthlyValue: Money | null;
  provenance: PriceProvenance;
  /** More seats assigned than declared: the declared count is likely out of date. */
  moreAssignedThanDeclared: boolean;
}

/** `GET /api/v1/tenant/unassigned-seats`: licences paid for but assigned to no one. `monthlyValue`
 *  is null whenever no money can honestly be claimed (nothing priced, or a Flexible plan). */
export interface UnassignedSeatsDto {
  realisation: UnassignedRealisation;
  renewalDate: string | null;
  unassignedSeats: number;
  monthlyValue: Money | null;
  unpricedSkuCount: number;
  byProvenance: Partial<Record<PriceProvenance, Money>>;
  lines: UnassignedLineDto[];
}

/** `DELETE /api/v1/tenant` response. `revokedAtGoogle` is false when Google did not confirm the
 *  revocation -- the data is deleted either way, but the admin must then withdraw the app's access
 *  in their Admin console themselves, and the UI has to say so. */
export interface DisconnectResultDto {
  revokedAtGoogle: boolean;
  dataDeleted: boolean;
}

// ---------------------------------------------------------------------------
// AiSeatsDto.kt
// ---------------------------------------------------------------------------

/** Whether there is an AI seat view to show, and if not, why -- see `AiViewState` in Kotlin. */
export type AiViewState = "PENDING" | "NOT_RECORDED" | "UNAVAILABLE" | "READY";

export type AiSeatVerdict = "IN_USE" | "NO_ACTIVITY_IN_APPS" | "NOT_JUDGED";

export type AiNotJudgedReason = "ACTIVITY_UNAVAILABLE" | "ACCOUNT_TOO_NEW" | "FIRST_OBSERVATION" | "ASSIGNED_RECENTLY";

export interface AiSeatDto {
  seatId: string;
  primaryEmail: string;
  skuId: string;
  skuName: string;
  verdict: AiSeatVerdict;
  notJudgedReason: AiNotJudgedReason | null;
  /** Null when the activity log was not read: unknown, not zero. */
  geminiEventCount: number | null;
  lastGeminiActivityAt: string | null;
  /** Null when unpriced -- AI add-ons have no published list price (Rule 3). */
  monthlyCost: Money | null;
  provenance: PriceProvenance;
}

/** `GET /api/v1/scans/{id}/ai-seats`. */
export interface AiSeatsDto {
  jobId: string;
  status: ScanStatus;
  state: AiViewState;
  unavailableReason: string | null;
  activityFetched: boolean | null;
  activityUnavailableReason: string | null;
  windowStart: string | null;
  windowEnd: string | null;
  windowDegraded: boolean;
  seatCount: number;
  inUseCount: number;
  noActivityCount: number;
  notJudgedCount: number;
  noActivityMonthlyCost: Money | null;
  noActivityUnpricedCount: number;
  seats: AiSeatDto[];
}

// ---------------------------------------------------------------------------
// BriefDto.kt (AI insights Phase 1)
// ---------------------------------------------------------------------------

/** insight/BriefModel.kt: `enum class BriefActionKind`. */
export type BriefActionKind =
  | "SUSPENDED_STILL_LICENSED" | "DORMANT_ENABLED" | "UNUSED_AI_ADDONS" | "NEVER_USED_LICENCES"
  | "AT_RISK_BEFORE_RENEWAL" | "ADMINS_WITHOUT_2SV" | "DECLARE_PLAN" | "PRICE_MISSING" | "SCAN_INCOMPLETE";

/** insight/BriefModel.kt: `enum class FigureProvenance`. */
export type FigureProvenance = "MEASURED" | "LIST_PRICE_ESTIMATE" | "ADMIN_DECLARED" | "PROJECTION";

/** A computed figure. The card renders these, never numbers parsed from the AI's text (Rule 9). */
export interface BriefFigure {
  value: number;
  unit: "COUNT" | "MONEY_MONTHLY";
  currency: Currency | null;
  provenance: FigureProvenance;
  display: string;
}

export interface BriefActionDto {
  id: string;
  kind: BriefActionKind;
  title: string;
  body: string;
  figures: BriefFigure[];
  link: { view: string; seatsFilter: string | null } | null;
}

/** `GET /api/v1/scans/{id}/brief`. */
export interface BriefDto {
  jobId: string;
  writtenBy: "AI" | "TEMPLATE";
  headline: string;
  actions: BriefActionDto[];
}

// ---------------------------------------------------------------------------
// HistoryDto.kt
// ---------------------------------------------------------------------------

export type ScanTrigger = "MANUAL" | "SCHEDULED";

export interface HistoryScanDto {
  jobId: string;
  startedAt: string;
  status: ScanStatus;
  trigger: ScanTrigger;
  thresholdDays: number;
}

export interface SeatRefDto {
  seatId: string;
  primaryEmail: string;
}

export interface ReleasedLicenceDto {
  seatId: string;
  primaryEmail: string;
  skuId: string;
  /** Google's product name for `skuId`; null if no kept scan recorded one. */
  skuName: string | null;
  /** What the licence cost at the last scan that saw it on a dormant seat; null when unpriced. */
  monthlyCost: Money | null;
  provenance: PriceProvenance;
  releasedBy: string;
}

export interface ChangeSetDto {
  fromJobId: string;
  toJobId: string;
  fromStartedAt: string;
  toStartedAt: string;
  thresholdChanged: boolean;
  becameDormant: SeatRefDto[];
  returnedToActivity: SeatRefDto[];
  nowCountedActive: SeatRefDto[];
  released: ReleasedLicenceDto[];
}

export interface ReleasedSummaryDto {
  since: string | null;
  count: number;
  monthlyValue: Money | null;
  unpricedCount: number;
  /** `monthlyValue` split by price provenance (audit B5); only priced provenances appear. */
  byProvenance: Partial<Record<PriceProvenance, Money>>;
  items: ReleasedLicenceDto[];
  /** The same releases as money saved, qualified by the declared plan ("savings banked"). */
  banked: BankedSavingsDto;
}

/** When a released licence lowers the bill: now (flexible), at renewal (annual), or unknown. */
export type BankedRealisation = "NOW" | "AT_RENEWAL" | "DEPENDS_ON_PLAN";

/**
 * "Saved with WorkspaceRadar" (backend `history/BankedSavingsCalculator.kt`). `accruedToDate` is
 * an estimate (monthly cost prorated by day) and null whenever it can't be stated honestly:
 * nothing priced, no plan declared, or an annual plan without a renewal date.
 */
export interface BankedSavingsDto {
  realisation: BankedRealisation;
  monthlyValue: Money | null;
  accruedToDate: Money | null;
  /** ISO date: the earliest day a priced release started counting. */
  countingFrom: string | null;
  /** ISO date: on an annual plan, the renewal at which a waiting release starts counting. */
  nextEffectiveOn: string | null;
}

/** `GET /api/v1/history`. */
export interface HistoryDto {
  monitoringEnabled: boolean;
  intervalDays: number;
  nextScanDueAfter: string | null;
  scans: HistoryScanDto[];
  /** Scans that finished with results, complete or partial: what the history compares. */
  finishedScanCount: number;
  latestChange: ChangeSetDto | null;
  released: ReleasedSummaryDto;
  /** Seats whose licence has gone unused since it was first seen (AI insights spec §2.3), from
   *  the latest finished scan; 0 when there is none yet. */
  neverUsedLicenceCount: number;
}

/** `PUT /api/v1/tenant/monitoring` request body. */
export interface MonitoringUpdateRequestDto {
  enabled: boolean;
}

// ---------------------------------------------------------------------------
// RenewalPlanDto.kt
// ---------------------------------------------------------------------------

export type RenewalViewState = "PENDING" | "NOT_ANNUAL" | "NEEDS_RENEWAL_DATE" | "RENEWAL_PASSED" | "READY";

export interface RenewalSeatDto {
  seatId: string;
  primaryEmail: string;
  skuIds: string[];
  monthlyAtRenewal: Money | null;
  provenance: PriceProvenance | null;
  unpricedLicenceCount: number;
  confidence: Confidence;
  daysInactive: number | null;
  suspended: boolean;
  /** Scheduled actions spec §5.5 (ruling 635): the soonest waiting scheduled release of this seat's licences; null or absent when none. */
  scheduledFor?: string | null;
}

/** `GET /api/v1/scans/{id}/renewal-plan`. */
export interface RenewalPlanDto {
  jobId: string;
  status: ScanStatus;
  state: RenewalViewState;
  renewalDate: string | null;
  daysToRenewal: number | null;
  /** Identical to `SavingsDto.realisableAtRenewal` for the same scan. */
  atRenewalTotal: Money | null;
  seats: RenewalSeatDto[];
  listPriceOnAnnualPlan: boolean;
  /** Seats projected to go unused by the renewal date (AI insights spec §2.2). A projection:
   *  deliberately NOT part of `atRenewalTotal`. */
  atRiskBeforeRenewal: AtRiskGroupDto | null;
}

export interface AtRiskSeatDto {
  seatId: string;
  primaryEmail: string;
  projectedDormantOn: string;
  monthly: Money | null;
}

export interface AtRiskGroupDto {
  seatCount: number;
  monthlyTotal: Money | null;
  unpricedLicenceCount: number;
  seats: AtRiskSeatDto[];
  /** Rule 3: `LIST_PRICE_ESTIMATE` when any priced licence in `monthlyTotal` is a list price,
   *  else `ADMIN_DECLARED`; null when there is no total. */
  provenance: PriceProvenance | null;
}

// ---------------------------------------------------------------------------
// HygieneDto.kt
// ---------------------------------------------------------------------------

export type HygieneViewState = "PENDING" | "NOT_RECORDED" | "UNAVAILABLE" | "READY";

/** Seats that are yes, no, and unknown (not reported by Google) for one fact. */
export interface Tally {
  yes: number;
  no: number;
  unknown: number;
}

export interface HygieneSummary {
  seatCount: number;
  twoSvEnrolled: Tally;
  twoSvEnforced: Tally;
  admins: Tally;
  adminsTwoSvEnrolled: Tally;
  strongPassword: Tally;
  passwordLengthCompliant: Tally;
  lessSecureAppsAllowed: Tally;
  seatsWithAuthorizedApps: Tally;
  totalAuthorizedApps: number;
  /** Accounts that cannot sign in: listed, but left out of every tally above (audit B7). */
  suspendedCount: number;
  archivedCount: number;
}

/** Every null is unknown -- not reported -- never "fine". */
export interface SeatHygieneDto {
  seatId: string;
  primaryEmail: string;
  inReport: boolean;
  twoSvEnrolled: boolean | null;
  twoSvEnforced: boolean | null;
  /** The report's role count; null when Google left it out, even for a known admin. */
  adminRoles: number | null;
  /** Holds an admin role: the Directory's own answer, else `adminRoles > 0`, else unknown (null). */
  admin: boolean | null;
  authorizedApps: number | null;
  passwordStrength: "STRONG" | "WEAK" | null;
  passwordStrengthRaw: string | null;
  passwordLengthCompliant: boolean | null;
  lessSecureAppsAllowed: boolean | null;
  suspended: boolean;
  archived: boolean;
  /** Settings audit spec §2: the account's admin roles as described ("Help Desk Admin for /Sales, until 4 December 2026"),
   *  only when the roles were read on this scan; null (or absent) otherwise, never "no role". Adds to [admin], never replaces it. */
  roleNames?: string[] | null;
}

/** `GET /api/v1/scans/{id}/hygiene`. */
export interface HygieneDto {
  jobId: string;
  status: ScanStatus;
  state: HygieneViewState;
  unavailableReason: string | null;
  reportDate: string | null;
  summary: HygieneSummary | null;
  seats: SeatHygieneDto[];
  /** Mail forwarded outside the domain (feature 14); its own state, since it is a separate read.
   *  Absent from a server older than the feature. */
  forwarding?: ForwardingViewDto | null;
  /** Spec 2026-11-20 §1.1: Google accepted the strength keys on this report; false or null, key counts are unknown. */
  strengthRead?: boolean | null;
  /** Spec §1.4, §2.2: the admin-account read, its own state. Absent from an older server. */
  adminAccounts?: AdminAccountsViewDto | null;
  /** Active seats holding an admin role (the Directory's flag); empty unless `state` is READY. */
  admins?: AdminAccountDto[];
  /** Spec §3.3: the primary domain's public mail DNS on this scan. */
  mailDns?: MailDnsDto | null;
  /** Spec §7: Google's list of third-party apps with access to users' data. */
  apps?: AuthorizedAppsDto | null;
}

/** Ruling 453: how an admin account's sign-in is protected. KEY: a passkey or security key is enrolled (not used). */
export type SignInProtection = "KEY" | "TWO_SV_NO_KEY" | "NOT_PROTECTED" | "UNKNOWN";
/** PARTIAL: more sign-ins than Radar reads; a method seen counts, nothing is claimed absent. */
export type SignInState = "READ" | "PARTIAL" | "UNREAD";
export type RecoveryState = "READ" | "UNREAD";

/** The admin-account stage. Over-cap counts: accounts not asked, so unknown, never "not set". */
export interface AdminAccountsViewDto {
  state: HygieneViewState;
  unavailableReason: string | null;
  adminsOverCap: number;
  superAdminsOverCap: number;
}

/**
 * One admin account (spec §1.4, §2.2). `signInState` null: not asked. Recovery is presence only, never a value, and read
 * for super admins only. Every null is unknown, never "none".
 */
export interface AdminAccountDto {
  seatId: string;
  primaryEmail: string;
  superAdmin: boolean | null;
  protection: SignInProtection;
  twoSvProtected: boolean | null;
  passkeysEnrolled: number | null;
  securityKeys: number | null;
  signInState: SignInState | null;
  /** Google's `login_challenge_method` values, verbatim. */
  signInMethods: string[];
  phoneCodeAt: string | null;
  recoveryState: RecoveryState | null;
  recoveryEmailSet: boolean | null;
  recoveryPhoneSet: boolean | null;
}

/** dns/MailDnsStatus.kt. A status null: the look did not run; UNKNOWN: a query with no definite answer. */
export type MxStatus = "GOOGLE" | "OTHER" | "NULL_MX" | "NONE" | "UNKNOWN";
export type SpfStatus = "MULTIPLE" | "PASS_ALL" | "GOOGLE" | "NOT_DIRECT" | "NONE" | "UNKNOWN";
export type DmarcStatus = "MULTIPLE" | "INVALID" | "MONITOR" | "ENFORCED" | "NONE" | "UNKNOWN";
export type DkimStatus = "FOUND" | "EMPTY_KEY" | "NOT_AT_DEFAULT" | "UNKNOWN";
export type MailDnsGap = "MX_NONE" | "SPF_NONE" | "SPF_MULTIPLE" | "SPF_PASS_ALL" | "DMARC_NONE" | "DMARC_MULTIPLE" | "DMARC_INVALID";

export interface MailDnsDto {
  state: HygieneViewState;
  unavailableReason: string | null;
  domain: string | null;
  checkedAt: string | null;
  mx: MxStatus | null;
  spf: SpfStatus | null;
  dmarc: DmarcStatus | null;
  dmarcPolicy: string | null;
  dmarcFoundAt: string | null;
  dkim: DkimStatus | null;
  mxHosts: string[];
  spfRecords: string[];
  dmarcRecords: string[];
  /** Definite failures, in the review's order; empty is "none found", never "all fine" while a status is UNKNOWN. */
  gaps: MailDnsGap[];
  /** The records were too long to keep: the statuses and gaps stand, the records are not shown. Absent on an older server. */
  omitted?: boolean;
}

/** UNREADABLE: a shape Radar cannot count (unknown, never "no apps"); NONE_LISTED only for a present, empty list. */
export type AppsState = "READ" | "NONE_LISTED" | "UNREADABLE" | "UNREAD" | "NOT_READABLE";

export interface AuthorizedAppsDto {
  state: HygieneViewState;
  readState: AppsState | null;
  unavailableReason: string | null;
  reportDate: string | null;
  /** Google listed more than the 500 kept. */
  truncated: boolean;
  apps: AuthorizedAppDto[];
}

/** An app and how many users granted it access; never who. A null name is one Google gives no name for. */
export interface AuthorizedAppDto {
  name: string | null;
  users: number;
}

/** `GET /api/v1/scans/{id}/google-flagged` (spec §4.3). UNAVAILABLE: none of the ten names was read, never "no warnings". */
export interface GoogleFlaggedDto {
  jobId: string;
  state: HygieneViewState;
  unavailableReason: string | null;
  months: number;
  since: string | null;
  /** Some names were not read: the list may be missing some. */
  incomplete: boolean;
  rows: GoogleFlaggedRowDto[];
  /** Admin-log poll spec (2026-11-21) §4.1: Google's warnings the daily read found after this scan; absent when none. */
  sinceScan?: GoogleFlaggedSinceDto;
}

export interface GoogleFlaggedSinceDto {
  checkedAt: string;
  checkedOn: string;
  checkedTime: string;
  incomplete: boolean;
  rows: GoogleFlaggedRowDto[];
  /** A later day's check did not finish: these rows are from the last one that did. */
  latestCheckFailed?: boolean;
}

/** One warning: the day in the tenant's zone, the server's sentence (naming the account as People does), Google's event name. */
export interface GoogleFlaggedRowDto {
  at: string;
  date: string;
  eventName: string;
  sentence: string;
  seatId: string | null;
}

/**
 * drive/DriveSharingView.kt: `enum class DriveSharingState` (Drive sharing spec §3.1). OFF: `DRIVE_SHARING_ENABLED` is off;
 * WAITING: the scan has not finished. REFUSED and UNREAD claim nothing; PARTIAL counts are "at least".
 */
export type DriveSharingState = "READ" | "PARTIAL" | "REFUSED" | "UNREAD" | "OFF" | "WAITING";

/** persistence/DriveSharingRepository.kt: `enum class DriveOwnerKind`. */
export type DriveOwnerKind = "SEAT" | "SHARED_DRIVE" | "UNMATCHED";

/**
 * `GET /api/v1/scans/{id}/drive-sharing` (api/dto/DriveSharingDto.kt, spec §5). No field carries a file's name or id, or a
 * shared drive's name: rows are per owner, with counts, outside domains and dates. `windowStart` and the row dates are
 * `LocalDate`s in the tenant's zone; `notCovered` and `unreadCoverage` are SKU names; `refusedReason` is "403 forbidden".
 */
export interface DriveSharingDto {
  state: DriveSharingState;
  windowStart: string | null;
  rows: DriveOwnerDto[];
  /** What a PARTIAL read could not finish, in words ("changes through folders"). */
  partialKinds: string[];
  /** SKUs whose accounts' own files the log shows nothing of, though they used Drive (SILENT). */
  notCovered: string[];
  /** SKUs that could not be checked on this scan (UNREAD). */
  unreadCoverage: string[];
  /** SKUs nobody on whom used Drive in the window (NO_SIGNAL): "none seen", with that reason (ruling 725). Absent reads as none. */
  noSignal?: string[];
  /** Accounts on no licence the coverage names (none, or a SKU past the 40 kept): never "none" while above zero (ruling 753). Absent reads as 0. */
  uncoveredAccounts?: number;
  refusedReason: string | null;
  /** An open `SETTING_DRIVE_PUBLIC_LINKS` finding, sent only with the security reads on. */
  settingsDriveOpen: boolean;
}

/**
 * One owner. `email`: the seat's address; for SHARED_DRIVE the seat that changed the sharing, null when that was no seat; null for
 * UNMATCHED. `reviewId`: the open `DRIVE_FILES_PUBLIC` review of the row's seat, if any.
 */
export interface DriveOwnerDto {
  kind: DriveOwnerKind;
  seatId: string | null;
  email: string | null;
  publicFiles: number;
  publishedFiles: number;
  linkFiles: number;
  outsideFiles: number;
  viaFolder: number;
  folders: number;
  restrictedAgain: number;
  outsideMembers: number;
  /** The domains files were shared with (OUTSIDE), at most 10, and how many more. Never a member's domain (ruling 726). */
  outsideFileDomains: string[];
  moreFileDomains: number;
  /** The domains of outside people added to shared drives (MEMBER_OUTSIDE), at most 10, and how many more. */
  memberDomains: string[];
  moreMemberDomains: number;
  /** Distinct files open to anyone and not seen restricted again: what the finding tests (ruling 700), and the red border (738). */
  openFiles: number;
  /** `viaFolder` and `folders` over the open files only (ruling 722); Security's notes speak of every file the row counts. */
  openViaFolder: number;
  openFolders: number;
  firstOn: string;
  lastOn: string;
  reviewId: string | null;
}

/** Who turned on forwarding to an outside address (login audit log). UNAVAILABLE is "couldn't
 *  check", never "nobody"; only the destination's domain is held. */
export interface ForwardingViewDto {
  state: HygieneViewState;
  unavailableReason: string | null;
  windowStart: string | null;
  windowEnd: string | null;
  events: ForwardingEventDto[];
}

/** Spec 2026-11-19 (admin log) §1.1 and rulings 233, 234. */
export type AdminLogGroup = "ACCOUNTS" | "OFFBOARDING" | "ADMIN_ACCESS" | "MAIL_ACCESS" | "SIGN_IN" | "APP_ACCESS" | "LICENSING" | "SETTINGS";

export interface AdminLogRowDto {
  at: string;
  /** "09:30" in the tenant's zone, the zone the days are grouped by. */
  time: string;
  group: AdminLogGroup;
  /** Google's event names, verbatim. */
  eventNames: string[];
  sentence: string;
  /** For a settings row, one line per setting. */
  settings: string[];
  automatic: boolean;
  evidenceUrl: string | null;
}

export interface AdminLogDayDto {
  date: string;
  rows: AdminLogRowDto[];
}

/** `GET /api/v1/scans/{id}/admin-log`. UNAVAILABLE: nothing of the log was read, never "no changes". */
export interface AdminLogDto {
  jobId: string;
  state: HygieneViewState;
  unavailableReason: string | null;
  windowEnd: string | null;
  full: boolean;
  unreadGroups: AdminLogGroup[];
  days: AdminLogDayDto[];
  truncated: boolean;
  /** Admin-log poll spec (2026-11-21) §4.1: the daily read's rows after this scan, on the latest scan only; absent when none. */
  sinceScan?: AdminLogSinceDto;
}

/** Spec 2026-11-21 §4.1: the daily read's rows after the scan; no evidence link. `checkedOn`/`checkedTime` in the tenant's zone. */
export interface AdminLogSinceDto {
  checkedAt: string;
  checkedOn: string;
  checkedTime: string;
  unreadGroups: AdminLogGroup[];
  days: AdminLogDayDto[];
  /** More rows than are shown. */
  truncated?: boolean;
  /** A later day's check did not finish: these rows are from the last one that did. */
  latestCheckFailed?: boolean;
}

export interface ForwardingEventDto {
  primaryEmail: string;
  destinationDomain: string;
  turnedOnAt: string;
}

// ---------------------------------------------------------------------------
// SecurityReadDto.kt (settings audit spec 2026-11-20 §1.7, §2, §4.1)
// ---------------------------------------------------------------------------

/** Hidden is a 404 (the gate is off for the tenant). Every other state carries the spec's sentence in `message`. */
export type SettingsAuditState = "OFFER" | "WAITING" | "READ" | "PARTIAL" | "REFUSED" | "FAILED" | "NO_OU_ACCESS";
export type SettingCheckId = "TWO_SV" | "AUTO_FORWARDING" | "MAIL_APPS" | "THIRD_PARTY_APPS" | "DRIVE_SHARING" | "MARKETPLACE";
/** RISKY > UNKNOWN > OK. UNKNOWN is never fine. */
export type SettingVerdict = "OK" | "UNKNOWN" | "RISKY";
export type SettingVerdictSource = "POLICY" | "DEFAULT" | "EVIDENCE" | "NONE";

/** One unit's row of a check; only units holding an active seat (the rest are counted in `emptyUnits`). */
export interface SettingRowDto {
  path: string;
  activeUsers: number;
  verdict: SettingVerdict;
  source: SettingVerdictSource;
  /** The whitelisted reduced values: booleans, enum names, a date, counts. */
  facts: Record<string, string | number | boolean>;
  exceptions: number;
  riskyExceptions: number;
  /** Risky only through a group, licence or other partial rule ("for some people there"). */
  viaException: boolean;
  unknownReason: string | null;
}

export interface SettingCheckDto {
  id: SettingCheckId;
  name: string;
  consoleUrl: string;
  /** False: one of the check's types was not read on this scan; `rows` is empty. */
  read: boolean;
  unreadMessage: string | null;
  rows: SettingRowDto[];
  emptyUnits: number;
  /** The open REVIEW of the check's finding, if any. */
  proposalId: string | null;
}

export interface MissingScopeDto {
  scope: string;
  sentence: string;
}

/** `GET /api/v1/security/settings`. */
export interface SettingsAuditDto {
  state: SettingsAuditState;
  message: string | null;
  jobId: string | null;
  scanStartedAt: string | null;
  checks: SettingCheckDto[];
  missingScopes: MissingScopeDto[];
  /** Set when a grant would add something. Read as a yes/no only: the button always goes to the app's own grant address. */
  grantUrl: string | null;
}

/** OFFER: no read scope held (the settings section asks); NOT_ALLOWED: the read grant was made without the roles scope. */
export type RolesState = "OFFER" | "NOT_ALLOWED" | "WAITING" | "READ" | "REFUSED" | "FAILED";
export type AssigneeKind = "SEAT" | "GROUP" | "UNMATCHED";

export interface RoleAssignmentDto {
  roleName: string;
  /** Null when `roles.list` did not name the role. */
  superAdmin: boolean | null;
  assigneeKind: AssigneeKind;
  /** The seat's address; "a group" or "an account Radar has no record of" otherwise. */
  assignee: string;
  seatId: string | null;
  /** The unit's path; null for the whole domain. */
  scopePath: string | null;
  conditional: boolean;
  expiresOn: string | null;
  /** The whole assignment in words ("Help Desk Admin for /Sales, until 4 December 2026"). */
  description: string;
}

/** `GET /api/v1/security/roles`: every assignment, groups and unmatched accounts included. */
export interface RolesDto {
  state: RolesState;
  message: string | null;
  jobId: string | null;
  assignments: RoleAssignmentDto[];
  /** Distinct groups holding an admin role (the Batch 2 review; members are never known to Radar). */
  groupCount: number;
  grantUrl: string | null;
}

// ---------------------------------------------------------------------------
// EditionFitDto.kt (feature 15)
// ---------------------------------------------------------------------------

export type BusinessEdition = "STARTER" | "STANDARD" | "PLUS";
export type EditionCaveat = "NO_MEET_RECORDING" | "MEETINGS_OVER_100" | "MEETINGS_OVER_150" | "NO_NOISE_CANCELLATION";

/** `GET /api/v1/scans/{id}/edition-fit`: is the whole domain on a bigger edition than it needs?
 *  Unknown storage or Vault is NOT_JUDGED, never a fit. */
export interface EditionFitDto {
  jobId: string;
  state: "RECOMMENDED" | "FITS_CURRENT" | "NOT_JUDGED" | "NOT_APPLICABLE" | "PENDING" | "NOT_RECORDED";
  reason: string | null;
  current: BusinessEdition | null;
  target: BusinessEdition | null;
  seats: number;
  /** Seats the saving is over: [seats] less the idle and shared-mailbox seats already counted in
   *  their own figures, so the edition figure adds to them (2026-10-10 audit). */
  keptSeats: number;
  usedMb: number | null;
  targetPoolMb: number | null;
  storageReportDate: string | null;
  vaultUsed: boolean | null;
  monthlySaving: Money | null;
  provenance: PriceProvenance | null;
  realisation: BankedRealisation;
  renewalDate: string | null;
  caveats: EditionCaveat[];
  /** Spec 2026-11-20 §6: Home's storage line; null while the scan runs, absent from an older server. */
  storagePressure?: StoragePressureDto | null;
}

/** google/GoogleModel.kt `ReadState`. */
export type ReadState = "READ" | "UNREAD" | "NOT_READABLE";

/**
 * Google's count of users by storage quota used, and the domain's pool. `bandsState` null: not recorded. A band is null
 * when unknown, and every band is null unless READ: never 0. `usedMb`/`poolMb` both set (one Business edition) or both null.
 */
export interface StoragePressureDto {
  bandsState: ReadState | null;
  bandsReportDate: string | null;
  usersQuotaLt50: number | null;
  usersQuota50To80: number | null;
  usersQuotaGe80: number | null;
  usedMb: number | null;
  poolMb: number | null;
}

// ---------------------------------------------------------------------------
// SharedMailboxesDto.kt (feature 16)
// ---------------------------------------------------------------------------

export interface SharedMailboxDto {
  seatId: string;
  primaryEmail: string;
  monthlyCost: Money | null;
  provenance: PriceProvenance;
}

/** `GET /api/v1/scans/{id}/shared-mailboxes`: active paid seats that look like a shared role
 *  inbox. A suggestion, never a verdict; `monthlyValue` null when nothing is priced. */
export interface SharedMailboxesDto {
  jobId: string;
  state: "PENDING" | "READY";
  candidates: SharedMailboxDto[];
  monthlyValue: Money | null;
  unpricedCount: number;
  byProvenance: Partial<Record<PriceProvenance, Money>>;
  realisation: BankedRealisation;
  renewalDate: string | null;
}

// ---------------------------------------------------------------------------
// BillingDto.kt (docs/superpowers/specs/2026-10-10-billing-design.md §4.4)
// ---------------------------------------------------------------------------

export type BillingTier = "SMALL" | "BUSINESS";
export type BillingInterval = "MONTH" | "YEAR";

export interface BillingPriceDto {
  lookupKey: string;
  tier: BillingTier;
  interval: BillingInterval;
  amount: Money;
}

export interface NextPriceDto {
  from: string;
  amount: Money;
  /** The latest scan's count, only when it explains this price. */
  licensedUsers: number | null;
}

/** `GET /api/v1/billing`. Every subscription field is the Stripe object as last fetched. */
export interface BillingDto {
  /** Billing applies to this domain now; false while it is dark. */
  enabled: boolean;
  paid: boolean;
  complimentary: boolean;
  /** The tier the latest finished scan implies; null before one exists. */
  tier: BillingTier | null;
  licensedUsers: number | null;
  /** The tier the current period was billed at. */
  subscribedTier: BillingTier | null;
  /** What the current period was billed at, per interval. */
  subscribedAmount: Money | null;
  /** A price switched for the next period (a size change); null when renewal keeps the price. */
  nextPrice: NextPriceDto | null;
  /** Stripe's subscription status, verbatim. */
  status: string | null;
  interval: BillingInterval | null;
  currentPeriodEnd: string | null;
  cancelAtPeriodEnd: boolean;
  nextFreeScanAt: string | null;
  /** Only while the 30 days' notice runs: the day charges start (`YYYY-MM-DD`). */
  chargesFrom: string | null;
  prices: BillingPriceDto[];
}

export interface CheckoutRequestDto {
  interval: BillingInterval;
}

/** Where the browser goes next: Stripe Checkout or the customer portal. */
export interface RedirectDto {
  url: string;
}

/** A 402: a paid feature, or a used free scan (with the scan to show instead). */
export interface PaymentRequiredDto {
  reason: "PAID_FEATURE" | "FREE_SCAN_USED";
  nextFreeScanAt?: string | null;
  latestJobId?: string | null;
}

// ---------------------------------------------------------------------------
// AgentDto.kt -- everything under /api/v1/agent
// ---------------------------------------------------------------------------

/** agent/AgentModel.kt: `enum class FindingKind`. */
export type FindingKind =
  | "DORMANT_SEAT"
  | "SUSPENDED_STILL_LICENSED"
  | "NEVER_USED_LICENCE"
  | "AT_RISK_BEFORE_RENEWAL"
  | "UNUSED_AI_ADDON"
  | "UNASSIGNED_SEAT"
  | "SHARED_MAILBOX_ON_PAID_SEAT"
  | "EDITION_OVERSIZED"
  | "MAIL_FORWARDED_OUTSIDE"
  | "NO_2SV"
  | "ADMIN_ROLE"
  | "THIRD_PARTY_APP"
  | "NEW_USER"
  | "USER_GONE"
  | "SOLE_SUPER_ADMIN"
  | "SUPER_ADMIN_NOT_SIGNING_IN"
  | "ADDON_ON_IDLE_SEAT"
  | "ADMIN_NO_PASSKEY"
  | "SUPER_ADMIN_NO_RECOVERY"
  | "MAIL_DNS_GAP"
  // Settings audit (spec 2026-11-20 §1.5, §2): only with the security reads on for the tenant.
  | "SETTING_2SV_NOT_ENFORCED"
  | "SETTING_FORWARDING_OUTSIDE"
  | "SETTING_MAIL_APPS_UNUSED"
  | "SETTING_DRIVE_PUBLIC_LINKS"
  | "SETTING_MARKETPLACE_ANY_APP"
  | "ADMIN_ROLE_VIA_GROUP"
  // Drive sharing (spec 2026-11-21 §6.1): only with `DRIVE_SHARING_ENABLED` on for the tenant.
  | "DRIVE_FILES_PUBLIC"
  // Phones and tablets (mobile devices spec 2026-11-21 §5): only with `MOBILE_DEVICES_ENABLED` on for the tenant.
  | "DEVICE_ON_LEAVER"
  | "DEVICE_COMPROMISED"
  // Groups audit (spec 2026-11-21 §4): only with `GROUPS_AUDIT_ENABLED` on for the tenant.
  | "GROUP_OPEN_TO_INTERNET"
  | "GROUP_OUTSIDE_MEMBERS"
  | "GROUP_OWNED_BY_LEAVERS";

/**
 * agent/BriefingFacts.kt: `enum class BriefingPart`, in the email's order. No DTO carries one today; Home's lead is chosen
 * server-side (`AgentController.LEAD_ORDER`, FLAGGED last). FLAGGED (spec 2026-11-20 §4.2) is template-only.
 */
export type BriefingPart = "NUMBER" | "DONE" | "SCHEDULED" | "CHANGES" | "ADMIN_LOG" | "FLAGGED" | "DRIVE_SHARING" | "PROPOSE" | "WATCH";

/** agent/AgentModel.kt: `enum class SubjectType { SEAT, DOMAIN }` */
export type SubjectType = "SEAT" | "DOMAIN";

/** agent/AgentModel.kt: `enum class AdminState { OPEN, SNOOZED, IGNORED }` */
export type AdminState = "OPEN" | "SNOOZED" | "IGNORED";

/** agent/AgentModel.kt: `enum class ProposalKind` */
export type ProposalKind = "RELEASE_LICENCE" | "SUSPEND_USER" | "UNSUSPEND_USER" | "REASSIGN_LICENCE" | "REVIEW" | "TRANSFER_DATA";

/** agent/AgentModel.kt: `enum class ProposalState` */
export type ProposalState =
  | "PROPOSED"
  | "APPROVED"
  | "EXECUTED"
  | "FAILED"
  | "SKIPPED_CHANGED"
  | "DECLINED"
  | "EXPIRED";

/** agent/AgentModel.kt: `enum class Realisable { NOW, AT_RENEWAL, UNKNOWN_PLAN, NONE }` */
export type Realisable = "NOW" | "AT_RENEWAL" | "UNKNOWN_PLAN" | "NONE";

/** agent/AgentModel.kt: `enum class CreatedVia { RULES, ADMIN }` */
export type CreatedVia = "RULES" | "ADMIN";

/** agent/AgentModel.kt: `enum class RoutineKind` */
export type RoutineKind = "WEEKLY_BRIEFING" | "RENEWAL_COUNTDOWN" | "CHANGES" | "MONTHLY_SAVINGS_STATEMENT" | "ADMIN_ALERT";

/** agent/AgentModel.kt: `enum class PreferenceKind { IGNORE_SEAT, IGNORE_OU, IGNORE_KIND }` */
export type PreferenceKind = "IGNORE_SEAT" | "IGNORE_OU" | "IGNORE_KIND";

/** insight/BriefModel.kt: `enum class WrittenBy { AI, TEMPLATE }` */
export type WrittenBy = "AI" | "TEMPLATE";

/** api/dto/AgentDto.kt: `enum class ProposalDecision` */
export type ProposalDecision = "DECLINE" | "SNOOZE" | "DONE" | "APPROVE";

/** agent/ActionModel.kt: `enum class HoldReason` */
export type HoldReason =
  | "SCOPE_REQUIRED"
  | "RATE_LIMITED"
  | "SCAN_STALE"
  | "UNKNOWN_OUTCOME"
  /** Scheduled actions spec §3.2: the plan lapsed; re-judged every sweep, never on an undo. */
  | "NOT_PAID"
  /** Spec §3.2 step 8, §3.4: the plan type or annual renewal date is not the one it was scheduled under; waits for the admin. */
  | "PLAN_CHANGED"
  /** Spec §1.4: it could not run by `runBy`; waits for the admin, never runs late by itself. */
  | "SCHEDULE_MISSED"
  /** Data transfer ruling 1093: a release of a seat whose file transfer is not over waits for it; re-judged every run. */
  | "TRANSFER_UNFINISHED";
/** agent/ActionModel.kt: `enum class ActionOutcome` */
export type ActionOutcome = "RUNNING" | "DONE" | "FAILED" | "UNKNOWN_OUTCOME" | "SKIPPED_CHANGED";

/** One Google call of an action, verbatim. */
export interface ActionCallDto {
  endpoint: string;
  verb: string;
  request: unknown;
  status: number | null;
  response: unknown;
}

export interface ActionSummaryDto {
  id: string;
  outcome: ActionOutcome;
  reason: string | null;
  startedAt: string;
  finishedAt: string | null;
}

export interface ActionDto {
  id: string;
  proposalId: string;
  kind: ProposalKind;
  seatId: string | null;
  primaryEmail: string | null;
  skuId: string | null;
  skuName: string | null;
  monthlyMinor: number | null;
  currency: Currency | null;
  outcome: ActionOutcome;
  reason: string | null;
  approvedBy: string | null;
  approvedAt: string | null;
  startedAt: string;
  finishedAt: string | null;
  undoable: boolean;
  undoOfActionId: string | null;
  undoneByActionId: string | null;
  /** Only from `GET /actions/{id}`. */
  precheck: ActionCallDto | null;
  write: ActionCallDto | null;
  /** The Directory read before a licence write: the user, by Google's id. Absent on an action with none. */
  identity?: ActionCallDto | null;
  /** Scheduled actions spec §8: the schedule it ran (or was skipped) under, from the evidence row; null or absent for an immediate one. */
  scheduledFor?: string | null;
  /** The IANA zone the date was set in. */
  scheduledZone?: string | null;
  /** The instant it was due: 06:00 on `scheduledFor` in `scheduledZone`. */
  dueAt?: string | null;
  /** When the date was set (the latest date decision). */
  scheduledAt?: string | null;
  /** When the admin chose Run now on the approval's schedule (ruling 657): it ran at once, not on its date. */
  runNowAt?: string | null;
  /** Data transfer spec §7.3: a transfer's recipient and where it stands; absent on every other action. */
  transfer?: TransferDto;
  /** Only from `GET /actions/{id}`, on a transfer: the recipient's read, the applications list, a settling list read. */
  moreCalls?: ActionCallDto[];
}

/** `POST /proposals/{id}/decision` with APPROVE: the proposal as it now stands, and where to grant a missing scope. */
export interface ApprovalDto {
  proposal: ProposalDto;
  grantUrl: string | null;
}

export interface ApproveAllRequestDto {
  ids: string[];
  /** Scheduled actions spec §6: one date for the whole list; absent approves them to run now. */
  scheduledFor?: string;
}

export interface ApproveAllResponseDto {
  approved: string[];
  refused: Array<{ id: string; reason: string }>;
  grantUrl: string | null;
}

/** Spec 2026-11-20 (Ask Radar) §3. Every word an answer shows is the server's (ruling 282). */
export type AskQuestionId =
  | "SAVINGS_WHEN"
  | "SUSPENDED_LICENSED"
  | "NEVER_USED"
  | "CHEAPER_EDITION"
  | "GEMINI_NO_ACTIVITY"
  | "ADDONS_ON_IDLE"
  | "PAID_UNASSIGNED"
  | "LEAVERS"
  | "JOINED_LEFT"
  | "LAST_LOGIN_WRONG"
  | "ADMINS_NO_2SV"
  | "WHO_ADMINS"
  | "FORWARDING_OUTSIDE"
  | "ADMIN_CHANGES"
  | "MAIL_ACCESS"
  // Drive sharing spec §6.5: the server sends it only with `DRIVE_SHARING_ENABLED` on.
  | "DRIVE_SHARED_OUTSIDE";
export type AskGroup = "LICENCES" | "PEOPLE" | "SECURITY" | "ADMIN_CHANGES";
export type AskState = "ANSWERED" | "PARTIAL" | "UNKNOWN" | "NOT_YET" | "LOCKED";
export type AskProvenance = "MEASURED" | "ADMIN_DECLARED" | "LIST_PRICE_ESTIMATE" | "UNPRICED";
export type AskStepKind = "PEOPLE" | "SECURITY" | "SETTINGS" | "HOME" | "CONSOLE" | "PROPOSAL" | "APPROVE_ALL" | "UPGRADE";

export interface AskQuestionDto {
  id: AskQuestionId;
  group: AskGroup;
  groupHeading: string;
  text: string;
  starred: boolean;
  /** A paid question for a free domain: it answers "Paid plan". */
  locked: boolean;
}

export interface AskFigureDto {
  value: number;
  unit: "COUNT" | "MONEY_MONTHLY";
  currency: Currency | null;
  provenance: AskProvenance;
  parts: Partial<Record<AskProvenance, number>>;
  source: string;
  /** "counted", "your rate", "list price", "your rates and list prices", "you entered". */
  label: string;
  /** "{value} · {label} · {source}", the counting disclosure's line. */
  line: string;
}

export interface AskItemDto {
  label: string;
  detail: string;
  seatId: string | null;
  /** Where the label links (a People anchor). */
  href: string | null;
  proposalId: string | null;
  proposalLabel: string | null;
}

export interface AskStepDto {
  kind: AskStepKind;
  label: string;
  href: string | null;
  proposalIds: string[];
}

export interface AskAnswerDto {
  question: AskQuestionId;
  questionText: string;
  jobId: string;
  scanOn: string;
  scanAgeDays: number;
  state: AskState;
  sentence: string;
  notes: string[];
  figures: AskFigureDto[];
  items: AskItemDto[];
  itemsHeading: string | null;
  moreCount: number;
  listHref: string | null;
  listLabel: string | null;
  next: AskStepDto[];
  related: AskQuestionDto[];
  footer: string;
}

/** Home: what the agent would say about the scan it speaks from, plus what is waiting on the admin. */
export interface HomeDto {
  enabled: boolean;
  actionsEnabled: boolean;
  agentName: string;
  namesInEmail: boolean;
  /** The tenant's IANA zone (`Europe/Berlin`): routine times on Home are shown in it. */
  timeZone: string;
  /** The finished scan Home speaks from; null before the first one. */
  jobId: string | null;
  scanStatus: ScanStatus | null;
  scanOn: string | null;
  scanAgeDays: number | null;
  /** Older than the weekly briefing will speak from: Home suggests a rescan. */
  stale: boolean;
  /** Null when there is no finished scan, or it has no savings figure to speak from. */
  lead: LeadDto | null;
  number: NumberDto | null;
  /** How much of the domain this scan could not judge, in code's words; null when it judged every seat. */
  coverageNote: string | null;
  /** The top proposals, as the email lists them; `/proposals` pages the rest. */
  proposals: ProposalDto[];
  /** Every open proposal, not only the ones in `proposals`. */
  proposalCount: number;
  /** The open Workspace releases in the domain's currency, the ones `releaseMonthlyMinor` adds up; add-on releases are counted apart (ruling 197). */
  releaseCount: number;
  /** Every open release, add-ons included, in any currency or unpriced: what "Approve all releases" would list. */
  openReleaseCount: number;
  /** The sum of the open Workspace releases' figures (in `currency` only); null when none carries one. */
  releaseMonthlyMinor: number | null;
  /** True when any line in `releaseMonthlyMinor` is a list-price estimate rather than a price the admin declared. */
  releaseEstimated: boolean;
  /** Ruling 197: the open add-on releases in the domain's currency, summed apart because their plan is not the Workspace one. Absent reads as none. */
  addOnReleaseCount?: number;
  addOnReleaseMonthlyMinor?: number | null;
  addOnReleaseEstimated?: boolean;
  currency: Currency;
  changes: ChangeLineDto[];
  watch: WatchLineDto[];
  /** Unresolved findings the admin has not snoozed or ignored, by kind. */
  findingCounts: Partial<Record<FindingKind, number>>;
  routines: RoutineDto[];
  sampleSentAt: string | null;
  /** The newest actions run in this domain, newest first. */
  recentActions: ActionDto[];
  /** The directory write scope is granted, so a suspension can run without a trip to Google; meaningful only with `actionsEnabled`. */
  canSuspend: boolean;
  /** Spec §2.4: the briefing's admin-log lead for this scan; absent or null when it has none. */
  adminLogLine?: string | null;
  /** Ruling 490: the briefing's FLAGGED lead (Google's account warnings, counts only); absent or null when it has none. */
  flaggedLine?: string | null;
  /** Drive sharing spec §6.4: the briefing's DRIVE_SHARING lead (counts only, no names, no domains); absent or null when it has none. */
  driveLine?: string | null;
  /** Alert center spec §5.3: the briefing's ALERT_CENTER lead (counts only, no names); absent or null when it has none. */
  alertsLine?: string | null;
  /** Admin-log poll spec (2026-11-21) §4.2: what the daily read found since the scan (counts only); absent when none. */
  dailyCheckLine?: string | null;
  /** The Security section the daily-check line links to; absent with no line. */
  dailyCheckAnchor?: "admin-changes" | "flagged-by-google" | null;
  /** Spec 2026-11-20 §3: Ask Radar's chips. Absent reads as none, and the section is not shown. */
  ask?: AskQuestionDto[];
}

export interface LeadDto {
  headline: string;
  text: string;
  writtenBy: WrittenBy;
}

/** The dashboard's idle figure, as the briefing states it. */
export interface NumberDto {
  count: number;
  monthlyMinor: number | null;
  currency: Currency;
  unpricedCount: number;
  estimated: boolean;
  ignoredCount: number;
  realisableNowMinor: number | null;
  realisableAtRenewalMinor: number | null;
  planType: PlanType;
  renewalDate: string | null;
  thresholdDays: number;
}

export interface ProposalDto {
  leaver?: LeaverSummaryDto | null;
  id: string;
  kind: ProposalKind;
  subjectType: SubjectType;
  seatId: string | null;
  /** Always present in the app for a seat; `namesInEmail` governs email only. */
  primaryEmail: string | null;
  skuId: string | null;
  skuName: string | null;
  monthlyMinor: number | null;
  currency: Currency | null;
  provenance: PriceProvenance | null;
  realisable: Realisable;
  explanation: string;
  reviewUrl: string | null;
  state: ProposalState;
  createdVia: CreatedVia;
  createdAt: string;
  expiresAt: string;
  daysInactive: number | null;
  findingIds: string[];
  snoozedUntil: string | null;
  decidedAt: string | null;
  /** Who answered: the signed-in admin's address, as recorded; null while open or when no one did (expired). */
  decidedBy: string | null;
  declineReason: string | null;
  /** Why an approved proposal is waiting (`APPROVED` with a hold), or null. */
  holdReason: HoldReason | null;
  /** The newest action run for this proposal, or null while none has started. */
  latestAction: ActionSummaryDto | null;
  /** Set on an undo proposal: the action it reverses. */
  undoOfActionId: string | null;
  /** An approval that is only waiting: DECLINE takes it back. No call is under way, and none may have left. */
  withdrawable?: boolean;
  /**
   * A release of an add-on (AppSheet, Chrome Enterprise Premium, …), billed as its own subscription on a plan the app does
   * not know: its figure never takes the Workspace plan's timing (rulings 194, 197). Absent reads as false.
   */
  addOn?: boolean;
  /** For a REVIEW: the finding kind it is about, so the card can word its link; null otherwise, absent from an older server. */
  reviewOf?: FindingKind | null;
  /** Scheduled actions spec §8: the date an approval runs on; sent only while `state` is APPROVED (ruling 639), else null or absent. */
  schedule?: ScheduleDto | null;
  /** Spec §2: for a release of a suspended seat, the day Google's admin log shows it suspended; null or absent when not known. */
  suspendedOn?: string | null;
  /**
   * Ruling 659: on a waiting scheduled release whose plan changed since it was scheduled, its figure under the plan declared now;
   * null or absent otherwise. The row's own figure stays the one approved until the date is confirmed again.
   */
  currentFigure?: CurrentFigureDto | null;
  /** Data transfer spec §7.4: a release of a seat whose file transfer is not over; absent otherwise. */
  transferUnfinished?: boolean;
  /** Data transfer ruling 1100: a release of a seat whose newest transfer closed with no word from Google; absent otherwise. */
  transferUnresolved?: boolean;
}

/** A release's figure under the plan declared now (ruling 659). */
export interface CurrentFigureDto {
  monthlyMinor: number | null;
  currency: Currency | null;
  provenance: PriceProvenance | null;
  realisable: Realisable;
}

/**
 * Scheduled actions spec §8 (`ScheduleDto`): the date as approved and the zone it was set in, when it is due (06:00 local), the
 * last moment it may still run, and when the date was set. Fixed once stored: a later time-zone change does not move it.
 */
export interface ScheduleDto {
  scheduledFor: string;
  zone: string;
  dueAt: string;
  runBy: string;
  scheduledAt: string;
}

/** agent/ScheduleRules.kt: `enum class LatestReason`. */
export type LatestReason = "RENEWAL" | "NINETY_DAYS" | "YEAR";

/**
 * `GET /api/v1/agent/schedule-options` (spec §1.3, §2): the dates the dialogs may offer, both ends included, in the tenant's
 * zone now. `beforeRenewal` is judged for a figure realisable at renewal; a dialog offers it only on such proposals (ruling 633).
 * 404 while actions are off; 409 `RENEWAL_DATE_PASSED` when no date is left (ruling 643).
 */
export interface ScheduleOptionsDto {
  today: string;
  earliest: string;
  latest: string;
  latestReason: LatestReason;
  beforeRenewal: string | null;
  zone: string;
  dueTime: string;
}

/** One line of "what changed": `ChangeLineDto.KINDS`. */
export type ChangeLineKind =
  | "BECAME_DORMANT"
  | "RETURNED_TO_ACTIVITY"
  | "NOW_COUNTED_ACTIVE"
  | "RELEASED"
  | "NEW_USERS"
  | "USERS_GONE"
  | "NEW_ADMIN_ROLES"
  | "NEW_OUTSIDE_FORWARDING";

/** `estimated`: the figure rests on at least one list-price estimate. */
export interface ChangeLineDto {
  kind: ChangeLineKind;
  count: number;
  monthlyMinor: number | null;
  currency: Currency | null;
  estimated: boolean;
}

/** `estimated`: the figure rests on at least one list-price estimate. */
export interface WatchLineDto {
  kind: FindingKind;
  count: number;
  monthlyMinor: number | null;
  currency: Currency | null;
  estimated: boolean;
  daysToRenewal: number | null;
  neverSignedIn?: number | null;
}

export interface FindingDto {
  id: string;
  kind: FindingKind;
  subjectType: SubjectType;
  seatId: string | null;
  primaryEmail: string | null;
  skuId: string | null;
  monthlyMinor: number | null;
  currency: Currency | null;
  provenance: PriceProvenance | null;
  confidence: Confidence;
  details: Record<string, unknown>;
  firstSeenAt: string;
  lastSeenAt: string;
  firstScanJobId: string;
  lastScanJobId: string;
  resolvedAt: string | null;
  adminState: AdminState;
  snoozedUntil: string | null;
  ignoreReason: string | null;
}

export interface RoutineDto {
  kind: RoutineKind;
  enabled: boolean;
  recipient: string | null;
  lastRunAt: string | null;
  available: boolean;
  /** `NO_RENEWAL_DATE`, `RENEWAL_DATE_PASSED` or `PAID_FEATURE`; null when available. */
  unavailableReason: string | null;
  nextRunAt: string | null;
  /** On with a period due now: the first email goes within the next sweep (15 minutes). */
  firstSendSoon: boolean;
  /** How it was switched on: by the admin in the app, or by the subscription (the one-time notice). */
  enabledVia: "APP" | "UPGRADE";
  enabledAt: string | null;
}

/** `GET /api/v1/agent/profile`: the domain as the agent sees it. */
export interface ProfileSkuDto {
  skuId: string;
  name: string;
  count: number;
}

export interface ProfileSeatDto {
  seatId: string;
  email: string;
  skuName: string | null;
  monthlyMinor: number | null;
  currency: string | null;
}

export interface ProfileDto {
  answered: boolean;
  skus: ProfileSkuDto[];
  /** Every seat the scan saw. */
  seats: number;
  notJudged: number;
  adminRoles: number;
  soleSuperAdmin: boolean;
  planType: PlanType;
  renewalDate: string | null;
  idleSeats: ProfileSeatDto[];
  /** Archived accounts by their Archived User SKU. */
  archived?: ProfileSkuDto[];
  vaultFormerEmployees?: number;
}

/** An email the agent queued. `renderedText` only from `GET /activity/{id}`. */
export interface MessageDto {
  id: string;
  routineKind: RoutineKind;
  recipient: string;
  subject: string;
  scanJobId: string | null;
  createdAt: string;
  sentAt: string | null;
  lastError: string | null;
  sample: boolean;
  writtenBy: WrittenBy;
  proposalIds: string[];
  renderedText: string | null;
}

export interface PreferenceDto {
  id: string;
  kind: PreferenceKind;
  value: string;
  /** What `value` stands for: a seat's address for `IGNORE_SEAT`; the value itself otherwise. */
  label: string;
  reason: string | null;
  createdAt: string;
  createdBy: string | null;
}

export interface AgentSettingsDto {
  timeZone: string;
  namesInEmail: boolean;
  agentName: string;
  actionsEnabled: boolean;
  canSuspend: boolean;
  suspensionsEnabled: boolean;
}

// ---- request bodies ----

export interface CreateProposalRequestDto {
  seatId: string;
  kind: ProposalKind;
  skuId?: string | null;
}

export interface DecisionRequestDto {
  decision: ProposalDecision;
  reason?: string | null;
  snoozeDays?: number | null;
  /** With DECLINE: for a release or suspension, never propose on this seat again (an `IGNORE_SEAT` preference); for a review, its findings are ignored. */
  never?: boolean | null;
  /** With APPROVE (scheduled actions spec §8): the date to run it on; absent runs it now. */
  scheduledFor?: string;
}

/** `PUT /api/v1/agent/proposals/{id}/schedule` (spec §4.1): the key must be there; `null` means Run now (ruling 632). */
export interface RescheduleRequestDto {
  scheduledFor: string | null;
}

/**
 * Why `POST /proposals/{id}/decision` refused (409 `{reason}`, `ProposalDecisionService`), or
 * why it rejected the body (400 `{error}`, `AgentController.decide`).
 */
export type DecisionRefusal =
  | "ALREADY_DECIDED"
  | "EXPIRED"
  | "ACTIONS_UNAVAILABLE"
  | "NOT_A_REVIEW"
  | "NOT_APPROVABLE"
  | "REASON_TOO_LONG"
  | "SNOOZE_DAYS_OUT_OF_RANGE"
  | "PAID_FEATURE"
  | "NOT_UNDOABLE"
  | "SIGN_IN_AGAIN"
  /** Scheduled actions spec §1.3, §8: a date outside the window (400). */
  | "DATE_OUT_OF_RANGE"
  /** 50 due on that date, or 200 waiting (409). */
  | "SCHEDULE_FULL"
  /** An undo or a review cannot be scheduled (409). */
  | "NOT_SCHEDULABLE"
  /** A date change on an approval that has no date (409). */
  | "NOT_SCHEDULED"
  /** An annual renewal date that has passed or is tomorrow leaves no date (409, ruling 643). */
  | "RENEWAL_DATE_PASSED";

/**
 * Why `PUT /routines/{kind}` refused to switch a routine on (409 `{reason}`, `RoutineSwitch`). A
 * free tenant switching on gets a 402 `PAID_FEATURE` instead; switching off is never refused for
 * billing. Success is 200 with the `RoutineDto` as it now stands.
 */
export type RoutineRefusal = "SIGN_IN_AGAIN" | "NOT_ANNUAL" | "NO_RENEWAL_DATE" | "RENEWAL_DATE_PASSED" | "PAID_FEATURE";

export interface FindingStateRequestDto {
  state: AdminState;
  until?: string | null;
  reason?: string | null;
}

export interface RoutineUpdateRequestDto {
  enabled: boolean;
}

/** `value`: for `IGNORE_SEAT`, the seat's id or its primary address; a finding kind's name; an org unit path. */
export interface PreferenceRequestDto {
  kind: PreferenceKind;
  value: string;
  reason?: string | null;
}

export interface AgentSettingsUpdateDto {
  timeZone?: string | null;
  namesInEmail?: boolean | null;
}

/**
 * alertcenter/AlertCenterView.kt: `enum class AlertCenterState` (alert center spec §3). OFF: the flag is off; OFFER: the permission
 * is not held; NEXT_SCAN: held, but this scan began without it; NOT_ALLOWED: held, and Google refused it on this scan (ruling 924).
 */
export type AlertCenterState =
  | "OFF" | "WAITING" | "OFFER" | "NEXT_SCAN" | "NOT_ALLOWED" | "READ" | "PARTIAL" | "REFUSED" | "NOT_READABLE" | "UNREAD";

/** Ruling 910: the alert type is said elsewhere too. */
export type AlertOverlap = "ACCOUNT_WARNING" | "ADMIN_CHANGE";

/** One alert type (api/dto/AlertCenterDto.kt). No field names a person or carries an alert's data. */
export interface AlertGroupDto {
  type: string;
  source: string;
  count: number;
  latestOn: string;
  severity: "HIGH" | "MEDIUM" | "LOW" | null;
  open: number;
  closed: number;
  statusUnknown: number;
  overlap: AlertOverlap | null;
}

/** `GET /api/v1/scans/{jobId}/alert-center` (alert center spec §5.1). */
export interface AlertCenterDto {
  state: AlertCenterState;
  windowStart: string | null;
  windowEnd: string | null;
  groups: AlertGroupDto[];
  total: number;
  high: number;
  open: number;
  partial: boolean;
  reason: string | null;
  refusedReason: string | null;
  consoleUrl: string | null;
}

/**
 * tokenlog/TokenLogView.kt: `enum class TokenLogState` (token log spec §3). OFF: `TOKEN_LOG_ENABLED` is off; WAITING: the scan has
 * not finished.
 */
export type TokenLogState = "READ" | "PARTIAL" | "REFUSED" | "UNREAD" | "OFF" | "WAITING";

/** google/TokenLogEvents.kt: `enum class TokenNameRead`, one part's own read (ruling 824). */
export type TokenNameRead = "READ" | "PARTIAL" | "UNREAD" | "NOT_READABLE";

/** One app people asked for (api/dto/TokenLogDto.kt). No field names a person. */
export interface TokenRequestDto {
  name: string | null;
  clientId: string | null;
  people: number;
  requests: number;
  lastOn: string;
  /** Some requests named nobody, so `people` is a floor (ruling 831). Absent from an older server: exact. */
  peopleAtLeast?: boolean;
}

/** One app whose access was given or removed. `people` counts who gave access; removals have no people count (ruling 810). */
export interface TokenChangeDto {
  name: string | null;
  clientId: string | null;
  people: number;
  grants: number;
  lastGivenOn: string | null;
  removals: number;
  lastRemovedOn: string | null;
  /** Some grants named nobody, so `people` is a floor (ruling 831). */
  peopleAtLeast?: boolean;
}

/** `GET /api/v1/scans/{id}/token-log` (api/dto/TokenLogDto.kt, token log spec §5). */
export interface TokenLogDto {
  state: TokenLogState;
  windowStart: string | null;
  /** The last day the read covers, the scan's day (ruling 833). */
  windowEnd: string | null;
  requestsRead: TokenNameRead | null;
  grantsRead: TokenNameRead | null;
  revokesRead: TokenNameRead | null;
  requested: TokenRequestDto[];
  changed: TokenChangeDto[];
  moreApps: number;
  unattributed: number;
  /** Per part, events that named no app: above zero, the part never says "Nobody" (ruling 830). */
  unattributedRequests: number;
  unattributedChanges: number;
  refusedReason: string | null;
}

// ---- Phones and tablets (mobile devices spec 2026-11-21 §6) ----

export type MobileDevicesState = "OFF" | "OFFER" | "WAITING" | "PENDING" | "READ" | "PARTIAL" | "REFUSED" | "FAILED";
export type DeviceType = "ANDROID" | "IOS" | "GOOGLE_SYNC" | "WINDOWS" | "OTHER";
export type DeviceStatus = "APPROVED" | "PENDING" | "BLOCKED" | "WIPING" | "WIPED" | "UNPROVISIONED" | "UNKNOWN";
export type DeviceCompromised = "COMPROMISED" | "NOT_COMPROMISED" | "UNKNOWN";
export type DeviceEncryption = "ENCRYPTED" | "NOT_ENCRYPTED" | "UNSUPPORTED" | "UNKNOWN";
export type DeviceAccountState = "ACTIVE" | "SUSPENDED" | "ARCHIVED";

/** `api/dto/MobileDevicesDto.kt`: over every row of the scan. `atLeast`: the read stopped early. */
export interface MobileDeviceCountsDto {
  devices: number;
  /** The devices Google listed on this read, matched or not (review I-1). Absent from an older server: read as `devices`. */
  devicesSeen?: number;
  people: number;
  onLeavers: number;
  compromised: number;
  pending: number;
  stale: number;
  notEncrypted: number;
  unmatched: number;
  atLeast: boolean;
}

/** One device. `email`: the seat's address from the directory. `reviewId`: the seat's open device review, if any. */
export interface MobileDeviceDto {
  seatId: string;
  email: string | null;
  accountState: DeviceAccountState;
  type: DeviceType;
  model: string | null;
  os: string | null;
  status: DeviceStatus;
  lastSyncOn: string | null;
  compromised: DeviceCompromised;
  encryption: DeviceEncryption;
  stale: boolean;
  onLeaver: boolean;
  reviewId: string | null;
}

/** `GET /api/v1/scans/{jobId}/mobile-devices`. Rows only for READ and PARTIAL. `reason`: a code, never Google's message. */
export interface MobileDevicesDto {
  state: MobileDevicesState;
  grantUrl: string | null;
  readOn: string | null;
  reason: string | null;
  counts: MobileDeviceCountsDto | null;
  devices: MobileDeviceDto[];
}

/** Groups audit spec §5.1 (`api/dto/GroupsAuditDto.kt`): what Security's "Groups" section can say. */
export type GroupsAuditState = "OFFER" | "WAITING" | "READ" | "PARTIAL" | "REFUSED" | "FAILED";

/** `persistence/GroupsAuditRepository.kt`: how much of one part of the groups read a scan saw. */
export type GroupsReadStatus = "READ" | "PARTIAL" | "NOT_GRANTED" | "NOT_ENABLED" | "PERMISSION_DENIED" | "FAILED";

/** One examined group (spec §5.2). The settings values are Google's words, null when not read or unknown. No member address. */
export interface GroupDto {
  email: string;
  name: string | null;
  directMembers: number | null;
  settingsRead: boolean;
  whoCanJoin: string | null;
  whoCanViewGroup: string | null;
  whoCanPost: string | null;
  allowExternal: boolean | null;
  openToInternet: boolean;
  anyoneCanPost: boolean;
  membersRead: "READ" | "PARTIAL" | "UNREAD";
  membersSeen: number;
  owners: number;
  noOwner: boolean;
  ownedByLeavers: boolean;
  outsideMembers: number;
  outsideDomains: string[];
  moreOutsideDomains: number;
  /** The domain's own suspended or archived users still in the group. */
  leavers: string[];
}

/** `GET /api/v1/security/groups` (spec §5.1). */
export interface GroupsAuditDto {
  state: GroupsAuditState;
  message: string | null;
  jobId: string | null;
  scanStartedAt: string | null;
  listed: number;
  listComplete: boolean;
  examined: number;
  settingsStatus: GroupsReadStatus | null;
  membersStatus: GroupsReadStatus | null;
  settingsRead: number;
  membersRead: number;
  groups: GroupDto[];
  /** The open review of each groups finding kind, by kind name. */
  reviewIds: Partial<Record<FindingKind, string>>;
  missingScopes: MissingScopeDto[];
  grantUrl: string | null;
}
