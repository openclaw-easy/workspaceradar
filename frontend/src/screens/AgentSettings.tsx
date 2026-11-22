/**
 * The agent's part of Settings (agent spec §5.3): what it emails and when, whether its emails name
 * people (§3.7), the zone its times are in, and every rule the admin has given it. Mounted by
 * `Settings` only when the session says the agent is on; a 404 here means the server has it off,
 * and nothing renders.
 *
 * Every switch says what it does before it is pressed and what happens next once it is: a routine
 * switched on states when its first email goes and to whom, in the tenant's zone with the zone
 * named. A save the server refused puts the control back where the server still has it, and says
 * why in words the admin can act on.
 *
 * Billing: switching a routine on is paid, switching one off never is (`AgentController.setRoutine`).
 * So a free domain sees the paid plan's button where an off routine's switch would be, and keeps
 * the switch of any routine that is already on, which says nothing is being sent and offers the plan.
 *
 * Nothing here touches the Workspace (Rule 8): every write is a fact about how the agent behaves.
 */
import UndoRoundedIcon from "@mui/icons-material/UndoRounded";
import {
  Alert,
  Autocomplete,
  Box,
  createFilterOptions,
  Button,
  FormControlLabel,
  IconButton,
  Link,
  Skeleton,
  Snackbar,
  Stack,
  Switch,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  TextField,
  Tooltip,
  Typography,
} from "@mui/material";
import { type FormEvent, useEffect, useMemo, useRef, useState } from "react";
import { type FetchResult, fetchJson } from "../api/client";
import type {
  AgentSettingsDto,
  AgentSettingsUpdateDto,
  FindingKind,
  PreferenceDto,
  PreferenceKind,
  PreferenceRequestDto,
  RoutineDto,
  SettingsAuditDto,
} from "../api/types";
import { formatLongDate } from "../format/date";
import { useBilling } from "../hooks/useBilling";
import {
  FINDING_ORDER,
  findingLabel,
  SETTINGS_FINDING_KINDS,
  DRIVE_FINDING_KINDS,
  DEVICE_FINDING_KINDS,
  GROUPS_FINDING_KINDS,
  nextRunText,
  type OfferedRoutine,
  preferenceKindText,
  preferenceValueText,
  ROUTINE_ORDER,
  routineLabel,
  routineUnavailableText,
  routineWhat,
  isSignInAgain,
  SIGN_IN_AGAIN_TEXT,
} from "../lib/agent";
import { useGrantNotice } from "../hooks/useGrantNotice";
import { SECURITY_READ_GRANT_URL_FROM_SETTINGS } from "../lib/actions";
import { ALLOW_IN_GOOGLE, PERMISSIONS_HEADING, type ReadPermission, readPermission } from "../lib/securityCopy";
import { isLocked, PAID_PLAN_NAME } from "../lib/billing";
import { PaidButton } from "./PaidFeature";
import { visuallyHidden } from "../styles/visuallyHidden";
import { type SaveState, saveStateOf } from "../lib/saveState";
import { Hint, SaveNotice, SettingsCard } from "./SettingsParts";
import { SignInAgainAlert, SignInAgainLink } from "./SignInAgain";

export interface AgentSettingsProps {
  /** Where a routine switched on will send: the signed-in admin, as `RoutineSwitch` records it. */
  adminEmail: string | null;
  /** The plan and renewal date as last saved, as one value: the renewal countdown's availability hangs on them. */
  planKey?: string;
  /** Settings audit spec §4.2: the read permission's line under "Permissions". Off (the default), the card is as before. */
  securityReadsEnabled?: boolean;
  /** Drive sharing spec §6.4, §7.2: `DRIVE_FILES_PUBLIC` is offered to mute only with the feature on. */
  driveSharingEnabled?: boolean;
  /** Mobile devices spec §5: the device kinds are offered to mute only with the feature on. */
  mobileDevicesEnabled?: boolean;
  /** Groups audit spec §5: the three groups kinds are offered to mute only with the feature on. */
  groupsAuditEnabled?: boolean;
}

type Loaded = { settings: AgentSettingsDto; routines: RoutineDto[]; prefs: PreferenceDto[] };
type Load = { kind: "loading" } | { kind: "off" } | { kind: "error" } | { kind: "ok"; value: Loaded };

