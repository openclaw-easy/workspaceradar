/**
 * "Your domain as I see it" (agent step 3 spec §3): what the agent read from the last scan, and
 * three closed questions whose answers sharpen every briefing. Nothing is optimistic: a save says
 * "Saved." only once the server has said so, and a failure says why. Any saved answer also marks
 * the card answered, but it stays open until Done so the admin sees the result.
 */
import { Alert, Box, Button, Card, Checkbox, FormControlLabel, FormGroup, Stack, TextField, Typography } from "@mui/material";
import { type ReactElement, useEffect, useState } from "react";
import { type FetchResult, fetchJson } from "../api/client";
import type { Currency, PlanType, PlanUpdateRequestDto, PreferenceRequestDto, ProfileDto, ProfileSeatDto } from "../api/types";
import { formatLongDate } from "../format/date";
import { formatMoney } from "../format/money";

export interface ProfileCardProps {
  planType: PlanType;
  renewalDate: string | null;
  onPlanSaved: (planType: PlanType, renewalDate: string | null) => void;
}

type Load = { kind: "loading" } | { kind: "hidden" } | { kind: "ok"; profile: ProfileDto };

const JSON_HEADERS = { "Content-Type": "application/json" };
const LEAVE_REASON = "Leave alone (told on Home)";

function failureText(result: FetchResult<unknown>): string {
  if (result.kind === "unauthenticated") return "Your session has ended. Sign in again.";
  if (result.kind === "error" && result.status === 0) return "I couldn't reach the server. Check your connection and try again.";
  if (result.kind === "error" && result.status === 409) return "Only the admin who connected this domain can answer this.";
  return "That didn't save. Try again in a minute.";
}

function planLine(planType: PlanType, renewalDate: string | null): string {
  if (planType === "FLEXIBLE") return "You're on the Flexible plan.";
  if (planType === "ANNUAL_COMMITMENT") {
    return renewalDate ? `You're on an annual plan, renewing on ${formatLongDate(renewalDate)}.` : "You're on an annual plan.";
  }
  return "I'm assuming an annual plan, the lower figure, so I never overstate a saving.";
}

const isCurrency = (c: string | null): c is Currency => c === "EUR" || c === "USD" || c === "GBP";

function seatLabel(seat: ProfileSeatDto): string {
  const parts = [seat.email];
  if (seat.skuName) parts.push(seat.skuName);
  if (seat.monthlyMinor !== null && isCurrency(seat.currency)) {
    parts.push(`${formatMoney({ minorUnits: seat.monthlyMinor, currency: seat.currency })} ${seat.currency} a month`);
  }
  return parts.join(" · ");
}

/**
 * The card's whole state, held by a parent that does not remount (Home), so that the dashboard
 * swapping branches while a plan save reprices the scan cannot reset the card or lose "Saved.".
 */
