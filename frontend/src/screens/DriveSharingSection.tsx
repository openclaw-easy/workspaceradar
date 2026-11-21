/**
 * Drive sharing spec 2026-11-21 §5: "Files shared outside your domain", after "Mail forwarded outside your domain". From
 * Google's Drive log, per owner: files made public on the web, published, shareable with anyone who has the link, or shared
 * outside the domain, in the last 30 days. A history of changes, not the current state, and the screen says so.
 *
 * Shown only with `DRIVE_SHARING_ENABLED` on: Security does not mount this with the flag off, so nothing is asked for, and an
 * `OFF` answer renders nothing. The one rule: what Radar could not read is never "none". A refused, unread, cut-short or
 * not-covered read says which, and only a full read with every account covered says "No files". No file name or id exists in
 * the answer, and nothing here shows one. Outside domains appear here only, never in an email. Rule 8: nothing to press but
 * links; Radar changes no sharing.
 */
import FolderSharedOutlinedIcon from "@mui/icons-material/FolderSharedOutlined";
import {
  Alert,
  Box,
  Card,
  Link,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Typography,
} from "@mui/material";
import { alpha } from "@mui/material/styles";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { DriveOwnerDto, DriveSharingDto } from "../api/types";
import { useHashScroll } from "../hooks/useHashScroll";
import {
  COL_LINK,
  COL_OUTSIDE,
  COL_OWNER,
  COL_PUBLIC,
  COL_WHEN,
  CONSOLE_HOME,
  count,
  DRIVE_HEADING,
  DRIVE_INTRO,
  DRIVE_LOAD_FAILED,
  DRIVE_NONE_SEEN,
  DRIVE_NOTHING,
  DRIVE_SECTION_ID,
  DRIVE_SETTINGS_HREF,
  DRIVE_SETTINGS_LINK,
  DRIVE_SETTINGS_TEXT,
  DRIVE_UNREAD,
  DRIVE_WAITING,
  driveHowToFind,
  driveNoSignal,
  driveNotCovered,
  drivePartial,
  driveRefused,
  driveUnchecked,
  driveUncoveredAccounts,
  fileDomainsText,
  hasOpenFiles,
  NEW_TAB,
  OPEN_CONSOLE,
  ownerLabel,
  publishedText,
  reviewHref,
  rowNotes,
  SEE_REVIEW,
  TABLE_LABEL,
  whenText,
} from "../lib/driveSharing";
import { visuallyHidden } from "../styles/visuallyHidden";

/** The documented answer, or null: anything else steps aside rather than breaking Security. */
function shaped(v: unknown): DriveSharingDto | null {
  if (typeof v !== "object" || v === null) return null;
  const d = v as Partial<DriveSharingDto>;
  if (typeof d.state !== "string" || !Array.isArray(d.rows)) return null;
  return {
    state: d.state,
    windowStart: typeof d.windowStart === "string" ? d.windowStart : null,
    rows: d.rows,
    partialKinds: Array.isArray(d.partialKinds) ? d.partialKinds : [],
    notCovered: Array.isArray(d.notCovered) ? d.notCovered : [],
    unreadCoverage: Array.isArray(d.unreadCoverage) ? d.unreadCoverage : [],
    noSignal: Array.isArray(d.noSignal) ? d.noSignal : [],
    uncoveredAccounts: typeof d.uncoveredAccounts === "number" && d.uncoveredAccounts > 0 ? d.uncoveredAccounts : 0,
    refusedReason: typeof d.refusedReason === "string" ? d.refusedReason : null,
    settingsDriveOpen: d.settingsDriveOpen === true,
  };
}

