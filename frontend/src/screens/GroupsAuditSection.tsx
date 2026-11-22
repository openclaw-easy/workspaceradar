/**
 * Groups audit spec 2026-11-21 §5: Security's "Groups". Which groups anyone on the internet can join or read, which have members
 * outside the domain, and which are owned only by people who have left, from the groups Radar read on this scan. Rendered only
 * when the groups audit is on for the tenant (`SessionDto.groupsAuditEnabled`); off, Security is exactly what it was.
 *
 * Unknown is its own answer: a capped read says "first N of M", a part not read says so, and a state the screen cannot load is
 * never shown as fine. Rule 8: Radar reads groups and changes none; the only button is Google's permission screen, at the app's
 * own `/oauth2/grant` (never an address an answer carried), and every change is the admin's own, in the Admin console.
 */
import { Alert, Box, Button, Card, Chip, LinearProgress, Link, Stack, Typography } from "@mui/material";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { fetchJson } from "../api/client";
import type { GroupDto, GroupsAuditDto } from "../api/types";
import { formatLongDate } from "../format/date";
import { useGrantNotice } from "../hooks/useGrantNotice";
import { useHashScroll } from "../hooks/useHashScroll";
import { GROUPS_READ_GRANT_URL } from "../lib/actions";
import {
  coverageText,
  GROUPS_ALL_CLEAR,
  GROUPS_ALLOW_AGAIN,
  GROUPS_CONSOLE,
  GROUPS_FAILED_FALLBACK,
  GROUPS_HEADING,
  GROUPS_LOAD_FAILED,
  GROUPS_LOADING,
  GROUPS_MEMBERS_PARTIAL,
  GROUPS_MEMBERS_UNREAD,
  GROUPS_NONE,
  GROUPS_OFFER_BUTTON,
  GROUPS_OFFER_HEADING,
  GROUPS_OFFER_TEXT,
  GROUPS_OPEN_CONSOLE,
  GROUPS_PROMISE,
  GROUPS_REFUSED_FALLBACK,
  GROUPS_SCAN_STOPPED,
  GROUPS_SEE_REVIEW,
  GROUPS_SETTINGS_UNREAD,
  GROUPS_WAITING_FALLBACK,
  groupFlags,
  groupsFromScan,
  missingGroupsScopeFallback,
} from "../lib/groupsCopy";
import { visuallyHidden } from "../styles/visuallyHidden";

type Answer = { kind: "ok"; value: GroupsAuditDto } | { kind: "hidden" } | { kind: "scanFailed" } | { kind: "error" };

const SECTION_ID = "groups";
const HEADING_ID = "groups-heading";
const TERMINAL = new Set(["COMPLETE", "PARTIAL", "FAILED"]);
const SHOWN = 10;

/** Shape-checked: anything but the documented answer reads as "could not load", never as an empty, fine list. */
function wellFormed(v: GroupsAuditDto | null | undefined): v is GroupsAuditDto {
  return !!v && typeof v.state === "string" && Array.isArray(v.groups) && Array.isArray(v.missingScopes);
}

