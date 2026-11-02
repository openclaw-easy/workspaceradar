/**
 * Settings → Plan (docs/superpowers/specs/2026-10-10-billing-design.md §5): free or paid, the tier
 * and why, Upgrade with the monthly or yearly choice and both prices; when paid, the renewal date,
 * "ends on" once it is set to end, and the way to manage the subscription. Nothing at all while
 * billing is dark, so Settings is unchanged until it is switched on; only a subscription Stripe
 * still holds (billing switched off after charging) keeps the section, to manage it.
 *
 * Back from Stripe Checkout (`?checkout=success&session_id=…`): the session is synced once and the
 * billing state polled until it says paid, since the webhook may still be on its way. The query is
 * removed from the address bar so a reload doesn't repeat it. The URL is read purely at mount and
 * cleaned in an effect, so React's StrictMode double render can't lose it.
 *
 * The subscription button says "Manage subscription": Settings allows exactly one removal-worded
 * control (Settings.test.tsx), and cancelling happens on Stripe's page, not here. A free domain
 * still gets it whenever a subscription exists (`status` set): an unpaid or paused one is fixed
 * there, and the checkout refuses to sell a second (409 SUBSCRIPTION_NEEDS_ATTENTION). An incomplete
 * one is not: Stripe lets it change only its metadata and default source. After a declined card,
 * Upgrade goes back to the Checkout it came from.
 */
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import { isSignInAgain } from "../lib/agent";
import { SignInAgainAlert } from "./SignInAgain";
import type { BillingDto, BillingInterval, BillingTier, CheckoutRequestDto, RedirectDto } from "../api/types";
import { formatLongDate } from "../format/date";
import { useBilling } from "../hooks/useBilling";
import { amountText, nextFreeScanText, PAID_PLAN_NAME, priceOf, TIER_NAME, tierReason } from "../lib/billing";
import { Alert, Box, Button, Card, CardContent, FormControlLabel, Radio, RadioGroup, Stack, Typography } from "@mui/material";

export interface PlanSectionProps {
  /** Where the browser goes for Checkout and the portal. A prop so tests can watch it. */
  navigate?: (url: string) => void;
  pollIntervalMs?: number;
  /** Polls before saying activation is taking longer than usual. */
  maxPolls?: number;
}

type CheckoutReturn =
  | { kind: "none" }
  | { kind: "activating"; sessionId: string | null }
  | { kind: "slow" }
  | { kind: "cancelled" };

function checkoutReturnFromUrl(): CheckoutReturn {
  const params = new URLSearchParams(window.location.search);
  const checkout = params.get("checkout");
  if (checkout === "success") return { kind: "activating", sessionId: params.get("session_id") };
  if (checkout === "cancelled") return { kind: "cancelled" };
  return { kind: "none" };
}

function clearCheckoutParams() {
  const params = new URLSearchParams(window.location.search);
  if (!params.has("checkout") && !params.has("session_id")) return;
  params.delete("checkout");
  params.delete("session_id");
  const query = params.toString();
  window.history.replaceState(null, "", `${window.location.pathname}${query ? `?${query}` : ""}${window.location.hash}`);
}

/** Billing's 409 reasons (BillingReasons.kt), each with its own explanation. */
const REFUSAL_COPY: Record<string, string> = {
  ALREADY_PAID: "This domain already has a paid plan; it is shown above.",
  NO_SCAN_YET: "A plan can be chosen once the first scan has finished.",
  SUBSCRIPTION_NEEDS_ATTENTION:
    "This domain already has a subscription waiting on a payment. Update the card under Manage subscription rather than buying a second plan.",
};

/** The same refusal, while an earlier payment attempt is still open at Stripe: nothing to fix, only to wait. */
const STILL_OPEN_COPY =
  "An earlier payment attempt is still open at Stripe, so a new one can't start yet. It clears within a day; try again then.";

/** Stripe statuses of a subscription that has finally ended. */
const ENDED = new Set(["canceled", "incomplete_expired"]);

/** Stripe statuses of a subscription that exists but is not paid, so its card needs fixing in the portal. */
const NEEDS_PAYMENT = new Set(["unpaid", "paused"]);