const API = "/api/v1/agent";
const JSON_HEADERS = { "Content-Type": "application/json" };
const MAX_REASON = 200;
const UNSAVED = "That didn't save. Try again in a minute.";

/** When the browser cannot list its zones: the ones most of our admins are in. */
const FALLBACK_TIME_ZONES = [
  "Europe/Berlin",
  "Europe/London",
  "Europe/Dublin",
  "Europe/Paris",
  "America/New_York",
  "America/Los_Angeles",
];

function timeZones(current: string): string[] {
  let zones: string[];
  try {
    zones = Intl.supportedValuesOf("timeZone");
  } catch {
    zones = FALLBACK_TIME_ZONES;
  }
  return zones.includes(current) ? zones : [current, ...zones];
}

/** A zone is found by its id or by its words: "New_York" and "new york" both find America/New_York. */
const filterZones = createFilterOptions<string>({ stringify: (z) => `${z} ${z.replace(/_/g, " ")}` });

const sentenceCase = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

export default function AgentSettings({
  adminEmail,
  planKey,
  securityReadsEnabled = false,
  driveSharingEnabled = false,
  mobileDevicesEnabled = false,
  groupsAuditEnabled = false,
}: AgentSettingsProps) {
  const [load, setLoad] = useState<Load>({ kind: "loading" });
  const [attempt, setAttempt] = useState(0);
  const grantNotice = useGrantNotice();

  useEffect(() => {
    let cancelled = false;
    Promise.all([
      fetchJson<AgentSettingsDto>(`${API}/settings`),
      fetchJson<RoutineDto[]>(`${API}/routines`),
      fetchJson<PreferenceDto[]>(`${API}/preferences`),
    ]).then(([settings, routines, prefs]) => {
      if (cancelled) return;
      if (settings.kind === "notFound") setLoad({ kind: "off" });
      else if (settings.kind === "ok" && routines.kind === "ok" && prefs.kind === "ok" && settings.value && routines.value && prefs.value) {
        setLoad({ kind: "ok", value: { settings: settings.value, routines: routines.value, prefs: prefs.value } });
      } else setLoad({ kind: "error" });
    });
    return () => {
      cancelled = true;
    };
  }, [attempt]);

  if (load.kind === "off") return null;
  if (load.kind === "loading") return <Skeleton variant="rounded" height={220} aria-label="Loading your agent's settings" />;
  if (load.kind === "error") {
    return (
      <Alert
        severity="error"
        variant="outlined"
        action={
          <Button
            color="inherit"
            size="small"
            onClick={() => {
              setLoad({ kind: "loading" });
              setAttempt((n) => n + 1);
            }}
          >
            Retry
          </Button>
        }
      >
        Your agent's settings didn't load.
      </Alert>
    );
  }
  return (
    <>
      {grantNotice && (
        <Alert severity={grantNotice.severity} variant="outlined" role="status">
          {grantNotice.text}
        </Alert>
      )}
      <Loaded
        initial={load.value}
        adminEmail={adminEmail}
        planKey={planKey}
        securityReadsEnabled={securityReadsEnabled}
        driveSharingEnabled={driveSharingEnabled}
        mobileDevicesEnabled={mobileDevicesEnabled}
        groupsAuditEnabled={groupsAuditEnabled}
      />
    </>
  );
}

