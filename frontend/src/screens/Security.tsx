/**
 * Account hygiene (docs/FEATURES.md, Batch 4 feature 4): 2-step verification, admin roles,
 * password strength and length, less secure app access, and third-party app authorisations, from
 * the Accounts usage report the product already reads. No new permission.
 *
 * Facts, not alarms. This is a complement to the licence view, not a security suite, so the copy
 * states counts plainly and makes no severity claims. The one rule that matters: **unknown is its
 * own answer.** A person Google did not report on, or a value we don't recognise, is shown as
 * "Unknown" and counted as unknown -- never as compliant, and never as a problem.
 *
 * Rule 8: we change nothing without the admin's explicit approval of that specific change. This
 * screen has no action at all (the only control filters the list), and it says what is true in
 * agent step 1, where no Google write exists: the same promise as the Connect screen.
 */
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { HygieneDto, HygieneSummary, SeatHygieneDto, Tally } from "../api/types";
import { formatLongDate } from "../format/date";
import { useHashScroll } from "../hooks/useHashScroll";
import AdminAccountsTable from "./AdminAccountsTable";
import AdminLogSection from "./AdminLogSection";
import AdminRolesList from "./AdminRolesList";
import AuthorizedAppsList from "./AuthorizedAppsList";
import DriveSharingSection from "./DriveSharingSection";
import TokenLogSection from "./TokenLogSection";
import AlertCenterSection from "./AlertCenterSection";
import MobileDevicesSection from "./MobileDevicesSection";
import GroupsAuditSection from "./GroupsAuditSection";
import ForwardingSection from "./ForwardingSection";
import GoogleFlaggedSection from "./GoogleFlaggedSection";
import MailAuthCard from "./MailAuthCard";
import SettingsAuditSection from "./SettingsAuditSection";
import {
  Alert,
  Box,
  Button,
  LinearProgress,
  Paper,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  TextField,
  Typography,
} from "@mui/material";
import Grid from "@mui/material/Grid";
import type { ReactNode } from "react";
import { toneText } from "../theme";

export interface SecurityProps {
  jobId: string;
  /** Refetch when the scan's status moves on, so a view opened mid-scan fills in. */
  scanStatus?: string | null;
  /** Settings audit spec §4: the Admin console settings and the admin roles. Off (the default), Security is exactly as before. */
  securityReadsEnabled?: boolean;
  /** Drive sharing spec §7.2: "Files shared outside your domain". Off (the default), nothing is asked for and nothing is shown. */
  driveSharingEnabled?: boolean;
  /** Token log spec §5: "App requests and recent access changes". Off (the default), nothing is asked for and nothing is shown. */
  tokenLogEnabled?: boolean;
  /** Alert center spec §5: "Google's alerts". Off (the default), nothing is asked for and nothing is shown. */
  alertCenterEnabled?: boolean;
  /** Mobile devices spec §6: "Phones and tablets". Off (the default), nothing is asked for and nothing is shown. */
  mobileDevicesEnabled?: boolean;
  /** Groups audit spec §5: "Groups". Off (the default), nothing is asked for and nothing is shown. */
  groupsAuditEnabled?: boolean;
}

type Load = { kind: "loading" } | { kind: "ok"; value: HygieneDto } | { kind: "unauthenticated" } | { kind: "scanFailed" } | { kind: "error" };

type Filter = "admins" | "no2sv" | "all";

const FILTERS: Array<{ value: Filter; label: string }> = [
  { value: "admins", label: "Admins" },
  { value: "no2sv", label: "Without 2-step verification" },
  { value: "all", label: "Everyone" },
];

const PAGE = 50;

/**
 * Agent step 2: the app makes a Google write only to carry out an approval (a licence released or
 * re-assigned, a user suspended or unsuspended), so the promise is the approval itself. True with
 * approved actions off and on.
 */
const PROMISE =
  "The app changes nothing in your Workspace without your explicit approval of that specific change, and every change it makes is logged with Google's response. Until you approve something, it only reads.";

