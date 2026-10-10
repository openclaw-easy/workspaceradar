/**
 * Settings -- plan declaration, per-SKU price overrides, and the CSV export (Task 25 brief).
 * The last feature screen in this batch, and the one where two of the product's hardest rules
 * meet:
 *
 * Rule 8 (CLAUDE.md, "we read; we do not delete"). This is the most likely screen in the whole
 * app for a "reclaim these seats" button to creep in -- it is, after all, the screen with the
 * only two `PUT`s in the application. Both of those writes are a fact the admin declares about
 * THEMSELVES (their plan, a rate they actually pay), never a Google-side mutation. There is no
 * button here, or anywhere in this screen's markup, that implies removing, suspending or acting
 * on a seat -- the CSV link is the one export-shaped control, and it is a plain, undecorated
 * download link, exactly like `Connect`'s own OAuth link and `Dashboard`'s reconnect link.
 *
 * Risk 1 (CLAUDE.md §6, contract lock). No Google API exposes which billing plan a tenant is
 * on, so the admin declares it -- and that declaration changes what every money figure on every
 * OTHER screen is allowed to claim (`Reconciliation`'s `showsThisMonth`/`showsAtRenewal`). The
 * brief's second test is that the admin must be told what declaring a plan changes BEFORE they
 * commit to a choice, not after: the annual-plan consequence sentence is rendered off the
 * currently-selected (uncommitted) radio value, not off `session.planType` or a post-save
 * state, so it is visible the moment the admin clicks the option and before Save is ever
 * pressed. The sentence's own wording is reproduced verbatim from the brief -- not this
 * component's place to improve on it, the same convention `Connect`'s objection copy follows.
 *
 * The billing currency (2026-09-30). Every tenant starts in EUR, the only currency Google's
 * list prices are seeded in, and a US or UK admin used to be told "This tenant bills in EUR"
 * with no way to say otherwise. They now declare it here (`PUT /api/v1/tenant/currency`), which
 * reprices every kept scan server-side. A price override is always in that declared currency,
 * so the override form has no currency control of its own and there is no mismatch to catch:
 * the old per-override `<select>` only ever offered a way to be wrong.
 *
 * There is no SKU catalog endpoint anywhere in this application (checked: `TenantSettings-
 * Controller` takes a `skuId` path variable with no listing endpoint behind it), so this screen
 * cannot show a live "this SKU is currently priced as X" fetched per id. What it CAN say
 * honestly, without inventing an API call, is what every SKU's provenance is until an override
 * is declared -- estimated from list price -- and what declaring one here always makes it
 * become. That general copy carries `Reconciliation`'s own `ESTIMATE_SOURCE` string as both
 * `title` and `aria-description` (imported, not retyped, same convention `SeatTable` already
 * follows), so this screen's estimate caption cannot drift from the other two.
 *
 * The money-parsing rule (Task 25 dispatch note): an admin typing "12.34" becomes `1234` minor
 * units by `parseMoneyInputMinorUnits` (`src/format/money.ts`) -- string/integer handling only,
 * never `parseFloat(x) * 100`.
 *
 * Review-round fix: this screen previously carried a second, read-only "Currently declared
 * renewal date: {session.renewalDate}" line below the plan form. It read straight off the
 * `session` PROP -- the value from the initial session load, frozen at mount -- so a successful
 * save sat, in the very same paint as "Saved.", next to a sentence still asserting the OLD
 * renewal date. That is a same-screen, same-render self-contradiction, not the (separately
 * disclosed, harmless) cross-screen staleness where `Reconciliation` on another screen still
 * reads the pre-save session until reload -- this screen's whole purpose is to make the
 * contract-lock promise trustworthy, so it cannot itself assert a fact it knows is stale in the
 * same instant it confirms that fact changed. Fixed by DELETING the line rather than wiring it
 * to local state: the form's own date input is already a live, single source of truth for "what
 * is currently declared" (it is a controlled input on the `renewalDate` state the save flow
 * writes to on success), so a second read-only echo of the same value was the redundancy that
 * created the bug in the first place, not a feature worth preserving in a corrected form.
 *
 * The cross-screen staleness that paragraph called harmless was not. `App` fetches the session
 * once, and this form seeds itself from that session on every mount -- so leaving Settings and
 * coming back showed the plan from before the save, and pressing Save again sent that old plan
 * back to the server, quietly reverting the tenant. A successful plan save now hands the saved
 * values up through `onSessionChange`, so every screen `App` renders afterwards, this one
 * included, starts from what the server actually holds.
 */