function Loaded({
  initial,
  adminEmail,
  planKey,
  securityReadsEnabled,
  driveSharingEnabled,
  mobileDevicesEnabled,
  groupsAuditEnabled,
}: {
  initial: Loaded;
  adminEmail: string | null;
  planKey?: string;
  securityReadsEnabled: boolean;
  driveSharingEnabled: boolean;
  mobileDevicesEnabled: boolean;
  groupsAuditEnabled: boolean;
}) {
  const [routines, setRoutines] = useState(initial.routines);
  const [timeZone, setTimeZone] = useState(initial.settings.timeZone);

  // A plan saved on this screen changes what the renewal countdown can do: ask again, as the server now states it.
  const planAsked = useRef(planKey);
  useEffect(() => {
    if (planAsked.current === planKey) return;
    planAsked.current = planKey;
    let cancelled = false;
    void fetchJson<RoutineDto[]>(`${API}/routines`).then((result) => {
      if (!cancelled && result.kind === "ok") setRoutines(result.value);
    });
    return () => {
      cancelled = true;
    };
  }, [planKey]);

  // A new zone moves every scheduled time: ask for the routines again, as the server now states them.
  async function zoneSaved(zone: string) {
    setTimeZone(zone);
    const result = await fetchJson<RoutineDto[]>(`${API}/routines`);
    if (result.kind === "ok") setRoutines(result.value);
  }

  return (
    <>
      <Routines
        routines={routines}
        timeZone={timeZone}
        adminEmail={adminEmail}
        onChange={(r) => setRoutines((all) => all.map((x) => (x.kind === r.kind ? r : x)))}
      />
      <ApprovedActions
        actionsEnabled={initial.settings.actionsEnabled}
        canSuspend={initial.settings.canSuspend}
        suspensionsEnabled={initial.settings.suspensionsEnabled}
        securityReadsEnabled={securityReadsEnabled}
      />
      <NamesInEmail initial={initial.settings.namesInEmail} />
      <TimeZone initial={timeZone} onSaved={(zone) => void zoneSaved(zone)} />
      <Preferences
        initial={initial.prefs}
        securityReadsEnabled={securityReadsEnabled}
        driveSharingEnabled={driveSharingEnabled}
        mobileDevicesEnabled={mobileDevicesEnabled}
        groupsAuditEnabled={groupsAuditEnabled}
      />
    </>
  );
}

// ---- Routines ----

function Routines({
  routines,
  timeZone,
  adminEmail,
  onChange,
}: {
  routines: RoutineDto[];
  timeZone: string;
  adminEmail: string | null;
  onChange: (r: RoutineDto) => void;
}) {
  // Only what is on offer, even if a server ever lists more.
  const sorted = ROUTINE_ORDER.flatMap((kind) => routines.filter((r) => r.kind === kind).map((r) => ({ ...r, kind })));
  return (
    <SettingsCard id="agent-routines-heading" title="What your agent emails you">
      <Hint>
        {adminEmail ? `Every routine emails ${adminEmail}, the address you signed in with. ` : ""}An email reports and
        proposes; nothing in your domain changes until you approve it in the app.
      </Hint>
      <Stack spacing={2}>
        {sorted.map((r) => (
          <RoutineRow key={r.kind} routine={r} timeZone={timeZone} onChange={onChange} />
        ))}
      </Stack>
    </SettingsCard>
  );
}

/** What a routine is doing now, in one sentence. */
function routineStatus(r: RoutineDto, timeZone: string): string {
  if (r.enabled && !r.available) {
    // On and not available: nothing goes until it is, so nothing here may read as if it will.
    return r.unavailableReason === "PAID_FEATURE"
      ? `On, but nothing is being sent: this is part of ${PAID_PLAN_NAME}. It picks up again when you subscribe.`
      : `On, but nothing is being sent. ${routineUnavailableText(r.unavailableReason)}`;
  }
  if (r.enabled) {
    const when =
      nextRunText(r, timeZone) ??
      (r.kind === "CHANGES"
        ? "Sent after the next rescan that finds a change"
        : r.kind === "ADMIN_ALERT"
          ? "Sent after a daily check that finds a high-risk change"
          : "Scheduled");
    return `On. ${when}${r.recipient ? `, to ${r.recipient}` : ""}.`;
  }
  if (!r.available && r.unavailableReason !== "PAID_FEATURE") return routineUnavailableText(r.unavailableReason);
  return "Off. No email is sent.";
}