function Security({
  jobId,
  scanStatus,
  securityReadsEnabled = false,
  driveSharingEnabled = false,
  tokenLogEnabled = false,
  alertCenterEnabled = false,
  mobileDevicesEnabled = false,
  groupsAuditEnabled = false,
}: SecurityProps) {
  const [load, setLoad] = useState<Load>({ kind: "loading" });
  // Spec 2026-11-20 §2.4: Ask Radar's links land here. `admin-changes` is AdminLogSection's own: its card waits on its own fetch.
  useHashScroll(["account-hygiene", "forwarding", "mail-authentication", "authorized-apps"], load.kind !== "loading");

  useEffect(() => {
    let cancelled = false;
    fetchJson<HygieneDto>(`/api/v1/scans/${jobId}/hygiene`).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value) setLoad({ kind: "ok", value: result.value });
      else if (result.kind === "unauthenticated") setLoad({ kind: "unauthenticated" });
      else if (result.kind === "scanFailed") setLoad({ kind: "scanFailed" });
      else setLoad({ kind: "error" });
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, scanStatus]);

  return (
    <Box component="main">
      <Box sx={{ mb: { xs: 2.5, md: 3.5 } }}>
        <Typography variant="overline" component="p" sx={{ color: "primary.main" }}>
          Security
        </Typography>
        <Typography variant="h2" component="h1">
          Account hygiene
        </Typography>
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1 }}>
          {PROMISE}
        </Typography>
      </Box>
      {/* Keyed by the job, as the admin log: one scan's settings never carry over to another. Its own `#settings-audit` scroll. */}
      {securityReadsEnabled && <SettingsAuditSection key={`settings-${jobId}`} jobId={jobId} scanStatus={scanStatus} />}
      {/* Keyed by the job: a previous scan's rows, failure note or six-month request never carry over to another scan. */}
      {/* Spec 2026-11-20 §4.3: Google's own warnings sit above the admin's changes. */}
      <GoogleFlaggedSection key={`flagged-${jobId}`} jobId={jobId} scanStatus={scanStatus} />
      {/* Alert center spec §5.1: Google's alerts right after Google's own warnings, which some of them repeat (ruling 910). */}
      {alertCenterEnabled && <AlertCenterSection key={`alerts-${jobId}`} jobId={jobId} scanStatus={scanStatus} />}
      <AdminLogSection key={jobId} jobId={jobId} scanStatus={scanStatus} />
      {load.kind === "ok" && load.value.forwarding && <ForwardingSection forwarding={load.value.forwarding} />}
      {/* Drive sharing spec §5: after forwarding, keyed by the job; its own `#drive-sharing` scroll. */}
      {driveSharingEnabled && <DriveSharingSection key={`drive-${jobId}`} jobId={jobId} scanStatus={scanStatus} />}
      {/* Groups audit spec §5: after the Drive section, keyed by the job; its own `#groups` scroll. */}
      {groupsAuditEnabled && <GroupsAuditSection key={`groups-${jobId}`} jobId={jobId} scanStatus={scanStatus} />}
      <Box id="account-hygiene">{content(load, securityReadsEnabled)}</Box>
      {securityReadsEnabled && <AdminRolesList key={`roles-${jobId}`} jobId={jobId} scanStatus={scanStatus} />}
      {/* Separate reads with their own states (spec §3.3, §7): shown whatever the account report did. */}
      {load.kind === "ok" && load.value.mailDns && <MailAuthCard mailDns={load.value.mailDns} />}
      {load.kind === "ok" && load.value.apps && <AuthorizedAppsList apps={load.value.apps} />}
      {/* Token log spec §5: right after the app list, keyed by the job; its own `#app-requests` scroll. */}
      {tokenLogEnabled && <TokenLogSection key={`token-${jobId}`} jobId={jobId} scanStatus={scanStatus} />}
      {/* Mobile devices spec §6: last, keyed by the job; its own `#phones` scroll. */}
      {mobileDevicesEnabled && <MobileDevicesSection key={`phones-${jobId}`} jobId={jobId} scanStatus={scanStatus} />}
    </Box>
  );
}