export default function DriveSharingSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  const [data, setData] = useState<DriveSharingDto | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let cancelled = false;
    fetchJson<DriveSharingDto>(`/api/v1/scans/${encodeURIComponent(jobId)}/drive-sharing`).then((result) => {
      if (cancelled) return;
      if (result.kind === "error") {
        // Never blank, never "none": what is already shown stays, with the note.
        setFailed(true);
        return;
      }
      setFailed(false);
      setData(result.kind === "ok" ? shaped(result.value) : null);
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, scanStatus]);

  const shown = failed || (data !== null && data.state !== "OFF");
  useHashScroll([DRIVE_SECTION_ID], shown);
  if (!shown) return null;

  const read = data !== null && (data.state === "READ" || data.state === "PARTIAL");
  const rows = read ? data.rows : [];
  const tone = !read
    ? "divider"
    : rows.some(hasOpenFiles)
      ? "error"
      : rows.length > 0
        ? "warning"
        : data.state === "READ" && data.notCovered.length === 0 && data.unreadCoverage.length === 0 && !data.uncoveredAccounts
          ? "success"
          : "divider";

  return (
    <Card
      variant="outlined"
      component="section"
      id={DRIVE_SECTION_ID}
      aria-labelledby="drive-sharing-heading"
      data-tone={tone}
      sx={(t) => ({
        p: { xs: 2, md: 2.5 },
        mb: 3,
        borderLeft: `4px solid ${tone === "divider" ? t.palette.divider : t.palette[tone].main}`,
      })}
    >
      <Stack direction="row" spacing={2} sx={{ alignItems: "flex-start" }}>
        <Box
          aria-hidden
          sx={(t) => ({
            display: { xs: "none", sm: "flex" },
            flexShrink: 0,
            width: 44,
            height: 44,
            borderRadius: "50%",
            alignItems: "center",
            justifyContent: "center",
            color: tone === "error" ? t.palette.error.main : t.palette.text.secondary,
            backgroundColor: tone === "error" ? alpha(t.palette.error.main, 0.1) : t.palette.action.hover,
          })}
        >
          <FolderSharedOutlinedIcon />
        </Box>
        <Box sx={{ minWidth: 0, flexGrow: 1 }}>
          <Typography id="drive-sharing-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
            {DRIVE_HEADING}
          </Typography>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
            {DRIVE_INTRO}
          </Typography>
          {failed && (
            <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
              {DRIVE_LOAD_FAILED}
            </Alert>
          )}
          {data !== null && <Body data={data} />}
        </Box>
      </Stack>
    </Card>
  );
}

function Body({ data }: { data: DriveSharingDto }) {
  switch (data.state) {
    case "WAITING":
      return (
        <Typography component="p" variant="body2">
          {DRIVE_WAITING}
        </Typography>
      );
    case "REFUSED":
      return (
        <Alert severity="warning" variant="outlined">
          {driveRefused(data.refusedReason)}
        </Alert>
      );
    case "READ":
    case "PARTIAL":
      return <Read data={data} />;
    default:
      // UNREAD, and any state this screen does not know: nothing is claimed.
      return (
        <Alert severity="warning" variant="outlined">
          {DRIVE_UNREAD}
        </Alert>
      );
  }
}