function RoutineRow({
  routine,
  timeZone,
  onChange,
}: {
  routine: RoutineDto & { kind: OfferedRoutine };
  timeZone: string;
  onChange: (r: RoutineDto) => void;
}) {
  const { billing, refresh } = useBilling();
  const locked = isLocked(billing);
  const [saving, setSaving] = useState(false);
  const [failure, setFailure] = useState<{ text: string; paid: boolean; signIn?: boolean } | null>(null);
  const label = routineLabel(routine.kind);
  const unavailable = !routine.available && routine.unavailableReason !== "PAID_FEATURE";

  async function toggle(enabled: boolean) {
    setSaving(true);
    setFailure(null);
    const result = await fetchJson<RoutineDto>(`${API}/routines/${routine.kind}`, {
      method: "PUT",
      headers: JSON_HEADERS,
      body: JSON.stringify({ enabled }),
    });
    setSaving(false);
    if (result.kind === "ok" && result.value) {
      onChange(result.value);
      return;
    }
    if (result.kind === "error" && result.status === 402) {
      void refresh();
      setFailure({ text: `${label} is part of ${PAID_PLAN_NAME}.`, paid: true });
    } else if (result.kind === "error" && isSignInAgain(result)) {
      setFailure({ text: SIGN_IN_AGAIN_TEXT, paid: false, signIn: true });
    } else if (result.kind === "unauthenticated") {
      setFailure({ text: "Your session has ended, so nothing was saved. Reload the page to sign in again.", paid: false });
    } else {
      setFailure({ text: result.kind === "error" && result.reason ? routineUnavailableText(result.reason) : UNSAVED, paid: false });
    }
  }

  return (
    <Box role="group" aria-label={label}>
      <Stack direction={{ xs: "column", sm: "row" }} spacing={1} sx={{ alignItems: { sm: "center" }, justifyContent: "space-between" }}>
        <Box>
          {locked && !routine.enabled ? (
            <Typography component="p" sx={{ fontWeight: 600 }}>
              {label}
            </Typography>
          ) : (
            <FormControlLabel
              sx={{ m: 0 }}
              control={
                <Switch
                  checked={routine.enabled}
                  disabled={saving || (unavailable && !routine.enabled)}
                  onChange={(e) => void toggle(e.target.checked)}
                  slotProps={{ input: { role: "switch" } }}
                />
              }
              label={<Typography sx={{ fontWeight: 600 }}>{label}</Typography>}
            />
          )}
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            {routineWhat(routine.kind)}
          </Typography>
          <Typography component="p" variant="body2" aria-live="polite" sx={{ fontWeight: routine.enabled ? 500 : 400 }}>
            {routineStatus(routine, timeZone)}
          </Typography>
        </Box>
        {locked && <PaidButton label={routine.enabled ? "Subscribe" : "Turn on"} variant="outlined" size="small" />}
      </Stack>
      {failure && (
        <Alert
          severity={failure.paid ? "info" : failure.signIn ? "warning" : "error"}
          variant="outlined"
          role="alert"
          sx={{ mt: 1 }}
          action={failure.signIn ? <SignInAgainLink /> : undefined}
        >
          {failure.text}
        </Alert>
      )}
    </Box>
  );
}

// ---- Approved actions ----

/** Where Google's permission screen for suspending users starts, and where it returns to. */
const GRANT_HERE = "/oauth2/grant?return=%2Fsettings";

/**
 * Whether the agent can act on an approval at all, and whether it holds Google's permission to
 * suspend users. Both are facts the server states; nothing here changes them, and the permission
 * is only ever granted on Google's own screen. With the security reads on for the tenant, both
 * permissions sit under "Permissions" with the read one first (spec §4.2, ruling 550).
 */
function ApprovedActions({
  actionsEnabled,
  canSuspend,
  suspensionsEnabled,
  securityReadsEnabled,
}: {
  actionsEnabled: boolean;
  canSuspend: boolean;
  suspensionsEnabled: boolean;
  securityReadsEnabled: boolean;
}) {
  const suspendLine = actionsEnabled && suspensionsEnabled && (
    <Typography component="p" sx={{ mt: 1 }}>
      {canSuspend ? (
        "Permission to suspend users: granted"
      ) : (
        <>
          Permission to suspend users: not yet. Google asks for it the first time you approve a suspension; you can also{" "}
          <Link href={GRANT_HERE}>grant it now</Link>.
        </>
      )}
    </Typography>
  );
  return (
    <SettingsCard id="agent-actions-heading" title="Approved actions">
      <Hint>Nothing changes in your domain until you approve that specific change. Each one is logged, with what Google answered.</Hint>
      <Typography component="p" sx={{ fontWeight: 500 }}>
        {actionsEnabled ? "Approved actions: on" : "Approved actions: not yet available in this deployment"}
      </Typography>
      {securityReadsEnabled ? (
        <>
          <Typography variant="h4" component="h3" sx={{ mt: 2.5, mb: 0.5 }}>
            {PERMISSIONS_HEADING}
          </Typography>
          <ReadPermissionLine />
          {suspendLine}
        </>
      ) : (
        suspendLine
      )}
    </SettingsCard>
  );
}