export default function PlanSection({
  navigate = (url) => window.location.assign(url),
  pollIntervalMs = 2000,
  maxPolls = 10,
}: PlanSectionProps) {
  const { billing, refresh } = useBilling();
  const [checkoutReturn, setCheckoutReturn] = useState<CheckoutReturn>(checkoutReturnFromUrl);
  const [billingInterval, setBillingInterval] = useState<BillingInterval>("MONTH");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [replaced, setReplaced] = useState(false);

  useEffect(clearCheckoutParams, []);

  // Back from Stripe can restore this page from the back/forward cache with `busy` still set.
  useEffect(() => {
    const onPageShow = (event: PageTransitionEvent) => {
      if (event.persisted) setBusy(false);
    };
    window.addEventListener("pageshow", onPageShow);
    return () => window.removeEventListener("pageshow", onPageShow);
  }, []);

  useEffect(() => {
    if (checkoutReturn.kind !== "activating") return;
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const sessionId = checkoutReturn.sessionId;
    void (async () => {
      if (sessionId) {
        await fetchJson<BillingDto>(`/api/v1/billing/checkout/${encodeURIComponent(sessionId)}/sync`, { method: "POST" });
      }
      for (let poll = 0; poll < maxPolls; poll++) {
        if (cancelled) return;
        const fresh = await refresh();
        if (cancelled) return;
        if (fresh?.paid) {
          setCheckoutReturn({ kind: "none" });
          return;
        }
        await new Promise<void>((resolve) => {
          timer = setTimeout(resolve, pollIntervalMs);
        });
      }
      if (!cancelled) setCheckoutReturn({ kind: "slow" });
    })();
    return () => {
      cancelled = true;
      if (timer) clearTimeout(timer);
    };
  }, [checkoutReturn, maxPolls, pollIntervalMs, refresh]);

  async function goTo(path: string, init: RequestInit, failure: string) {
    setBusy(true);
    setError(null);
    setReplaced(false);
    const result = await fetchJson<RedirectDto>(path, init);
    if (result.kind === "ok" && result.value?.url) {
      navigate(result.value.url);
      return;
    }
    setBusy(false);
    if (isSignInAgain(result)) {
      setReplaced(true);
      return;
    }
    const reason = result.kind === "error" && result.status === 409 ? (result.reason ?? "") : "";
    const refused = REFUSAL_COPY[reason];
    if (refused) {
      // The server knows more than this page did: show the plan as it is now, and why.
      const fresh = await refresh();
      setError(reason === "SUBSCRIPTION_NEEDS_ATTENTION" && fresh?.status === "incomplete" ? STILL_OPEN_COPY : refused);
      return;
    }
    setError(failure);
  }

  function upgrade() {
    const body: CheckoutRequestDto = { interval: billingInterval };
    void goTo(
      "/api/v1/billing/checkout",
      { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) },
      "We couldn't open the checkout. Try again in a minute.",
    );
  }

  function manage() {
    void goTo("/api/v1/billing/manage", { method: "POST" }, "We couldn't open the subscription page. Try again in a minute.");
  }

  // Switched off after domains paid: a subscription Stripe still holds stays visible and manageable.
  const heldSubscription = billing !== null && billing.status !== null && !ENDED.has(billing.status);
  if (billing === null || (!billing.enabled && !heldSubscription)) return null;

  return (
    <Card component="section" aria-labelledby="settings-billing-heading">
      <CardContent sx={{ p: { xs: 2.5, md: 3.5 }, "&:last-child": { pb: { xs: 2.5, md: 3.5 } } }}>
        <Typography id="settings-billing-heading" variant="h3" component="h2" sx={{ mb: 1 }}>
          Your WorkspaceRadar plan
        </Typography>
        {!billing.paid && checkoutReturn.kind === "activating" && (
          <Alert severity="info" variant="outlined" sx={{ mb: 2 }}>
            Payment received, your plan is being activated.
          </Alert>
        )}
        {!billing.paid && checkoutReturn.kind === "slow" && (
          <Alert severity="warning" variant="outlined" sx={{ mb: 2 }}>
            Activation is taking longer than usual. Reload this page in a minute; nothing is charged twice.
          </Alert>
        )}
        {!billing.paid && checkoutReturn.kind === "cancelled" && (
          <Alert severity="info" variant="outlined" sx={{ mb: 2 }}>
            Checkout was left before paying, so nothing was charged.
          </Alert>
        )}
        {billing.paid ? (
          <PaidPlan billing={billing} busy={busy} onManage={manage} />
        ) : (
          <FreePlan
            billing={billing}
            billingInterval={billingInterval}
            onInterval={setBillingInterval}
            busy={busy}
            onUpgrade={upgrade}
            onManage={manage}
          />
        )}
        {replaced && <SignInAgainAlert sx={{ mt: 2 }} />}
        {error && (
          <Alert severity="error" variant="outlined" sx={{ mt: 2 }}>
            {error}
          </Alert>
        )}
      </CardContent>
    </Card>
  );
}

function priceLabel(billing: BillingDto, tier: BillingTier, billingInterval: BillingInterval, per: string): string {
  const money = priceOf(billing, tier, billingInterval);
  return money ? `${amountText(money)} ${per}` : "price unavailable";
}