import { type FormEvent, type ReactNode, useRef, useState } from "react";
import { type FetchResult, fetchJson } from "../api/client";
import type {
  Currency,
  CurrencyUpdateRequestDto,
  PlanType,
  PlanUpdateRequestDto,
  PriceOverrideRequestDto,
  ScanStatus,
  SessionDto,
} from "../api/types";
import { formatMoney, parseMoneyInputMinorUnits } from "../format/money";
import { useBilling } from "../hooks/useBilling";
import { isLocked } from "../lib/billing";
import { ESTIMATE_SOURCE } from "../lib/copy";
import { PaidButton } from "./PaidFeature";
import DisconnectSection, { type DisconnectOutcome } from "./DisconnectSection";
import SkuPriceList from "./SkuPriceList";
import PlanSection from "./PlanSection";
import CheckCircleRoundedIcon from "@mui/icons-material/CheckCircleRounded";
import DownloadRoundedIcon from "@mui/icons-material/DownloadRounded";
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  FormControl,
  FormControlLabel,
  FormLabel,
  Radio,
  RadioGroup,
  Stack,
  TextField,
  Typography,
} from "@mui/material";

export interface SettingsProps {
  session: SessionDto;
  /** The scan whose seat list the CSV export downloads -- the same job id `Dashboard`/`Seats`
   *  poll, per `App`'s "one job for every screen the nav can reach" contract. */
  jobId: string;
  /**
   * That scan's own status, so the export link can be gated on it. `ExportController.seatsCsv`
   * throws `ScanFailedException` (409) on a `FAILED` job, so a link rendered unconditionally
   * navigates the browser to a raw JSON error body -- final whole-branch review, important 6.
   * `null` means "not known yet", which is not a reason to withhold the export: every other
   * status exports fine, including a `PARTIAL` one (the CSV's own `# status=...` comment line
   * carries that qualifier out of the app with it).
   */
  scanStatus?: ScanStatus | null;
  /** Called with the session as it stands after a successful plan save, so `App` can hold the
   *  saved plan rather than the one it loaded at sign-in. Optional, like the other callbacks. */
  onSessionChange?: (session: SessionDto) => void;
  /** Passed straight through to `DisconnectSection.onDisconnected`. */
  onDisconnected?: (outcome: DisconnectOutcome) => void;
  /**
   * Called after each accepted save that reprices the kept scans server-side: the currency, and
   * a price override declared or withdrawn. `App` asks for the scan again on it, since its poll
   * stopped when the scan settled and the dashboard's spend row reads from that poll. A plan
   * save does not call it: the scan's stored figures do not depend on the plan.
   */
  onRepriced?: () => void;
}

/**
 * `TenantSettingsController.MAX_MONTHLY_PRICE_MINOR`: 10,000.00 a seat a month. Checked here
 * too, so the server's 400 on an override can only mean the SKU it names is not this domain's.
 */
const MAX_MONTHLY_PRICE_MINOR = 1_000_000;

const PLAN_OPTIONS: Array<{ value: PlanType; label: string; detail: string }> = [
  { value: "UNKNOWN", label: "Not sure yet", detail: "We show both figures, each qualified." },
  { value: "FLEXIBLE", label: "Flexible plan", detail: "Monthly billing: a licence you drop stops costing you this month." },
  {
    value: "ANNUAL_COMMITMENT",
    label: "Annual or multi-year commitment plan",
    detail: "Seats are committed until renewal, so savings start then.",
  },
];