/**
 * "Read settings, org units and admin roles: allowed / partly / not yet", from the scopes Security's settings answer says
 * are missing. Until it answers the line is left out; an answer that does not come says so (unknown is never "allowed").
 */
function ReadPermissionLine() {
  const [state, setState] = useState<ReadPermission | null>(null);
  useEffect(() => {
    let cancelled = false;
    void fetchJson<SettingsAuditDto>("/api/v1/security/settings").then((result) => {
      if (cancelled) return;
      if (result.kind !== "ok" || !result.value || !Array.isArray(result.value.missingScopes)) {
        // Off for the tenant after all (404): nothing to say. Anything else: said as unknown, never as allowed.
        setState(result.kind === "notFound" ? null : "could not check right now");
        return;
      }
      const missing = result.value.missingScopes.length;
      setState(missing === 0 ? "allowed" : missing >= READ_SCOPES ? "not yet" : "partly");
    });
    return () => {
      cancelled = true;
    };
  }, []);
  if (state === null) return null;
  return (
    <Typography component="p" sx={{ mt: 1 }}>
      {readPermission(state)}
      {(state === "partly" || state === "not yet") && (
        <>
          {". "}
          <Link href={SECURITY_READ_GRANT_URL_FROM_SETTINGS}>{ALLOW_IN_GOOGLE}</Link>
        </>
      )}
    </Typography>
  );
}

/** The read grant's three scopes (settings, org units, admin roles). */
const READ_SCOPES = 3;

// ---- Names in email ----

const NAMES_OFF = "Emails describe seats without naming anyone; every button opens the app, where you see the name before you decide.";
const NAMES_ON = "Emails name the seat on each proposal line.";

async function putSettings(body: AgentSettingsUpdateDto): Promise<FetchResult<AgentSettingsDto>> {
  return fetchJson<AgentSettingsDto>(`${API}/settings`, { method: "PUT", headers: JSON_HEADERS, body: JSON.stringify(body) });
}

function NamesInEmail({ initial }: { initial: boolean }) {
  const [on, setOn] = useState(initial);
  const [state, setState] = useState<SaveState>("idle");

  async function toggle(next: boolean) {
    setOn(next);
    setState("saving");
    const result = await putSettings({ namesInEmail: next });
    setState(saveStateOf(result));
    if (result.kind === "ok") setOn(result.value.namesInEmail);
    else setOn(!next);
  }

  return (
    <SettingsCard id="agent-names-heading" title="Names in emails">
      <Hint>Anyone your emails are forwarded to can read them, so by default they name no one. Who switched this, and when, is recorded.</Hint>
      <FormControlLabel
        sx={{ m: 0 }}
        control={
          <Switch
            checked={on}
            disabled={state === "saving"}
            onChange={(e) => void toggle(e.target.checked)}
            slotProps={{ input: { role: "switch", "aria-describedby": "agent-names-help" } }}
          />
        }
        label="Name people in emails"
      />
      <Typography id="agent-names-help" component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5, mb: 1.5, maxWidth: "70ch" }}>
        {on ? NAMES_ON : NAMES_OFF}
      </Typography>
      <SaveNotice state={state} />
    </SettingsCard>
  );
}

// ---- Time zone ----

