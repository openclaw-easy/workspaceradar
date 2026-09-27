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
 * The currency mismatch (brief's first test). `TenantSettingsController.updatePrice` 400s when
 * a price override's currency does not match the tenant's own (Batch 2's fix-round item 2) --
 * this screen must not make the admin discover that from a failed request. The price-currency
 * `<select>` defaults to the tenant's own currency, but stays a real, changeable control (an
 * admin can select the wrong one), so the mismatch is caught and reported HERE, before
 * `fetchJson` is ever called -- see `handleSavePrice`'s currency check, which runs before the
 * money parser and before the fetch.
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
import { type FormEvent, type ReactNode, useState } from "react";
import { fetchJson } from "../api/client";
import type {
  Currency,
  PlanType,
  PlanUpdateRequestDto,
  PriceOverrideRequestDto,
  ScanStatus,
  SessionDto,
} from "../api/types";
import { parseMoneyInputMinorUnits } from "../format/money";
import { ESTIMATE_SOURCE } from "../lib/copy";
import DisconnectSection, { type DisconnectOutcome } from "./DisconnectSection";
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
}

const PLAN_OPTIONS: Array<{ value: PlanType; label: string }> = [
  { value: "UNKNOWN", label: "Not sure yet" },
  { value: "FLEXIBLE", label: "Flexible plan" },
  { value: "ANNUAL_COMMITMENT", label: "Annual or multi-year commitment plan" },
];

const CURRENCY_OPTIONS: Currency[] = ["EUR", "USD", "GBP"];

type SaveState = "idle" | "saving" | "saved" | "error";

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

function Settings({ session, jobId, scanStatus = null, onSessionChange, onDisconnected }: SettingsProps) {
  const [planType, setPlanType] = useState<PlanType>(session.planType);
  const [renewalDate, setRenewalDate] = useState<string>(session.renewalDate ?? "");
  const [planValidationError, setPlanValidationError] = useState<string | null>(null);
  const [planSaveState, setPlanSaveState] = useState<SaveState>("idle");

  const [skuId, setSkuId] = useState("");
  const [priceInput, setPriceInput] = useState("");
  const [priceCurrency, setPriceCurrency] = useState<Currency>(session.currency);
  const [priceValidationError, setPriceValidationError] = useState<string | null>(null);
  const [priceSaveState, setPriceSaveState] = useState<SaveState>("idle");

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
    setPlanSaveState(result.kind === "ok" ? "saved" : "error");
    if (result.kind === "ok") onSessionChange?.({ ...session, ...body });
  }

  async function handleSavePrice(event: FormEvent) {
    event.preventDefault();
    setPriceSaveState("idle");

    if (skuId.trim() === "") {
      setPriceValidationError("Enter the SKU id from your seat list or CSV export.");
      return;
    }

    // Caught here, before `fetchJson` is ever called -- the currency mismatch the backend 400s
    // on (see this file's own doc comment) must never reach the admin as a failed request.
    if (priceCurrency !== session.currency) {
      setPriceValidationError(
        `This tenant bills in ${session.currency}. Choose ${session.currency} to save this rate.`,
      );
      return;
    }

    const monthlyPriceMinor = parseMoneyInputMinorUnits(priceInput);
    if (monthlyPriceMinor === null) {
      setPriceValidationError("Enter a monthly price like 12.34.");
      return;
    }

    setPriceValidationError(null);
    setPriceSaveState("saving");

    const body: PriceOverrideRequestDto = { monthlyPriceMinor, currency: priceCurrency };
    const result = await fetchJson<null>(`/api/v1/tenant/prices/${encodeURIComponent(skuId.trim())}`, {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    setPriceSaveState(result.kind === "ok" ? "saved" : "error");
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
    setPriceSaveState(result.kind === "ok" ? "saved" : "error");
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
                {PLAN_OPTIONS.map((option) => (
                  <FormControlLabel key={option.value} value={option.value} control={<Radio />} label={option.label} />
                ))}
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

          <Stack component="form" onSubmit={handleSavePrice} spacing={2.5} sx={{ maxWidth: 520 }}>
            <TextField
              id="settings-sku-id"
              label="SKU id"
              value={skuId}
              onChange={(event) => setSkuId(event.target.value)}
            />
            <Box>
              <Stack direction={{ xs: "column", sm: "row" }} spacing={2}>
                <TextField
                  id="settings-price-input"
                  label="Monthly price you actually pay"
                  placeholder="12.34"
                  value={priceInput}
                  onChange={(event) => setPriceInput(event.target.value)}
                  slotProps={{ htmlInput: { inputMode: "decimal" }, inputLabel: { shrink: true } }}
                  sx={{ flexGrow: 1 }}
                />
                {/* Native, like the seat filter: the browser's own control. */}
                <TextField
                  select
                  id="settings-price-currency"
                  label="Currency"
                  value={priceCurrency}
                  onChange={(event) => setPriceCurrency(event.target.value as Currency)}
                  slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}
                  sx={{ minWidth: 130 }}
                >
                  {CURRENCY_OPTIONS.map((currency) => (
                    <option key={currency} value={currency}>
                      {currency}
                    </option>
                  ))}
                </TextField>
              </Stack>
              <Typography component="p" variant="caption" sx={{ color: "text.secondary", mt: 0.75 }}>
                This tenant bills in {session.currency}.
              </Typography>
            </Box>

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
