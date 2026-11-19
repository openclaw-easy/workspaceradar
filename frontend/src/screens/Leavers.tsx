/**
 * Spec 2026-11-19 (admin log) §3: each leaver's offboarding steps as Google's admin log shows them. "Not seen" never reads as
 * "not done": every such line says what the log cannot see. Read-only (Rule 8): the links open Google's Admin console.
 * An empty list renders nothing: an older scan's page lists no leavers (they come from open findings), so "none" would be false.
 */
import ExpandMoreRoundedIcon from "@mui/icons-material/ExpandMoreRounded";
import { Accordion, AccordionDetails, AccordionSummary, Box, Chip, Link, Typography } from "@mui/material";
import type { LeaverDto, LeaverStepStatus } from "../api/types";
import { leaverSummaryText } from "../lib/agent";

export const LEAVERS_INTRO =
  "Suspended accounts that still hold a licence, and accounts gone since the last scan, with what Google's admin log shows for each offboarding step. A step the log does not show may still have been done another way.";

/** Ruling 260: shown instead of the section when the server could not build the checklist; never "no leavers". */
export const LEAVERS_UNAVAILABLE = "The leaver checklist could not be built right now. Reload to try again.";

const STATUS: Record<LeaverStepStatus, string | null> = { SEEN: "Seen", NOT_SEEN: "Not seen", UNKNOWN: "Unknown", INFO: null };

export default function Leavers({ leavers }: { leavers: LeaverDto[] }) {
  if (leavers.length === 0) return null;
  const opened = typeof window !== "undefined" ? window.location.hash : "";
  return (
    <Box component="section" aria-labelledby="leavers-heading" sx={{ mt: 3 }} id="leavers">
      <Typography id="leavers-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
        Leavers
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        {LEAVERS_INTRO}
      </Typography>
      {leavers.map((l) => (
        <Accordion key={l.seatId} id={`leaver-${l.seatId}`} defaultExpanded={opened === `#leaver-${l.seatId}`} disableGutters variant="outlined">
          <AccordionSummary expandIcon={<ExpandMoreRoundedIcon />}>
            <Box>
              <Typography component="span" sx={{ fontWeight: 500, overflowWrap: "anywhere" }}>
                {l.email}
              </Typography>
              <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
                {l.kind === "GONE" ? "Gone since the last scan" : "Suspended, still licensed"} · <span>{leaverSummaryText(l.summary)}</span>
              </Typography>
            </Box>
          </AccordionSummary>
          <AccordionDetails>
            <Box component="ul" sx={{ m: 0, pl: 2.5 }}>
              {l.steps.map((s) => (
                <Typography key={s.step} component="li" variant="body2" sx={{ mb: 1 }}>
                  <Box component="span" sx={{ fontWeight: 500 }}>
                    {s.title}
                  </Box>
                  {STATUS[s.status] && <Chip size="small" variant="outlined" label={STATUS[s.status]} sx={{ ml: 1 }} />}
                  {s.lines.map((line) => (
                    <Box key={line} component="span" sx={{ display: "block", color: "text.secondary" }}>
                      {line}
                    </Box>
                  ))}
                  {s.links.map((link) => (
                    <Link key={link.url} href={link.url} target="_blank" rel="noopener" sx={{ mr: 1 }}>
                      {link.label}
                    </Link>
                  ))}
                </Typography>
              ))}
            </Box>
          </AccordionDetails>
        </Accordion>
      ))}
    </Box>
  );
}