const CURRENCY_OPTIONS: Currency[] = ["EUR", "USD", "GBP"];

type SaveState = "idle" | "saving" | "saved" | "error" | "signedOut" | "scanRunning" | "unknownSku";

/** A write's outcome as the admin should read it. An expired session is not "try again": retrying never works. */
function saveStateOf(result: { kind: string; errorCode?: string | null }): SaveState {
  if (result.kind === "ok") return "saved";
  if (result.kind === "unauthenticated") return "signedOut";
  if (result.kind === "scanFailed" && result.errorCode === "SCAN_IN_PROGRESS") return "scanRunning";
  return "error";
}

/**
 * A price override's outcome. The server's 400s carry a message but no code; this form sends the
 * declared currency and rejects a negative or over-maximum price before sending, so the one 400
 * it can still receive is for an SKU id with no list price that no seat in the domain holds --
 * which no amount of retrying will fix.
 */
function priceSaveStateOf(result: FetchResult<null>): SaveState {
  if (result.kind === "error" && result.status === 400) return "unknownSku";
  return saveStateOf(result);
}

function exportUrl(jobId: string): string {
  return `/api/v1/scans/${jobId}/seats.csv`;
}

function SaveNotice({ state }: { state: SaveState }) {
  if (state === "saved") {
    return (
      <Stack direction="row" spacing={0.75} sx={{ alignItems: "center", color: "success.main" }}>
        <CheckCircleRoundedIcon fontSize="small" aria-hidden />
        <Typography component="p" variant="body2" sx={{ fontWeight: 500 }}>
          Saved.
        </Typography>
      </Stack>
    );
  }
  if (state === "error") {
    return (
      <Alert severity="error" variant="outlined">
        We couldn't save that. Try again.
      </Alert>
    );
  }
  if (state === "unknownSku") {
    return (
      <Alert severity="error" variant="outlined">
        That SKU id isn't one of your domain's licences. Copy it from your seat list or CSV export.
      </Alert>
    );
  }
  if (state === "signedOut") {
    return (
      <Alert severity="warning" variant="outlined">
        Your session has ended, so nothing was saved. Reload the page to sign in again.
      </Alert>
    );
  }
  if (state === "scanRunning") {
    return (
      <Alert severity="info" variant="outlined">
        A scan is running. Change this once it has finished.
      </Alert>
    );
  }
  return null;
}

/** One settings area: a titled card. `aria-labelledby` ties the section to its heading. */
function SettingsCard({ id, title, children }: { id: string; title: string; children: ReactNode }) {
  return (
    <Card component="section" aria-labelledby={id}>
      <CardContent sx={{ p: { xs: 2.5, md: 3.5 }, "&:last-child": { pb: { xs: 2.5, md: 3.5 } } }}>
        <Typography id={id} variant="h3" component="h2" sx={{ mb: 1 }}>
          {title}
        </Typography>
        {children}
      </CardContent>
    </Card>
  );
}

function Hint({ children }: { children: ReactNode }) {
  return (
    <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 2.5, maxWidth: "70ch" }}>
      {children}
    </Typography>
  );
}