function TimeZone({ initial, onSaved }: { initial: string; onSaved: (zone: string) => void }) {
  const [zone, setZone] = useState(initial);
  const [state, setState] = useState<SaveState>("idle");
  const [unknown, setUnknown] = useState(false);
  const options = useMemo(() => timeZones(initial), [initial]);

  async function save(next: string) {
    const previous = zone;
    setZone(next);
    setUnknown(false);
    setState("saving");
    const result = await putSettings({ timeZone: next });
    if (result.kind === "ok") {
      setState("saved");
      setZone(result.value.timeZone);
      onSaved(result.value.timeZone);
      return;
    }
    setZone(previous);
    if (result.kind === "error" && result.error === "UNKNOWN_TIME_ZONE") {
      setUnknown(true);
      setState("idle");
    } else setState(saveStateOf(result));
  }

  return (
    <SettingsCard id="agent-zone-heading" title="Time zone">
      <Hint>
        Briefings go out at 07:00 in this zone, and every time your agent states is in it. Google doesn't tell us your
        zone, so set it here; it saves as soon as you pick one.
      </Hint>
      <Stack spacing={1.5} sx={{ maxWidth: 420 }}>
        <Autocomplete
          options={options}
          value={zone}
          disableClearable
          getOptionLabel={(z) => z.replace(/_/g, " ")}
          filterOptions={filterZones}
          onChange={(_, next) => {
            if (next && next !== zone) void save(next);
          }}
          renderInput={(params) => <TextField {...params} label="Time zone" />}
        />
        {unknown && (
          <Alert severity="error" variant="outlined">
            That isn't a time zone we know. Pick one from the list.
          </Alert>
        )}
        <SaveNotice state={state} />
      </Stack>
    </SettingsCard>
  );
}

// ---- What I've been told ----

const KIND_CHOICES: Array<{ value: PreferenceKind; label: string }> = [
  { value: "IGNORE_SEAT", label: "Never propose for a seat" },
  { value: "IGNORE_OU", label: "Never propose in an org unit" },
  { value: "IGNORE_KIND", label: "Ignore a kind of finding" },
];

function addErrorText(result: FetchResult<PreferenceDto>): string {
  if (result.kind === "unauthenticated") return "Your session has ended, so nothing was saved. Reload the page to sign in again.";
  if (result.kind !== "error") return UNSAVED;
  switch (result.error ?? result.reason) {
    case "UNKNOWN_SEAT":
      return "No seat with that address in your last scan.";
    case "UNKNOWN_ORG_UNIT":
      return "An org unit path starts with a slash, like /Contractors.";
    case "UNKNOWN_KIND":
      return "Choose a kind of finding from the list.";
    case "REASON_TOO_LONG":
      return "Keep the reason under 200 characters.";
    case "ALREADY_SET":
      return "That rule is already there.";
    default:
      return UNSAVED;
  }
}

function takenBackText(p: PreferenceDto): string {
  const about = preferenceValueText(p);
  return p.kind === "IGNORE_KIND"
    ? `Rule taken back. I'll report ${about.charAt(0).toLowerCase()}${about.slice(1)} again.`
    : `Rule taken back. I may propose for ${about} again.`;
}

async function postPreference(body: PreferenceRequestDto): Promise<FetchResult<PreferenceDto>> {
  return fetchJson<PreferenceDto>(`${API}/preferences`, { method: "POST", headers: JSON_HEADERS, body: JSON.stringify(body) });
}