function content(load: Load, roleNames: boolean): ReactNode {
  switch (load.kind) {
    case "loading":
      return <LinearProgress aria-label="Loading account hygiene" />;
    case "unauthenticated":
      return (
        <Alert
          severity="warning"
          variant="outlined"
          action={
            <Button href="/oauth2/authorize" size="small">
              Reconnect Google Workspace
            </Button>
          }
        >
          Your session expired. Reconnect to pick up where you left off.
        </Alert>
      );
    case "scanFailed":
      return (
        <Alert severity="error" variant="outlined">
          This scan stopped before it finished, so there are no account facts for it.
        </Alert>
      );
    case "error":
      return (
        <Alert severity="error" variant="outlined">
          We couldn't load the account facts. Reload to try again.
        </Alert>
      );
    case "ok":
      break;
  }
  const view = load.value;
  if (view.state === "PENDING") {
    return (
      <Box sx={{ maxWidth: 420 }}>
        <Typography component="p" sx={{ mb: 1.5 }}>
          The scan is still running. Account facts appear when it finishes.
        </Typography>
        <LinearProgress aria-hidden />
      </Box>
    );
  }
  if (view.state === "NOT_RECORDED") {
    return (
      <Alert severity="info" variant="outlined">
        This scan ran before account facts were collected. Your next scan will include them.
      </Alert>
    );
  }
  if (view.state === "UNAVAILABLE") {
    return (
      <Alert severity="warning" variant="outlined">
        Google's account report couldn't be read on this scan, so we can't say anything about 2-step verification,
        passwords or app access yet. Your licence figures are not affected.
      </Alert>
    );
  }
  return <Ready view={view} summary={view.summary!} roleNames={roleNames} />;
}

