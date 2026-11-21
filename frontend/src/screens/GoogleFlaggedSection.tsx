/**
 * Spec 2026-11-20 §4.3: "Flagged by Google", above "Admin changes". Google's own warnings from its sign-in log (a leaked
 * password, a hijacked or disabled account, a suspicious sign-in, a government-backed attack), 30 days, or 6 months on
 * request. A record, not a finding: nothing here asks for a decision. States as the admin log's (spec 2026-11-19 §2.3):
 * a log that could not be read says so and never reads as "no warnings"; one partly read says which is missing.
 */
import { Alert, Box, Button, Card, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { GoogleFlaggedDto } from "../api/types";
import {
  FLAGGED_FULL_MONTHS,
  FLAGGED_HEADING,
  FLAGGED_INTRO,
  FLAGGED_LOAD_FAILED,
  FLAGGED_LOADING,
  FLAGGED_NOT_READ,
  FLAGGED_NOTHING,
  FLAGGED_NOTHING_FULL,
  FLAGGED_PARTLY,
  FLAGGED_SHOW_FULL,
  FLAGGED_SHOW_FULL_LABEL,
  flaggedRow,
} from "../lib/hygieneCopy";
import { formatLongDate } from "../format/date";
import { SINCE_SCAN_FLAGGED_LABEL, SINCE_SCAN_HEADING, SINCE_SCAN_LATEST_FAILED, SINCE_SCAN_PARTLY, sinceScanCaption } from "./AdminLogCopy";

export default function GoogleFlaggedSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  // As AdminLogSection: the parent keys it by the job, and the counter lets a failed six-month read be asked for again.
  const [request, setRequest] = useState({ full: false, n: 0 });
  const [data, setData] = useState<GoogleFlaggedDto | null>(null);
  const [failed, setFailed] = useState(false);
  const [doneKey, setDoneKey] = useState<string | null>(null);
  const full = request.full;
  const key = `${jobId}|${full}|${request.n}|${scanStatus}`;
  const loading = doneKey !== key;

  useEffect(() => {
    let cancelled = false;
    fetchJson<GoogleFlaggedDto>(`/api/v1/scans/${jobId}/google-flagged${full ? `?months=${FLAGGED_FULL_MONTHS}` : ""}`).then((result) => {
      if (cancelled) return;
      setDoneKey(key);
      if (result.kind === "error") {
        // Never blank, never "none": what is already shown stays, with the note.
        setFailed(true);
        return;
      }
      setFailed(false);
      // Shape-checked: anything but the documented answer steps aside rather than breaking Security.
      setData(result.kind === "ok" && result.value && Array.isArray(result.value.rows) ? result.value : null);
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, full, key]);

  if (data === null && !failed) return null;
  if (data !== null && (data.state === "PENDING" || data.state === "NOT_RECORDED")) return null;
  const shownFull = data !== null && data.months > 1;

  return (
    <Card id="flagged-by-google" variant="outlined" component="section" aria-labelledby="flagged-heading" sx={{ p: { xs: 2, md: 2.5 }, mb: 3 }}>
      <Typography id="flagged-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
        {FLAGGED_HEADING}
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        {FLAGGED_INTRO}
      </Typography>
      {failed && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {FLAGGED_LOAD_FAILED}
        </Alert>
      )}
      {loading && data !== null && (
        <Typography component="p" variant="caption" role="status" sx={{ color: "text.secondary", mb: 1 }}>
          {FLAGGED_LOADING}
        </Typography>
      )}
      {data !== null &&
        (data.state === "UNAVAILABLE" ? (
          <Alert severity="warning" variant="outlined">
            {FLAGGED_NOT_READ}
          </Alert>
        ) : (
          <>
            {data.incomplete && (
              <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
                {FLAGGED_PARTLY}
              </Alert>
            )}
            {data.sinceScan && Array.isArray(data.sinceScan.rows) && (
              <Box component="section" aria-label={SINCE_SCAN_FLAGGED_LABEL} sx={{ mb: 2, pl: 1.5, borderLeft: 3, borderColor: "info.main" }}>
                <Typography variant="h4" component="h3" sx={{ mb: 0.25 }}>
                  {SINCE_SCAN_HEADING}
                </Typography>
                <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mb: 1 }}>
                  {sinceScanCaption(formatLongDate(data.sinceScan.checkedOn), data.sinceScan.checkedTime)}
                </Typography>
                {data.sinceScan.latestCheckFailed && (
                  <Typography component="p" variant="body2" sx={{ mb: 1 }}>
                    {SINCE_SCAN_LATEST_FAILED}
                  </Typography>
                )}
                {data.sinceScan.incomplete && (
                  <Typography component="p" variant="body2" sx={{ mb: 1 }}>
                    {SINCE_SCAN_PARTLY}
                  </Typography>
                )}
                {data.sinceScan.rows.length > 0 && (
                  <Box component="ul" sx={{ m: 0, pl: 2.5 }}>
                    {data.sinceScan.rows.map((r, i) => (
                      <Typography key={`${r.at}|${r.eventName}|${i}`} component="li" variant="body2" sx={{ mb: 0.75, overflowWrap: "anywhere" }}>
                        {flaggedRow(r.date, r.sentence)}
                        <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption" }}>
                          {r.eventName}
                        </Box>
                      </Typography>
                    ))}
                  </Box>
                )}
              </Box>
            )}
            {data.rows.length === 0 && !data.incomplete && (
              <Typography component="p" variant="body2">
                {shownFull ? FLAGGED_NOTHING_FULL : FLAGGED_NOTHING}
              </Typography>
            )}
            {data.rows.length > 0 && (
              <Box component="ul" sx={{ m: 0, pl: 2.5 }}>
                {data.rows.map((r, i) => (
                  <Typography key={`${r.at}|${r.eventName}|${i}`} component="li" variant="body2" sx={{ mb: 0.75, overflowWrap: "anywhere" }}>
                    {flaggedRow(r.date, r.sentence)}
                    <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption" }}>
                      {r.eventName}
                    </Box>
                  </Typography>
                ))}
              </Box>
            )}
            {!shownFull && (
              <Button size="small" sx={{ mt: 0.5 }} aria-label={FLAGGED_SHOW_FULL_LABEL} onClick={() => setRequest((q) => ({ full: true, n: q.n + 1 }))}>
                {FLAGGED_SHOW_FULL}
              </Button>
            )}
          </>
        ))}
    </Card>
  );
}