export default function GroupsAuditSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  const notice = useGrantNotice("GROUPS_READ");
  const [answer, setAnswer] = useState<{ key: string; value: Answer } | null>(null);
  const [last, setLast] = useState<GroupsAuditDto | null>(null);
  const key = `${jobId}|${scanStatus}`;

  useEffect(() => {
    let cancelled = false;
    fetchJson<GroupsAuditDto>(`/api/v1/security/groups?jobId=${encodeURIComponent(jobId)}`).then((result) => {
      if (cancelled) return;
      let value: Answer;
      if (result.kind === "ok" && wellFormed(result.value)) value = { kind: "ok", value: result.value };
      else if (result.kind === "notFound" || result.kind === "unauthenticated") value = { kind: "hidden" };
      else if (result.kind === "scanFailed") value = { kind: "scanFailed" };
      else value = { kind: "error" };
      if (value.kind === "ok") setLast(value.value);
      setAnswer({ key, value });
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, key]);

  const loading = answer?.key !== key;
  const current = answer?.value ?? null;
  // On a failed reload, what was already shown stays, with the note (never blank, never "fine").
  const data = current?.kind === "ok" ? current.value : current?.kind === "error" ? last : null;
  useHashScroll([SECTION_ID], current !== null && current.kind !== "hidden");

  const noticeRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (notice !== null) noticeRef.current?.focus();
  }, [notice]);

  if (current?.kind === "hidden") return null;
  const offer = data?.state === "OFFER";

  return (
    <Card id={SECTION_ID} variant="outlined" component="section" aria-labelledby={HEADING_ID} sx={{ p: { xs: 2, md: 2.5 }, mb: 3 }}>
      <Typography id={HEADING_ID} variant="h3" component="h2" sx={{ mb: 1 }}>
        {offer ? GROUPS_OFFER_HEADING : GROUPS_HEADING}
      </Typography>
      {notice && (
        <Alert ref={noticeRef} tabIndex={-1} severity={notice.severity} variant="outlined" role="status" sx={{ mb: 1.5 }}>
          {notice.text}
        </Alert>
      )}
      {loading && (
        <Typography component="p" variant="caption" role="status" sx={{ display: "block", color: "text.secondary", mb: 1 }}>
          {GROUPS_LOADING}
        </Typography>
      )}
      {current?.kind === "error" && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {GROUPS_LOAD_FAILED}
        </Alert>
      )}
      {current?.kind === "scanFailed" && (
        <Alert severity="warning" variant="outlined">
          {GROUPS_SCAN_STOPPED}
        </Alert>
      )}
      {data && current?.kind !== "scanFailed" && <Body data={data} scanRunning={scanStatus !== null && !TERMINAL.has(scanStatus)} />}
    </Card>
  );
}

function Body({ data, scanRunning }: { data: GroupsAuditDto; scanRunning: boolean }) {
  const missing = data.state === "OFFER" ? null : <Missing data={data} />;
  switch (data.state) {
    case "OFFER":
      return (
        <>
          <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
            {data.message || GROUPS_OFFER_TEXT}
          </Typography>
          <Button variant="contained" href={GROUPS_READ_GRANT_URL}>
            {GROUPS_OFFER_BUTTON}
          </Button>
        </>
      );
    case "WAITING":
      return (
        <>
          <Typography component="p" variant="body2" role="status">
            {data.message || GROUPS_WAITING_FALLBACK}
          </Typography>
          {scanRunning && <LinearProgress aria-hidden sx={{ mt: 1, maxWidth: 420 }} />}
          {missing}
        </>
      );
    case "REFUSED":
    case "FAILED":
      return (
        <>
          <Alert severity="warning" variant="outlined">
            {data.message || (data.state === "REFUSED" ? GROUPS_REFUSED_FALLBACK : GROUPS_FAILED_FALLBACK)}
          </Alert>
          {missing}
        </>
      );
    case "READ":
    case "PARTIAL":
      return <Read data={data} missing={missing} />;
    default:
      // A state this screen does not know is no answer: said as one, never as fine.
      return (
        <Alert severity="warning" variant="outlined">
          {GROUPS_LOAD_FAILED}
        </Alert>
      );
  }
}

