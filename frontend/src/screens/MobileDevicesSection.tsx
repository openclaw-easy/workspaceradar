/**
 * Mobile devices spec 2026-11-21 §6: Security's "Phones and tablets", anchor `#phones`. Leavers' phones first (a suspended or
 * archived account Google still lists on a device that was not wiped), then compromised ones, those waiting for approval and those
 * not synced for 90 days.
 *
 * Mounted only with `MOBILE_DEVICES_ENABLED` on for the tenant: Security does not mount it otherwise, and an `OFF` answer renders
 * nothing. The permission is asked here, at the moment of use, never at connect (Rule 4). Rule 8: Radar never approves, blocks or
 * wipes a device; the only control filters the list, and the reviews link the Admin console.
 */
import {
  Alert,
  Box,
  Button,
  LinearProgress,
  Link,
  Paper,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  TextField,
  Typography,
} from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import { toneText } from "../theme";
import type { MobileDeviceDto, MobileDevicesDto } from "../api/types";
import { useGrantNotice } from "../hooks/useGrantNotice";
import { useHashScroll } from "../hooks/useHashScroll";
import { DEVICES_READ_GRANT_URL } from "../lib/actions";
import {
  COL_DEVICE,
  COL_LAST_SYNC,
  COL_PERSON,
  COL_STATUS,
  deviceNotes,
  deviceText,
  factLines,
  filterEmpty,
  filtered,
  FILTERS,
  initialFilter,
  lastSyncText,
  noneMatchedText,
  partialText,
  PHONES_ALLOW,
  PHONES_ALLOW_AGAIN,
  PHONES_EMPTY,
  PHONES_FAILED,
  PHONES_HEADING,
  PHONES_INTRO,
  PHONES_LOAD_FAILED,
  PHONES_OFFER,
  PHONES_PENDING,
  PHONES_SECTION_ID,
  PHONES_TABLE,
  PHONES_WAITING,
  refusedText,
  REVIEW_LINK,
  reviewHref,
  SHOW_ALL,
  SHOW_FEWER,
  statusText,
  summaryText,
  type PhoneFilter,
} from "../lib/mobileDevices";

const PAGE = 25;
const STATES = ["OFF", "OFFER", "WAITING", "PENDING", "READ", "PARTIAL", "REFUSED", "FAILED"];

/** The documented answer, or null: anything else steps aside rather than breaking Security. */
function shaped(v: unknown): MobileDevicesDto | null {
  if (typeof v !== "object" || v === null) return null;
  const d = v as Partial<MobileDevicesDto>;
  if (typeof d.state !== "string" || !STATES.includes(d.state)) return null;
  const counts = d.counts && typeof d.counts === "object" && typeof d.counts.devices === "number" ? d.counts : null;
  return {
    state: d.state,
    grantUrl: typeof d.grantUrl === "string" ? d.grantUrl : null,
    readOn: typeof d.readOn === "string" ? d.readOn : null,
    reason: typeof d.reason === "string" ? d.reason : null,
    counts,
    devices: Array.isArray(d.devices) ? d.devices.filter((r) => typeof r?.seatId === "string") : [],
  };
}