function Settings({ session, jobId, scanStatus = null, onSessionChange, onDisconnected, onRepriced }: SettingsProps) {
  const { billing } = useBilling();
  const [planType, setPlanType] = useState<PlanType>(session.planType);
  const [renewalDate, setRenewalDate] = useState<string>(session.renewalDate ?? "");
  const [planValidationError, setPlanValidationError] = useState<string | null>(null);
  const [planSaveState, setPlanSaveState] = useState<SaveState>("idle");

  const [currency, setCurrency] = useState<Currency>(session.currency);
  const [currencySaveState, setCurrencySaveState] = useState<SaveState>("idle");

  const [skuId, setSkuId] = useState("");
  const [priceInput, setPriceInput] = useState("");
  const [priceValidationError, setPriceValidationError] = useState<string | null>(null);
  const [priceSaveState, setPriceSaveState] = useState<SaveState>("idle");
  const [pricesVersion, setPricesVersion] = useState(0);
  const priceInputRef = useRef<HTMLInputElement>(null);

  const renewalRequired = planType === "ANNUAL_COMMITMENT";

  async function handleSavePlan(event: FormEvent) {
    event.preventDefault();

    if (renewalRequired && renewalDate.trim() === "") {
      setPlanValidationError("Enter your renewal date to declare an annual or multi-year plan.");
      setPlanSaveState("idle");
      return;
    }
    setPlanValidationError(null);
    setPlanSaveState("saving");

    const body: PlanUpdateRequestDto = {
      planType,
      renewalDate: renewalDate.trim() === "" ? null : renewalDate,
    };
    const result = await fetchJson<null>("/api/v1/tenant/plan", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    setPlanSaveState(saveStateOf(result));
    if (result.kind === "ok") onSessionChange?.({ ...session, ...body });
  }

  async function handleSaveCurrency(event: FormEvent) {
    event.preventDefault();
    setCurrencySaveState("saving");
    const body: CurrencyUpdateRequestDto = { currency };
    const result = await fetchJson<null>("/api/v1/tenant/currency", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    setCurrencySaveState(saveStateOf(result));
    if (result.kind === "ok") {
      onSessionChange?.({ ...session, currency });
      onRepriced?.();
    }
  }

  async function handleSavePrice(event: FormEvent) {
    event.preventDefault();
    setPriceSaveState("idle");

    if (skuId.trim() === "") {
      setPriceValidationError("Enter the SKU id from your seat list or CSV export.");
      return;
    }

    const monthlyPriceMinor = parseMoneyInputMinorUnits(priceInput);
    if (monthlyPriceMinor === null) {
      setPriceValidationError("Enter a monthly price like 12.34.");
      return;
    }
    if (monthlyPriceMinor > MAX_MONTHLY_PRICE_MINOR) {
      setPriceValidationError("Enter a monthly price per seat of 10,000.00 or less.");
      return;
    }

    setPriceValidationError(null);
    setPriceSaveState("saving");

    const body: PriceOverrideRequestDto = { monthlyPriceMinor, currency: session.currency };
    const result = await fetchJson<null>(`/api/v1/tenant/prices/${encodeURIComponent(skuId.trim())}`, {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    setPriceSaveState(priceSaveStateOf(result));
    if (result.kind === "ok") {
      setPricesVersion((v) => v + 1);
      onRepriced?.();
    }
  }

  /** Withdraws the declared rate for the SKU entered (audit B20): it goes back to list price. */
  async function handleClearPrice() {
    setPriceSaveState("idle");
    if (skuId.trim() === "") {
      setPriceValidationError("Enter the SKU id from your seat list or CSV export.");
      return;
    }
    setPriceValidationError(null);
    setPriceSaveState("saving");
    const result = await fetchJson<null>(`/api/v1/tenant/prices/${encodeURIComponent(skuId.trim())}`, {
      method: "DELETE",
    });
    setPriceSaveState(saveStateOf(result));
    if (result.kind === "ok") {
      setPricesVersion((v) => v + 1);
      onRepriced?.();
    }
  }

  return (
    <Box component="main">
      <Box sx={{ mb: { xs: 2.5, md: 3.5 } }}>
        <Typography variant="overline" component="p" sx={{ color: "primary.main" }}>
          Your workspace
        </Typography>
        <Typography variant="h2" component="h1">
          Settings
        </Typography>
      </Box>

      <Stack spacing={3}>
        {/* Billing (spec §5). Renders nothing while billing is dark. */}
        <PlanSection />
        <SettingsCard id="settings-plan-heading" title="Your Workspace plan">
          <Hint>
            No Google API tells us which billing plan you're on, so we ask. Your answer changes
            which savings figure the rest of this app is allowed to show: on a flexible plan we
            show what you can release this month; on an annual or multi-year commitment, licences
            usually can't be reduced until renewal, so we show what you can release then instead.
          </Hint>

          <Stack component="form" onSubmit={handleSavePlan} spacing={2.5} sx={{ maxWidth: 520 }}>
            <FormControl component="fieldset">
              <FormLabel component="legend" sx={{ fontWeight: 600, color: "text.primary", mb: 0.5 }}>
                Which plan are you on?
              </FormLabel>
              <RadioGroup name="planType" value={planType} onChange={(event) => setPlanType(event.target.value as PlanType)}>
                {PLAN_OPTIONS.map((option) => {
                  const selected = planType === option.value;
                  return (
                    <FormControlLabel
                      key={option.value}
                      value={option.value}
                      control={<Radio />}
                      // A bordered option card: the whole card is the click target, and the line
                      // under the label says what choosing it changes.
                      label={
                        <Box sx={{ py: 0.75 }}>
                          <Typography component="span" sx={{ display: "block", fontWeight: 500 }}>
                            {option.label}
                          </Typography>
                          <Typography component="span" variant="body2" sx={{ display: "block", color: "text.secondary" }}>
                            {option.detail}
                          </Typography>
                        </Box>
                      }
                      sx={{
                        m: 0,
                        mb: 1,
                        pr: 2,
                        border: 1,
                        borderRadius: 2,
                        borderColor: selected ? "primary.main" : "divider",
                        bgcolor: selected ? "brand.soft" : "background.paper",
                        alignItems: "flex-start",
                        "& .MuiRadio-root": { mt: 0.5 },
                        transition: "border-color 120ms, background-color 120ms",
                      }}
                    />
                  );
                })}
              </RadioGroup>
            </FormControl>

            {/* Rendered off the currently-selected, not-yet-saved radio value -- the point is
                that this appears BEFORE Save is ever clicked. */}
            {planType === "ANNUAL_COMMITMENT" && (
              <Typography component="p" variant="body2" sx={{ borderLeft: 3, borderColor: "primary.main", pl: 1.5 }}>
                On an annual plan we'll show what you can release at renewal instead of this month.
              </Typography>
            )}

            <TextField
              id="settings-renewal-date"
              type="date"
              label={`Renewal date${renewalRequired ? "" : " (optional)"}`}
              value={renewalDate}
              onChange={(event) => setRenewalDate(event.target.value)}
              // A date input always shows its own placeholder pattern, so the label must stay
              // raised or the two overlap.
              slotProps={{ inputLabel: { shrink: true } }}
              sx={{ maxWidth: 260 }}
            />

            {planValidationError && (
              <Alert severity="error" variant="outlined">
                {planValidationError}
              </Alert>
            )}

            <Stack direction="row" spacing={2} sx={{ alignItems: "center" }}>
              <Button type="submit" variant="contained" disabled={planSaveState === "saving"}>
                Save plan
              </Button>
              <SaveNotice state={planSaveState} />
            </Stack>
          </Stack>
        </SettingsCard>

        <SettingsCard id="settings-currency-heading" title="Your billing currency">
          <Hint>
            Which currency is your Google Workspace invoice in? We hold Google's published list
            prices in EUR only, so in USD or GBP each licence shows as not priced until you enter
            the rate you pay below. We never convert a price. Changing this reprices every scan we
            keep, and rates you entered in the old currency stop applying.
          </Hint>
          <Stack component="form" onSubmit={handleSaveCurrency} spacing={2.5} sx={{ maxWidth: 520 }}>
            {/* Native, like the seat filter: the browser's own control. */}
            <TextField
              select
              id="settings-billing-currency"
              label="Invoice currency"
              value={currency}
              onChange={(event) => setCurrency(event.target.value as Currency)}
              slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}
              sx={{ maxWidth: 200 }}
            >
              {CURRENCY_OPTIONS.map((option) => (
                <option key={option} value={option}>
                  {option}
                </option>
              ))}
            </TextField>
            <Stack direction="row" spacing={2} sx={{ alignItems: "center" }}>
              <Button
                type="submit"
                variant="contained"
                disabled={currencySaveState === "saving" || currency === session.currency}
              >
                Save currency
              </Button>
              <SaveNotice state={currencySaveState} />
            </Stack>
          </Stack>
        </SettingsCard>

        <SettingsCard id="settings-price-heading" title="Price overrides">
          <Hint>
            Google's licensing API tells us which SKU a seat holds, not what you pay for it. Until
            you declare a rate,{" "}
            <Box
              component="span"
              data-provenance="estimated"
              title={ESTIMATE_SOURCE}
              aria-description={ESTIMATE_SOURCE}
              sx={{ textDecorationLine: "underline", textDecorationStyle: "dotted", textUnderlineOffset: "0.2em" }}
            >
              we estimate a SKU's price from Google's published list price
            </Box>
            . Saving a rate here marks that SKU <strong>admin-declared</strong> everywhere its cost
            is shown; <strong>Use the list price</strong> takes a declared rate back.
          </Hint>

          <SkuPriceList
            refreshKey={pricesVersion}
            // The saved plan, not the radio still being chosen above.
            planType={session.planType}
            onPick={(sku) => {
              setSkuId(sku.skuId);
              setPriceInput(sku.declaredPrice ? formatMoney(sku.declaredPrice).replace(/,/g, "") : "");
              setPriceValidationError(null);
              setPriceSaveState("idle");
              priceInputRef.current?.focus();
            }}
          />

          <Stack component="form" onSubmit={handleSavePrice} spacing={2.5} sx={{ maxWidth: 520 }}>
            <TextField
              id="settings-sku-id"
              label="SKU id"
              value={skuId}
              onChange={(event) => setSkuId(event.target.value)}
            />
            <TextField
              id="settings-price-input"
              label={`Monthly price you actually pay, in ${session.currency}`}
              placeholder="12.34"
              value={priceInput}
              onChange={(event) => setPriceInput(event.target.value)}
              inputRef={priceInputRef}
              slotProps={{ htmlInput: { inputMode: "decimal" }, inputLabel: { shrink: true } }}
            />

            {priceValidationError && (
              <Alert severity="error" variant="outlined">
                {priceValidationError}
              </Alert>
            )}

            <Stack direction="row" spacing={2} sx={{ alignItems: "center" }}>
              <Button type="submit" variant="contained" disabled={priceSaveState === "saving"}>
                Save price
              </Button>
              <Button type="button" onClick={handleClearPrice} disabled={priceSaveState === "saving"}>
                Use the list price
              </Button>
              <SaveNotice state={priceSaveState} />
            </Stack>
          </Stack>
        </SettingsCard>

        <SettingsCard id="settings-export-heading" title="Export">
          <Hint>
            A spreadsheet of every seat this scan judged, with its state, licence cost and
            provenance — for keeping or forwarding, not for acting on here.
          </Hint>
          {scanStatus === "FAILED" ? (
            <Typography component="p" variant="body2" sx={{ borderLeft: 3, borderColor: "warning.main", pl: 1.5 }}>
              This scan didn't finish, so there's no seat list to export. Reload the page to start
              a new one.
            </Typography>
          ) : isLocked(billing) ? (
            <PaidButton label="Download seats as CSV" variant="outlined" />
          ) : (
            <Button href={exportUrl(jobId)} variant="outlined" startIcon={<DownloadRoundedIcon />}>
              Download seats as CSV
            </Button>
          )}
        </SettingsCard>

        <DisconnectSection primaryDomain={session.primaryDomain} onDisconnected={onDisconnected} />
      </Stack>
    </Box>
  );
}

export default Settings;