function Read({ data, missing }: { data: GroupsAuditDto; missing: ReactNode }) {
  const [all, setAll] = useState(false);
  const flagged = data.groups.filter((g) => groupFlags(g).some((f) => f.tone !== "default"));
  // The server sends the groups that need a look first.
  const shown = all ? data.groups : data.groups.slice(0, SHOWN);
  // Fix wave M-5: one link to Home, where every review is, rather than one of them by chance.
  const hasReview = Object.values(data.reviewIds ?? {}).some((v) => typeof v === "string");
  return (
    <>
      {data.scanStartedAt && (
        <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mb: 1 }}>
          {groupsFromScan(formatLongDate(data.scanStartedAt.slice(0, 10)))}
        </Typography>
      )}
      <Typography component="p" variant="body2" sx={{ mb: 1 }}>
        {data.listed === 0 && data.listComplete ? GROUPS_NONE : coverageText(data.listed, data.listComplete, data.examined, data.settingsRead, data.membersRead)}
      </Typography>
      {missing}
      {/* Fix wave I-1 (ruling 977): all clear only from a read of every part, settings included. */}
      {data.state === "READ" && data.settingsStatus === "READ" && data.membersStatus === "READ" && data.groups.length > 0 && flagged.length === 0 && (
        <Typography component="p" variant="body2" sx={{ mt: 1 }}>
          {GROUPS_ALL_CLEAR}
        </Typography>
      )}
      {shown.length > 0 && (
        <Box component="ul" sx={{ m: 0, mt: 1.5, pl: 0, listStyle: "none" }}>
          {shown.map((g) => (
            <GroupRow key={g.email} g={g} />
          ))}
        </Box>
      )}
      {data.groups.length > SHOWN && (
        <Button size="small" aria-expanded={all} onClick={() => setAll((v) => !v)}>
          {all ? "Show fewer" : `Show all ${data.groups.length} groups read`}
        </Button>
      )}
      <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1.5 }}>
        {GROUPS_PROMISE}
      </Typography>
      <Stack direction="row" spacing={2} useFlexGap sx={{ flexWrap: "wrap", mt: 0.75 }}>
        {hasReview && (
          <Link href="/home" variant="body2">
            {GROUPS_SEE_REVIEW}
          </Link>
        )}
        <Link href={GROUPS_CONSOLE} target="_blank" rel="noopener noreferrer" variant="body2">
          {GROUPS_OPEN_CONSOLE}
          <Box component="span" sx={visuallyHidden}>
            {" (opens in a new tab)"}
          </Box>
        </Link>
      </Stack>
    </>
  );
}

function GroupRow({ g }: { g: GroupDto }) {
  const flags = groupFlags(g);
  const domains = g.outsideDomains.join(", ") + (g.moreOutsideDomains > 0 ? ` and ${g.moreOutsideDomains} more` : "");
  return (
    <Box component="li" data-group={g.email} sx={{ py: 0.75, borderTop: 1, borderColor: "divider" }}>
      <Typography component="p" variant="body2" sx={{ fontWeight: 600, overflowWrap: "anywhere" }}>
        {g.name && g.name !== g.email ? `${g.name} (${g.email})` : g.email}
      </Typography>
      <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: "wrap", mt: 0.5 }}>
        {flags.map((f) => (
          <Chip key={f.label} size="small" variant="outlined" color={f.tone === "default" ? "default" : f.tone} label={f.label} />
        ))}
        {!g.settingsRead && <Chip size="small" variant="outlined" label={GROUPS_SETTINGS_UNREAD} />}
        {g.membersRead === "UNREAD" && <Chip size="small" variant="outlined" label={GROUPS_MEMBERS_UNREAD} />}
        {g.membersRead === "PARTIAL" && <Chip size="small" variant="outlined" label={GROUPS_MEMBERS_PARTIAL} />}
      </Stack>
      {g.outsideMembers > 0 && domains && (
        <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 0.5, overflowWrap: "anywhere" }}>
          {`Outside members from ${domains}${g.membersRead === "PARTIAL" ? " (at least: not every member was read)" : ""}.`}
        </Typography>
      )}
      {g.leavers.length > 0 && (
        <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 0.5, overflowWrap: "anywhere" }}>
          {`Suspended or archived, still in it: ${g.leavers.join(", ")}.`}
        </Typography>
      )}
    </Box>
  );
}

/** A partial grant names each read Radar was not allowed, with one way to allow them again. */
function Missing({ data }: { data: GroupsAuditDto }) {
  if (data.missingScopes.length === 0) return null;
  return (
    <Alert
      severity="info"
      variant="outlined"
      sx={{ mt: 1.5 }}
      action={
        <Button color="inherit" size="small" href={GROUPS_READ_GRANT_URL}>
          {GROUPS_ALLOW_AGAIN}
        </Button>
      }
    >
      {data.missingScopes.map((m) => (
        <Box key={m.scope} component="span" sx={{ display: "block" }}>
          {m.sentence || missingGroupsScopeFallback(m.scope)}
        </Box>
      ))}
    </Alert>
  );
}