function Preferences({
  initial,
  securityReadsEnabled,
  driveSharingEnabled,
  mobileDevicesEnabled,
  groupsAuditEnabled,
}: {
  initial: PreferenceDto[];
  securityReadsEnabled: boolean;
  driveSharingEnabled: boolean;
  mobileDevicesEnabled: boolean;
  groupsAuditEnabled: boolean;
}) {
  const [prefs, setPrefs] = useState(initial);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [notice, setNotice] = useState<{ text: string; undo: PreferenceDto | null; signIn?: boolean } | null>(null);

  async function takeBack(p: PreferenceDto) {
    setBusyId(p.id);
    const result = await fetchJson<void>(`${API}/preferences/${encodeURIComponent(p.id)}`, { method: "DELETE" });
    setBusyId(null);
    // Gone already (404) is what the admin asked for.
    if (result.kind === "ok" || result.kind === "notFound") {
      setPrefs((all) => all.filter((x) => x.id !== p.id));
      setNotice({ text: takenBackText(p), undo: p });
    } else if (result.kind === "error" && isSignInAgain(result)) setNotice({ text: SIGN_IN_AGAIN_TEXT, undo: null, signIn: true });
    else setNotice({ text: UNSAVED, undo: null });
  }

  async function undo(p: PreferenceDto) {
    setNotice(null);
    const result = await postPreference({ kind: p.kind, value: p.value, reason: p.reason });
    if (result.kind === "ok") setPrefs((all) => [...all, result.value]);
    else if (result.kind === "error" && result.reason === "ALREADY_SET") return;
    else if (result.kind === "error" && isSignInAgain(result)) setNotice({ text: SIGN_IN_AGAIN_TEXT, undo: null, signIn: true });
    else setNotice({ text: "The rule couldn't be put back. Add it again below.", undo: null });
  }

  return (
    <SettingsCard id="agent-prefs-heading" title="What I've been told">
      <Hint>
        Rules you gave me, when you declined a proposal for good or added one here. I follow them on every scan; take one
        back and I may propose again.
      </Hint>
      {prefs.length === 0 ? (
        <Typography component="p" sx={{ color: "text.secondary", mb: 2.5 }}>
          Nothing yet. Decline a proposal and tick "never", or add a rule below.
        </Typography>
      ) : (
        <TableContainer sx={{ mb: 2.5 }}>
          <Table size="small" aria-label="What I've been told">
            <TableHead>
              <TableRow>
                <TableCell component="th" scope="col">Rule</TableCell>
                <TableCell component="th" scope="col">About</TableCell>
                <TableCell component="th" scope="col">Why</TableCell>
                <TableCell component="th" scope="col">Added</TableCell>
                <TableCell component="th" scope="col" align="right">
                  <Box component="span" sx={visuallyHidden}>
                    Take back
                  </Box>
                </TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {prefs.map((p) => {
                const kind = preferenceKindText(p.kind);
                const about = preferenceValueText(p);
                return (
                  <TableRow key={p.id}>
                    <TableCell>{kind}</TableCell>
                    <TableCell sx={{ overflowWrap: "anywhere" }}>{about}</TableCell>
                    <TableCell sx={{ color: p.reason ? "text.primary" : "text.secondary" }}>{p.reason ?? "No reason given"}</TableCell>
                    <TableCell sx={{ color: "text.secondary", whiteSpace: "nowrap" }}>
                      {formatLongDate(p.createdAt.slice(0, 10))}
                      {p.createdBy && (
                        <Typography component="span" variant="caption" sx={{ display: "block" }}>
                          by {p.createdBy}
                        </Typography>
                      )}
                    </TableCell>
                    <TableCell align="right">
                      <Tooltip title="Take this rule back">
                        <span>
                          <IconButton
                            aria-label={`Stop following: ${kind}, ${about}`}
                            size="small"
                            disabled={busyId === p.id}
                            onClick={() => void takeBack(p)}
                          >
                            <UndoRoundedIcon fontSize="small" />
                          </IconButton>
                        </span>
                      </Tooltip>
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        </TableContainer>
      )}
      <AddRule
        securityReadsEnabled={securityReadsEnabled}
        driveSharingEnabled={driveSharingEnabled}
        mobileDevicesEnabled={mobileDevicesEnabled}
        groupsAuditEnabled={groupsAuditEnabled}
        onAdded={(p) => setPrefs((all) => [...all.filter((x) => x.id !== p.id), p])} />
      <Snackbar
        open={notice !== null}
        autoHideDuration={8000}
        onClose={(_, why) => {
          if (why !== "clickaway") setNotice(null);
        }}
        message={notice?.text}
        action={
          notice?.undo ? (
            <Button color="inherit" size="small" onClick={() => void undo(notice.undo!)}>
              Undo
            </Button>
          ) : notice?.signIn ? (
            <SignInAgainLink />
          ) : undefined
        }
      />
    </SettingsCard>
  );
}

/**
 * The settings kinds are offered only with the security reads on, and the Drive kind only with Drive sharing on: off, the
 * screen is as before (ruling 542; Drive sharing spec §7.2).
 */
function AddRule({
  onAdded,
  securityReadsEnabled,
  driveSharingEnabled,
  mobileDevicesEnabled,
  groupsAuditEnabled,
}: {
  onAdded: (p: PreferenceDto) => void;
  securityReadsEnabled: boolean;
  driveSharingEnabled: boolean;
  mobileDevicesEnabled: boolean;
  groupsAuditEnabled: boolean;
}) {
  const kinds = FINDING_ORDER.filter(
    (k) =>
      (securityReadsEnabled || !SETTINGS_FINDING_KINDS.includes(k)) &&
      (driveSharingEnabled || !DRIVE_FINDING_KINDS.includes(k)) &&
      (mobileDevicesEnabled || !DEVICE_FINDING_KINDS.includes(k)) &&
      (groupsAuditEnabled || !GROUPS_FINDING_KINDS.includes(k)),
  );
  const [kind, setKind] = useState<PreferenceKind>("IGNORE_SEAT");
  const [value, setValue] = useState("");
  const [findingKind, setFindingKind] = useState<FindingKind | "">("");
  const [reason, setReason] = useState("");
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [replaced, setReplaced] = useState(false);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setReplaced(false);
    const v = kind === "IGNORE_KIND" ? findingKind : value.trim();
    if (!v) {
      setError(
        kind === "IGNORE_SEAT"
          ? "Enter the seat's email address."
          : kind === "IGNORE_OU"
            ? "Enter the org unit path, like /Contractors."
            : "Choose a kind of finding.",
      );
      return;
    }
    setSaving(true);
    setError(null);
    const result = await postPreference({ kind, value: v, reason: reason.trim() || null });
    setSaving(false);
    if (result.kind === "ok") {
      onAdded(result.value);
      setValue("");
      setFindingKind("");
      setReason("");
    } else if (result.kind === "error" && isSignInAgain(result)) setReplaced(true);
    else setError(addErrorText(result));
  }

  return (
    <Box component="form" aria-label="Add a rule" onSubmit={submit} noValidate>
      <Typography component="h3" variant="subtitle1" sx={{ fontWeight: 600, mb: 1 }}>
        Add a rule
      </Typography>
      <Stack direction={{ xs: "column", md: "row" }} spacing={1.5} sx={{ alignItems: { md: "flex-start" } }}>
        <TextField
          select
          id="agent-rule-kind"
          label="Rule"
          value={kind}
          onChange={(e) => {
            setKind(e.target.value as PreferenceKind);
            setError(null);
          }}
          slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}
          sx={{ minWidth: 240 }}
        >
          {KIND_CHOICES.map((c) => (
            <option key={c.value} value={c.value}>
              {c.label}
            </option>
          ))}
        </TextField>
        {kind === "IGNORE_KIND" ? (
          <TextField
            select
            id="agent-rule-finding"
            label="Kind of finding"
            value={findingKind}
            onChange={(e) => setFindingKind(e.target.value as FindingKind | "")}
            slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}
            sx={{ minWidth: 240 }}
          >
            <option value="">Choose…</option>
            {kinds.map((k) => (
              <option key={k} value={k}>
                {sentenceCase(findingLabel(k))}
              </option>
            ))}
          </TextField>
        ) : (
          <TextField
            id="agent-rule-value"
            label={kind === "IGNORE_SEAT" ? "Seat's email address" : "Org unit path"}
            placeholder={kind === "IGNORE_SEAT" ? "name@yourdomain.com" : "/Contractors"}
            type={kind === "IGNORE_SEAT" ? "email" : "text"}
            value={value}
            onChange={(e) => setValue(e.target.value)}
            slotProps={{ inputLabel: { shrink: true } }}
            sx={{ minWidth: 240 }}
          />
        )}
        <TextField
          id="agent-rule-reason"
          label="Why (optional)"
          value={reason}
          onChange={(e) => setReason(e.target.value)}
          slotProps={{ htmlInput: { maxLength: MAX_REASON }, inputLabel: { shrink: true } }}
          sx={{ flexGrow: 1 }}
        />
        <Button type="submit" variant="outlined" disabled={saving} sx={{ alignSelf: { xs: "flex-start", md: "center" } }}>
          Add rule
        </Button>
      </Stack>
      {replaced && <SignInAgainAlert sx={{ mt: 1.5 }} />}
      {error && (
        <Alert severity="error" variant="outlined" sx={{ mt: 1.5 }}>
          {error}
        </Alert>
      )}
    </Box>
  );
}