export default function MobileDevicesSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  const [data, setData] = useState<MobileDevicesDto | null>(null);
  const [failed, setFailed] = useState(false);
  const notice = useGrantNotice("DEVICES_READ");

  useEffect(() => {
    let cancelled = false;
    fetchJson<MobileDevicesDto>(`/api/v1/scans/${encodeURIComponent(jobId)}/mobile-devices`).then((result) => {
      if (cancelled) return;
      if (result.kind === "error") {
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
  useHashScroll([PHONES_SECTION_ID], shown);
  if (!shown) return null;

  return (
    <Box component="section" id={PHONES_SECTION_ID} aria-labelledby="phones-heading" sx={{ mb: 3 }}>
      <Typography id="phones-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
        {PHONES_HEADING}
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        {PHONES_INTRO}
      </Typography>
      {notice && (
        <Alert severity={notice.severity} variant="outlined" sx={{ mb: 1.5 }}>
          {notice.text}
        </Alert>
      )}
      {failed && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {PHONES_LOAD_FAILED}
        </Alert>
      )}
      {data !== null && <Body data={data} />}
    </Box>
  );
}

function Body({ data }: { data: MobileDevicesDto }) {
  switch (data.state) {
    case "OFFER":
      return (
        <Paper variant="outlined" sx={{ p: 2 }}>
          <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
            {PHONES_OFFER}
          </Typography>
          <Button variant="contained" href={DEVICES_READ_GRANT_URL}>
            {PHONES_ALLOW}
          </Button>
        </Paper>
      );
    case "WAITING":
      return (
        <Typography component="p" variant="body2">
          {PHONES_WAITING}
        </Typography>
      );
    case "PENDING":
      return (
        <Box sx={{ maxWidth: 420 }}>
          <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
            {PHONES_PENDING}
          </Typography>
          <LinearProgress aria-hidden />
        </Box>
      );
    case "REFUSED":
      return (
        <Alert
          severity="warning"
          variant="outlined"
          action={
            data.grantUrl ? (
              <Button color="inherit" size="small" href={DEVICES_READ_GRANT_URL}>
                {PHONES_ALLOW_AGAIN}
              </Button>
            ) : undefined
          }
        >
          {refusedText(data.reason)}
        </Alert>
      );
    case "READ":
    case "PARTIAL":
      return data.counts ? <Devices data={data} /> : <Unread />;
    default:
      return <Unread />;
  }
}

function Unread() {
  return (
    <Alert severity="warning" variant="outlined">
      {PHONES_FAILED}
    </Alert>
  );
}

function Devices({ data }: { data: MobileDevicesDto }) {
  const counts = data.counts!;
  const [filter, setFilter] = useState<PhoneFilter>(() => initialFilter(data.devices));
  const [showAll, setShowAll] = useState(false);
  if (data.devices.length === 0 && counts.devices === 0) {
    // Review I-1: "Google lists none" only for a full read in which Google listed nothing at all.
    const seen = counts.devicesSeen ?? counts.devices;
    const empty = data.state === "READ" && seen === 0;
    return (
      <>
        {data.state === "PARTIAL" && (
          <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
            {partialText(data.reason)}
          </Alert>
        )}
        {/* Re-review R-3: a partial read whose pages held no device says only that it could not read all (the note above). */}
        {(empty || seen > 0) && (
          <Typography component="p" variant="body2">
            {empty ? PHONES_EMPTY : noneMatchedText(seen, data.state === "PARTIAL")}
          </Typography>
        )}
        {factLines(counts).map((l) => (
          <Typography key={l} component="p" variant="body2" sx={{ mt: 0.5 }}>
            {l}
          </Typography>
        ))}
      </>
    );
  }
  const rows = filtered(data.devices, filter);
  const visible = showAll ? rows : rows.slice(0, PAGE);
  return (
    <>
      {data.state === "PARTIAL" && (
        <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
          {partialText(data.reason)}
        </Alert>
      )}
      <Typography component="p" variant="body2" sx={{ mb: 0.5, fontWeight: 500 }}>
        {summaryText(counts, data.readOn)}
      </Typography>
      <Box component="ul" sx={{ m: 0, mb: 1.5, pl: 2.5 }}>
        {factLines(counts).map((l) => (
          <Typography key={l} component="li" variant="body2">
            {l}
          </Typography>
        ))}
      </Box>
      <Box sx={{ display: "flex", flexWrap: "wrap", gap: 2, alignItems: "center", mb: 1.5 }}>
        <TextField
          select
          size="small"
          label="Show"
          value={filter}
          onChange={(e) => {
            setFilter(e.target.value as PhoneFilter);
            setShowAll(false);
          }}
          slotProps={{ select: { native: true }, inputLabel: { shrink: true } }}
          sx={{ minWidth: { xs: "100%", sm: 260 } }}
        >
          {FILTERS.map((f) => (
            <option key={f.value} value={f.value}>
              {f.label}
            </option>
          ))}
        </TextField>
        <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
          {rows.length} {rows.length === 1 ? "device" : "devices"}
        </Typography>
      </Box>
      {rows.length === 0 ? (
        <Typography component="p" variant="body2">
          {filterEmpty(filter)}
        </Typography>
      ) : (
        <TableContainer component={Paper} variant="outlined">
          <Table size="small" aria-label={PHONES_TABLE}>
            <TableHead>
              <TableRow>
                <TableCell component="th" scope="col">{COL_PERSON}</TableCell>
                <TableCell component="th" scope="col">{COL_DEVICE}</TableCell>
                <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_STATUS}</TableCell>
                <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_LAST_SYNC}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {visible.map((d, i) => (
                <DeviceRow key={`${d.seatId}|${i}`} device={d} />
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
      {rows.length > PAGE && (
        <Button size="small" sx={{ mt: 1.5 }} onClick={() => setShowAll((v) => !v)}>
          {showAll ? SHOW_FEWER(PAGE) : SHOW_ALL(rows.length)}
        </Button>
      )}
    </>
  );
}

const WRAP = { overflowWrap: "anywhere" } as const;
const ONLY_SM_UP = { display: { xs: "none", sm: "table-cell" } } as const;
const ONLY_XS = { display: { xs: "block", sm: "none" }, color: "text.secondary", typography: "caption" } as const;

function DeviceRow({ device }: { device: MobileDeviceDto }) {
  const notes = deviceNotes(device);
  const flagged = device.onLeaver || device.compromised === "COMPROMISED";
  return (
    <TableRow>
      <TableCell component="th" scope="row" sx={{ ...WRAP, minWidth: 140 }}>
        {device.email ?? "Unknown person"}
        {device.reviewId && (
          <Link href={reviewHref(device.reviewId)} variant="body2" sx={{ display: "block", mt: 0.5 }}>
            {REVIEW_LINK}
          </Link>
        )}
      </TableCell>
      <TableCell sx={WRAP}>
        {deviceText(device)}
        <Box component="span" sx={ONLY_XS}>
          {statusText(device.status)} · {COL_LAST_SYNC.toLowerCase()} {lastSyncText(device.lastSyncOn)}
        </Box>
        {notes.length > 0 && (
          <Box component="span" sx={{ display: "block", typography: "caption", fontWeight: flagged ? 600 : 400, color: flagged ? toneText("warning") : "text.secondary" }}>
            {notes.join(" · ")}
          </Box>
        )}
      </TableCell>
      <TableCell sx={ONLY_SM_UP}>{statusText(device.status)}</TableCell>
      <TableCell sx={ONLY_SM_UP}>{lastSyncText(device.lastSyncOn)}</TableCell>
    </TableRow>
  );
}