export function useProfileCard({ enabled = true, planType, renewalDate, onPlanSaved }: ProfileCardProps & { enabled?: boolean }): ReactElement | null {
  const [load, setLoad] = useState<Load>({ kind: "loading" });
  const [askingDate, setAskingDate] = useState(false);
  const [date, setDate] = useState("");
  const [ticked, setTicked] = useState<Set<string>>(new Set());
  const [left, setLeft] = useState<Set<string>>(new Set());
  const [busy, setBusy] = useState(false);
  const [planNote, setPlanNote] = useState<string | null>(null);
  const [leaveNote, setLeaveNote] = useState<string | null>(null);
  const [footerError, setFooterError] = useState<string | null>(null);
  // The plan as last saved from this card; before a save, the session's.
  const [saved, setSaved] = useState<{ planType: PlanType; renewalDate: string | null } | null>(null);
  const plan = saved ?? { planType, renewalDate };

  useEffect(() => {
    if (!enabled) return;
    let cancelled = false;
    fetchJson<ProfileDto | null>("/api/v1/agent/profile").then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value && !result.value.answered) setLoad({ kind: "ok", profile: result.value });
      else setLoad({ kind: "hidden" });
    });
    return () => {
      cancelled = true;
    };
  }, [enabled]);

  const profile = load.kind === "ok" ? load.profile : null;
  const idle = (profile?.idleSeats ?? []).filter((s) => !left.has(s.seatId));

  const markAnswered = () => fetchJson<null>("/api/v1/agent/profile/answered", { method: "PUT" });

  async function savePlan(next: PlanType, nextDate: string | null) {
    setBusy(true);
    setPlanNote(null);
    const body: PlanUpdateRequestDto = { planType: next, renewalDate: nextDate };
    const result = await fetchJson<null>("/api/v1/tenant/plan", { method: "PUT", headers: JSON_HEADERS, body: JSON.stringify(body) });
    if (result.kind === "ok") {
      setSaved({ planType: next, renewalDate: nextDate });
      setAskingDate(false);
      onPlanSaved(next, nextDate);
      await markAnswered();
      setPlanNote("Saved.");
    } else setPlanNote(failureText(result));
    setBusy(false);
  }

  async function leaveAlone() {
    setBusy(true);
    setLeaveNote(null);
    const done: string[] = [];
    let failure: string | null = null;
    for (const seat of idle.filter((s) => ticked.has(s.seatId))) {
      const body: PreferenceRequestDto = { kind: "IGNORE_SEAT", value: seat.seatId, reason: LEAVE_REASON };
      const result = await fetchJson<unknown>("/api/v1/agent/preferences", { method: "POST", headers: JSON_HEADERS, body: JSON.stringify(body) });
      if (result.kind === "ok") done.push(seat.seatId);
      else {
        failure = failureText(result);
        break;
      }
    }
    if (done.length > 0) {
      setLeft((prev) => new Set([...prev, ...done]));
      setTicked((prev) => new Set([...prev].filter((id) => !done.includes(id))));
      await markAnswered();
    }
    setLeaveNote(failure ?? "Saved.");
    setBusy(false);
  }

  async function finish() {
    setBusy(true);
    setFooterError(null);
    const result = await markAnswered();
    setBusy(false);
    if (result.kind === "ok") setLoad({ kind: "hidden" });
    else setFooterError(failureText(result));
  }

  if (profile === null) return null;
  const judged = profile.seats - profile.notJudged;

  return (
    <Card component="section" aria-labelledby="profile-card-title" variant="outlined" sx={{ p: { xs: 2, md: 3 }, mb: 2.5 }}>
      <Typography id="profile-card-title" variant="h3" component="h2" sx={{ mb: 1.5 }}>
        Your domain as I see it
      </Typography>
      <Stack component="ul" spacing={0.5} sx={{ m: 0, mb: 2.5, p: 0, listStyle: "none" }}>
        {profile.skus.map((s) => (
          <Typography component="li" key={s.skuId}>
            {s.count} × {s.name}
          </Typography>
        ))}
        {(profile.archived ?? []).map((s) => (
          <Typography component="li" key={`archived-${s.skuId}`}>
            {s.count} archived {s.count === 1 ? "account" : "accounts"} on {s.name}
          </Typography>
        ))}
        {(profile.vaultFormerEmployees ?? 0) > 0 && (
          <Typography component="li">
            {profile.vaultFormerEmployees} {profile.vaultFormerEmployees === 1 ? "seat" : "seats"} on Vault Former Employee
          </Typography>
        )}
        <Typography component="li">
          {judged} of {profile.seats} seats judged{profile.notJudged > 0 ? ` · ${profile.notJudged} I couldn't judge` : ""}
        </Typography>
        <Typography component="li">
          {profile.adminRoles} admin {profile.adminRoles === 1 ? "role" : "roles"}
          {profile.soleSuperAdmin ? " · only one super admin" : ""}
        </Typography>
        <Typography component="li">{planLine(plan.planType, plan.renewalDate)}</Typography>
      </Stack>

      <Box component="section" aria-labelledby="profile-q-plan" sx={{ mb: 2.5 }}>
        <Typography id="profile-q-plan" component="h3" variant="subtitle1" sx={{ fontWeight: 600, mb: 1 }}>
          Which plan are you on?
        </Typography>
        <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: "wrap" }}>
          <Button variant="outlined" disabled={busy} onClick={() => savePlan("FLEXIBLE", null)}>
            Flexible
          </Button>
          <Button variant="outlined" disabled={busy} onClick={() => setAskingDate(true)}>
            Annual commitment
          </Button>
          <Button variant="outlined" disabled={busy} onClick={() => savePlan("UNKNOWN", null)}>
            I don't know
          </Button>
        </Stack>
        {askingDate && (
          <Stack direction="row" spacing={1} useFlexGap sx={{ mt: 1.5, alignItems: "flex-end", flexWrap: "wrap" }}>
            <TextField
              type="date"
              size="small"
              label="When does it renew?"
              value={date}
              onChange={(e) => setDate(e.target.value)}
              slotProps={{ inputLabel: { shrink: true } }}
            />
            <Button variant="contained" disabled={busy || date === ""} onClick={() => savePlan("ANNUAL_COMMITMENT", date)}>
              Save
            </Button>
          </Stack>
        )}
        {planNote && (
          <Typography role={planNote === "Saved." ? "status" : "alert"} variant="body2" sx={{ mt: 1, color: planNote === "Saved." ? "text.secondary" : "error.main" }}>
            {planNote}
          </Typography>
        )}
      </Box>

      {idle.length > 0 && (
        <Box component="section" aria-labelledby="profile-q-leave" sx={{ mb: 2.5 }}>
          <Typography id="profile-q-leave" component="h3" variant="subtitle1" sx={{ fontWeight: 600, mb: 1 }}>
            Should I leave any of these alone? Shared mailboxes and archive accounts often look idle.
          </Typography>
          <FormGroup>
            {idle.map((seat) => (
              <FormControlLabel
                key={seat.seatId}
                label={seatLabel(seat)}
                control={
                  <Checkbox
                    checked={ticked.has(seat.seatId)}
                    onChange={(e) =>
                      setTicked((prev) => {
                        const next = new Set(prev);
                        if (e.target.checked) next.add(seat.seatId);
                        else next.delete(seat.seatId);
                        return next;
                      })
                    }
                  />
                }
              />
            ))}
          </FormGroup>
          <Button variant="outlined" sx={{ mt: 1 }} disabled={busy || ticked.size === 0} onClick={leaveAlone}>
            Leave these alone
          </Button>
        </Box>
      )}
      {leaveNote && (
        <Typography role={leaveNote === "Saved." ? "status" : "alert"} variant="body2" sx={{ mb: 1.5, color: leaveNote === "Saved." ? "text.secondary" : "error.main" }}>
          {leaveNote}
        </Typography>
      )}

      {footerError && (
        <Alert severity="error" variant="outlined" sx={{ mb: 1.5 }}>
          {footerError}
        </Alert>
      )}
      <Stack direction="row" spacing={1}>
        <Button variant="contained" disabled={busy} onClick={finish}>
          Done
        </Button>
        <Button disabled={busy} onClick={finish}>
          Not now
        </Button>
      </Stack>
    </Card>
  );
}