function Ready({ view, summary, roleNames }: { view: HygieneDto; summary: HygieneSummary; roleNames: boolean }) {
  const [filter, setFilter] = useState<Filter>("admins");
  const [showAll, setShowAll] = useState(false);

  const rows = view.seats.filter((s) =>
    filter === "admins"
      ? s.admin === true
      : filter === "no2sv"
        ? s.twoSvEnrolled === false && !s.suspended && !s.archived
        : true,
  );
  const shown = showAll ? rows : rows.slice(0, PAGE);

  return (
    <Box>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 2.5 }}>
        From Google's account report for {formatLongDate(view.reportDate!)}. "Unknown" means Google didn't report that
        fact for that person. It is never counted as either answer.
        {inactiveNote(summary)}
      </Typography>

      <Grid container spacing={2} sx={{ mb: 3 }}>
        <Fact label="Admins with 2-step verification" tally={summary.adminsTwoSvEnrolled} of="admins" />
        <Fact label="Enrolled in 2-step verification" tally={summary.twoSvEnrolled} of="people" />
        <Fact label="2-step verification enforced" tally={summary.twoSvEnforced} of="people" />
        <Fact label="Strong password" tally={summary.strongPassword} of="people" />
        <Fact label="Password meets the length policy" tally={summary.passwordLengthCompliant} of="people" />
        <Fact label="Less secure app access allowed" tally={summary.lessSecureAppsAllowed} of="people" goodWhen="no" />
        <Grid size={{ xs: 12, sm: 6, md: 4 }}>
          <Paper variant="outlined" sx={{ p: 2, height: "100%" }}>
            <Typography variant="h4" component="p">
              {summary.totalAuthorizedApps}
            </Typography>
            <Typography component="p" variant="body2">
              Third-party app authorisations
            </Typography>
            <Typography component="p" variant="caption" sx={{ color: "text.secondary" }}>
              across {summary.seatsWithAuthorizedApps.yes} {plural(summary.seatsWithAuthorizedApps.yes, "person", "people")}
              {unknownNote(summary.seatsWithAuthorizedApps.unknown)}
            </Typography>
          </Paper>
        </Grid>
      </Grid>

      <Box sx={{ display: "flex", flexWrap: "wrap", gap: 2, alignItems: "center", mb: 1.5 }}>
        <TextField
          select
          size="small"
          label="Show"
          value={filter}
          onChange={(e) => {
            setFilter(e.target.value as Filter);
            setShowAll(false);
          }}
          slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}
          sx={{ minWidth: 240 }}
        >
          {FILTERS.map((f) => (
            <option key={f.value} value={f.value}>
              {f.label}
            </option>
          ))}
        </TextField>
        <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
          {rows.length} {plural(rows.length, "person", "people")}
        </Typography>
      </Box>

      {rows.length === 0 ? (
        <Typography component="p">
          {filter === "admins"
            ? "No one is known to hold an admin role."
            : filter === "no2sv"
              ? "No one is known to be without 2-step verification."
              : "No one to show."}
        </Typography>
      ) : (
        <TableContainer component={Paper} variant="outlined">
          <Table size="small" aria-label="Account hygiene" sx={{ minWidth: 820 }}>
            <TableHead>
              <TableRow>
                <TableCell>Person</TableCell>
                <TableCell align="right">Admin roles</TableCell>
                <TableCell>2SV enrolled</TableCell>
                <TableCell>2SV enforced</TableCell>
                <TableCell>Password</TableCell>
                <TableCell>Length policy</TableCell>
                <TableCell>Less secure apps</TableCell>
                <TableCell align="right">Third-party apps</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {shown.map((s) => (
                <SeatRow key={s.seatId} seat={s} roleNames={roleNames} />
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
      {rows.length > PAGE && (
        <Button size="small" sx={{ mt: 1.5 }} onClick={() => setShowAll((v) => !v)}>
          {showAll ? `Show the first ${PAGE}` : `Show all ${rows.length}`}
        </Button>
      )}

      <Box sx={{ mt: 3 }}>
        <AdminAccountsTable admins={view.admins ?? []} view={view.adminAccounts} strengthRead={view.strengthRead} reportDate={view.reportDate} />
      </Box>
    </Box>
  );
}

/**
 * One hygiene fact as a share of the people Google reported on, with a bar whose colour says how
 * healthy that share is. `goodWhen` is "no" for a fact that is bad when true (less secure app
 * access allowed). Unknown is never counted as either answer, so it is outside the bar too.
 */
function Fact({
  label,
  tally,
  of,
  goodWhen = "yes",
}: {
  label: string;
  tally: Tally;
  of: "admins" | "people";
  goodWhen?: "yes" | "no";
}) {
  const known = tally.yes + tally.no;
  const goodShare = known === 0 ? null : (goodWhen === "yes" ? tally.yes : tally.no) / known;
  const tone = goodShare === null ? null : goodShare >= 0.95 ? "success" : goodShare >= 0.7 ? "warning" : "error";
  return (
    <Grid size={{ xs: 12, sm: 6, md: 4 }}>
      <Paper variant="outlined" sx={{ p: 2, height: "100%" }} data-tone={tone ?? "unknown"}>
        <Stack direction="row" sx={{ justifyContent: "space-between", alignItems: "baseline" }}>
          <Typography variant="h4" component="p">
            {known === 0 ? "Unknown" : `${tally.yes} of ${known}`}
          </Typography>
          {tone && (
            <Typography component="span" variant="caption" sx={{ color: toneText(tone), fontWeight: 600 }}>
              {tone === "success" ? "Good" : tone === "warning" ? "Needs attention" : "At risk"}
            </Typography>
          )}
        </Stack>
        <Typography component="p" variant="body2">
          {label}
        </Typography>
        {goodShare !== null && tone && (
          <LinearProgress
            variant="determinate"
            value={Math.round(goodShare * 100)}
            color={tone}
            aria-label={`${label}: ${Math.round(goodShare * 100)}% in good shape`}
            sx={{ my: 1, height: 6, borderRadius: 3 }}
          />
        )}
        <Typography component="p" variant="caption" sx={{ color: "text.secondary" }}>
          {known === 0
            ? `Google didn't report this for any of the ${of}.`
            : `Out of the ${of} Google reported on${unknownNote(tally.unknown)}`}
        </Typography>
      </Paper>
    </Grid>
  );
}

function SeatRow({ seat, roleNames }: { seat: SeatHygieneDto; roleNames: boolean }) {
  return (
    <TableRow>
      <TableCell component="th" scope="row" sx={{ overflowWrap: "anywhere", minWidth: 200 }}>
        {seat.primaryEmail}
        {(seat.suspended || seat.archived) && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
            {seat.archived ? "Archived" : "Suspended"}
          </Typography>
        )}
        {!seat.inReport && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
            Not in Google's report
          </Typography>
        )}
      </TableCell>
      <TableCell align="right">
        {adminRoles(seat)}
        {/* Settings audit spec §2: the roles by name, with the feature on and the roles read. An empty list adds nothing: never "no role". */}
        {roleNames && seat.roleNames && seat.roleNames.length > 0 && (
          <Box component="span" sx={{ display: "block" }}>
            {seat.roleNames.map((name, i) => (
              // By position: two assignments can carry the same name (one role for two units).
              <Typography key={i} component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
                {name}
              </Typography>
            ))}
          </Box>
        )}
      </TableCell>
      <TableCell>{yesNo(seat.twoSvEnrolled)}</TableCell>
      <TableCell>{yesNo(seat.twoSvEnforced)}</TableCell>
      <TableCell>{password(seat)}</TableCell>
      <TableCell>{seat.passwordLengthCompliant === null ? "Unknown" : seat.passwordLengthCompliant ? "Meets it" : "Doesn't meet it"}</TableCell>
      <TableCell>{yesNo(seat.lessSecureAppsAllowed, "Allowed", "Not allowed")}</TableCell>
      <TableCell align="right">{seat.authorizedApps ?? "Unknown"}</TableCell>
    </TableRow>
  );
}

/** Suspended and archived accounts cannot sign in, so they are listed but never tallied (B7). */
function inactiveNote(summary: HygieneSummary): string {
  const parts = [
    summary.suspendedCount > 0 ? `${summary.suspendedCount} suspended` : null,
    summary.archivedCount > 0 ? `${summary.archivedCount} archived` : null,
  ].filter((p): p is string => p !== null);
  if (parts.length === 0) return "";
  const total = summary.suspendedCount + summary.archivedCount;
  return ` ${parts.join(" and ")} ${total === 1 ? "account is" : "accounts are"} listed but not counted: they can't sign in.`;
}

/** The role count when Google reported it; otherwise what the Directory said about the person. */
function adminRoles(seat: SeatHygieneDto): string | number {
  if (seat.adminRoles !== null) return seat.adminRoles;
  if (seat.admin === true) return "Admin";
  if (seat.admin === false) return 0;
  return "Unknown";
}

function yesNo(value: boolean | null, yes = "Yes", no = "No"): string {
  return value === null ? "Unknown" : value ? yes : no;
}

function password(seat: SeatHygieneDto): string {
  if (seat.passwordStrength === "STRONG") return "Strong";
  if (seat.passwordStrength === "WEAK") return "Weak";
  // A label Google sent that we don't interpret is shown as Google's own word, marked unknown.
  return seat.passwordStrengthRaw ? `Unknown (Google: ${seat.passwordStrengthRaw})` : "Unknown";
}

function unknownNote(unknown: number): string {
  return unknown > 0 ? `; ${unknown} unknown` : "";
}

function plural(n: number, one: string, many: string): string {
  return n === 1 ? one : many;
}

export default Security;