function FreePlan({
  billing,
  billingInterval,
  onInterval,
  busy,
  onUpgrade,
  onManage,
}: {
  billing: BillingDto;
  billingInterval: BillingInterval;
  onInterval: (value: BillingInterval) => void;
  busy: boolean;
  onUpgrade: () => void;
  onManage: () => void;
}) {
  const { tier, licensedUsers } = billing;
  return (
    <Stack spacing={2} sx={{ maxWidth: 560 }}>
      <Typography component="p">Free: one full scan every 30 days, with the savings figure and the seat list.</Typography>
      {billing.status !== null && NEEDS_PAYMENT.has(billing.status) && (
        <Alert severity="warning" variant="outlined">
          A subscription is waiting on a payment, so the paid plan isn&apos;t active. The card can be updated under Manage
          subscription.
        </Alert>
      )}
      {billing.status === "incomplete" && (
        <Alert severity="warning" variant="outlined">
          The last payment didn&apos;t go through, so the paid plan isn&apos;t active. Choose Upgrade to try again.
        </Alert>
      )}
      {billing.status !== null && (
        <Box>
          <Button variant="outlined" onClick={onManage} disabled={busy}>
            Manage subscription
          </Button>
        </Box>
      )}
      {billing.nextFreeScanAt && (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
          {nextFreeScanText(billing.nextFreeScanAt)}
        </Typography>
      )}
      {tier === null || licensedUsers === null ? (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
          {PAID_PLAN_NAME} can be chosen once your first scan has finished: its price depends on how many licensed
          users the domain has.
        </Typography>
      ) : (
        <>
          <Typography component="p">
            {PAID_PLAN_NAME} adds scans any time, weekly rescans with the weekly briefing, approved actions, history, AI seats
            and exports.{" "}
            {tierReason(licensedUsers, tier)}.
          </Typography>
          <RadioGroup
            name="billingInterval"
            aria-label="Billing interval"
            value={billingInterval}
            onChange={(event) => onInterval(event.target.value as BillingInterval)}
          >
            <FormControlLabel value="MONTH" control={<Radio />} label={`Monthly: ${priceLabel(billing, tier, "MONTH", "a month")}`} />
            <FormControlLabel value="YEAR" control={<Radio />} label={`Yearly: ${priceLabel(billing, tier, "YEAR", "a year")}`} />
          </RadioGroup>
          <Box>
            <Button
              variant="contained"
              onClick={onUpgrade}
              disabled={busy || priceOf(billing, tier, billingInterval) === null}
            >
              Upgrade
            </Button>
          </Box>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            Payment is handled by Stripe. Prices include VAT where it applies.
          </Typography>
        </>
      )}
    </Stack>
  );
}

function PaidPlan({ billing, busy, onManage }: { billing: BillingDto; busy: boolean; onManage: () => void }) {
  if (billing.complimentary) {
    return <Typography component="p">{PAID_PLAN_NAME}, complimentary for this domain.</Typography>;
  }
  const tier = billing.subscribedTier;
  const end = billing.currentPeriodEnd ? formatLongDate(billing.currentPeriodEnd.slice(0, 10)) : null;
  const ending = billing.cancelAtPeriodEnd || billing.status === "canceled";
  const per = billing.interval === "YEAR" ? "a year" : "a month";
  const { nextPrice } = billing;
  // While overdue, Stripe may still collect the open invoice, whatever the plan is set to do after it.
  const endingText = billing.status === "past_due" ? `Ends on ${end}.` : `Ends on ${end}; no further charge.`;
  return (
    <Stack spacing={1.5} sx={{ maxWidth: 560 }}>
      <Typography component="p">
        {PAID_PLAN_NAME}
        {tier ? `, ${TIER_NAME[tier]}` : ""},{" "}
        {billing.subscribedAmount
          ? `${amountText(billing.subscribedAmount)} ${per}`
          : billing.interval === "YEAR"
            ? "billed yearly"
            : "billed monthly"}
        .
      </Typography>
      {end && <Typography component="p">{ending ? endingText : `Renews on ${end}.`}</Typography>}
      {nextPrice && (
        <Typography component="p">
          From {formatLongDate(nextPrice.from.slice(0, 10))}: {amountText(nextPrice.amount)} {per}
          {nextPrice.licensedUsers === null ? "" : `, ${nextPrice.licensedUsers} licensed ${nextPrice.licensedUsers === 1 ? "user" : "users"}`}.
        </Typography>
      )}
      {billing.status === "past_due" && (
        <Alert severity="warning" variant="outlined">
          The last payment didn&apos;t go through. Stripe is retrying it; the card can be updated under Manage
          subscription.
        </Alert>
      )}
      <Box>
        <Button variant="outlined" onClick={onManage} disabled={busy}>
          Manage subscription
        </Button>
      </Box>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
        Card, invoices and cancellation are also on link.com, where Stripe sends the receipts.
      </Typography>
    </Stack>
  );
}