function Read({ data }: { data: DriveSharingDto }) {
  const atLeast = data.state === "PARTIAL";
  const uncovered = data.uncoveredAccounts ?? 0;
  const complete = !atLeast && data.notCovered.length === 0 && data.unreadCoverage.length === 0 && uncovered === 0;
  return (
    <>
      {atLeast && (
        <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
          {drivePartial(data.partialKinds)}
        </Alert>
      )}
      {data.notCovered.length > 0 && (
        <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
          {driveNotCovered(data.notCovered)}
        </Alert>
      )}
      {data.unreadCoverage.length > 0 && (
        <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
          {driveUnchecked(data.unreadCoverage)}
        </Alert>
      )}
      {uncovered > 0 && (
        <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
          {driveUncoveredAccounts(uncovered)}
        </Alert>
      )}
      {(data.noSignal ?? []).length > 0 && (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
          {driveNoSignal(data.noSignal ?? [])}
        </Typography>
      )}
      {data.rows.length === 0 ? (
        <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
          {complete ? DRIVE_NOTHING : DRIVE_NONE_SEEN}
        </Typography>
      ) : (
        <TableContainer component={Box} sx={{ mb: 1.5 }}>
          <Table size="small" aria-label={TABLE_LABEL}>
            <TableHead>
              <TableRow>
                <TableCell component="th" scope="col">
                  {COL_OWNER}
                </TableCell>
                <TableCell component="th" scope="col" align="right" sx={{ display: { xs: "none", sm: "table-cell" } }}>
                  {COL_PUBLIC}
                </TableCell>
                <TableCell component="th" scope="col" align="right" sx={{ display: { xs: "none", sm: "table-cell" } }}>
                  {COL_LINK}
                </TableCell>
                <TableCell component="th" scope="col" sx={{ display: { xs: "none", sm: "table-cell" } }}>
                  {COL_OUTSIDE}
                </TableCell>
                <TableCell component="th" scope="col" sx={{ display: { xs: "none", sm: "table-cell" } }}>
                  {COL_WHEN}
                </TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {data.rows.map((r, i) => (
                // By position: two rows may share a kind and no seat (UNMATCHED, a shared drive no seat changed).
                <OwnerRow key={`${r.kind}|${r.seatId ?? ""}|${i}`} row={r} atLeast={atLeast} />
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
      {data.settingsDriveOpen && (
        <Typography component="p" variant="body2" sx={{ mb: 1 }}>
          {DRIVE_SETTINGS_TEXT}
          <Link href={DRIVE_SETTINGS_HREF}>{DRIVE_SETTINGS_LINK}</Link>.
        </Typography>
      )}
      <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
        {driveHowToFind(data.windowStart)}
      </Typography>
      {/* WCAG 2.5.3: the name starts with the visible words, and says the link leaves the app. */}
      <Link
        href={CONSOLE_HOME}
        target="_blank"
        rel="noopener noreferrer"
        aria-label={`${OPEN_CONSOLE}${NEW_TAB}`}
        variant="body2"
        sx={{ display: "inline-block", mt: 0.75 }}
      >
        {OPEN_CONSOLE}
      </Link>
    </>
  );
}

const WRAP = { overflowWrap: "anywhere" } as const;
const ONLY_SM_UP = { display: { xs: "none", sm: "table-cell" } } as const;

function OwnerRow({ row, atLeast }: { row: DriveOwnerDto; atLeast: boolean }) {
  const label = ownerLabel(row);
  const notes = rowNotes(row, atLeast);
  const publicText = `${count(row.publicFiles, atLeast)}${row.publishedFiles > 0 ? ` ${publishedText(row.publishedFiles, atLeast)}` : ""}`;
  const domains = fileDomainsText(row);
  return (
    <TableRow sx={{ verticalAlign: "top" }}>
      <TableCell component="th" scope="row" sx={{ ...WRAP, minWidth: { sm: 200 } }}>
        <Box component="span" sx={{ fontWeight: 500 }}>
          {label}
        </Box>
        {/* At a phone's width the columns go: their figures follow the owner, labelled (as ActionsTab). */}
        <Box component="span" sx={{ display: { xs: "block", sm: "none" }, color: "text.secondary", typography: "caption", mt: 0.25 }}>
          {`${COL_PUBLIC}: ${publicText} · ${COL_LINK}: ${count(row.linkFiles, atLeast)} · ${COL_OUTSIDE}: ${count(row.outsideFiles, atLeast)}${domains ? ` ${domains}` : ""} · ${whenText(row)}`}
        </Box>
        {notes.length > 0 && (
          <Box component="ul" sx={{ m: 0, mt: 0.5, pl: 2, color: "text.secondary", typography: "caption" }}>
            {notes.map((n) => (
              <li key={n}>{n}</li>
            ))}
          </Box>
        )}
        {row.reviewId && (
          <Link href={reviewHref(row.reviewId)} variant="body2" sx={{ display: "inline-block", mt: 0.5 }}>
            {SEE_REVIEW}
            <Box component="span" sx={visuallyHidden}>
              {`: ${label}`}
            </Box>
          </Link>
        )}
      </TableCell>
      <TableCell align="right" sx={{ ...ONLY_SM_UP, whiteSpace: "nowrap" }}>
        {count(row.publicFiles, atLeast)}
        {row.publishedFiles > 0 && (
          <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption" }}>
            {publishedText(row.publishedFiles, atLeast)}
          </Box>
        )}
      </TableCell>
      <TableCell align="right" sx={{ ...ONLY_SM_UP, whiteSpace: "nowrap" }}>
        {count(row.linkFiles, atLeast)}
      </TableCell>
      <TableCell sx={{ ...ONLY_SM_UP, ...WRAP }}>
        {count(row.outsideFiles, atLeast)}
        {domains && (
          <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption" }}>
            {domains}
          </Box>
        )}
      </TableCell>
      <TableCell sx={{ ...ONLY_SM_UP, color: "text.secondary" }}>{whenText(row)}</TableCell>
    </TableRow>
  );
}
