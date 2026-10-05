/**
 * "Shared mailboxes on paid seats" (docs/FEATURES.md, feature 16): active seats named for a role
 * (info@, office@ ...) that receive mail while nobody creates files or chats from them -- the
 * shape of a shared inbox, which a free Google Group or an alias does just as well. A suggestion,
 * never a verdict: who reads the inbox only Gmail's delegation settings know, which this app may
 * not read (Rule 1), so the admin checks. Advice only: nothing here changes the Workspace (Rule 8).
 */
import MarkEmailReadOutlinedIcon from "@mui/icons-material/MarkEmailReadOutlined";
import { Box, Card, Chip, Stack, Typography } from "@mui/material";
import { alpha } from "@mui/material/styles";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { Money, SharedMailboxesDto } from "../api/types";
import { formatMoney } from "../format/money";
import { mailboxCopy } from "../lib/mailbox";
import ProvenanceFigure from "./ProvenanceFigure";

const money = (m: Money) => `${formatMoney(m)} ${m.currency}`;
const SHOWN = 6;

export default function SharedMailboxCard({ jobId }: { jobId: string }) {
  const [data, setData] = useState<SharedMailboxesDto | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchJson<SharedMailboxesDto>(`/api/v1/scans/${jobId}/shared-mailboxes`).then((result) => {
      if (!cancelled && result.kind === "ok" && Array.isArray(result.value?.candidates)) setData(result.value);
    });
    return () => {
      cancelled = true;
    };
  }, [jobId]);

  if (data === null || data.state !== "READY" || data.candidates.length === 0) return null;
  const copy = mailboxCopy(data);
  const estimated = (data.byProvenance.LIST_PRICE_ESTIMATE?.minorUnits ?? 0) > 0;
  const rest = data.candidates.length - SHOWN;

  return (
    <Card
      variant="outlined"
      component="section"
      aria-labelledby="mailbox-heading"
      sx={(t) => ({ p: { xs: 2, md: 2.5 }, mb: 2.5, borderLeft: `4px solid ${t.palette.info.main}` })}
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
            color: t.palette.info.main,
            backgroundColor: alpha(t.palette.info.main, 0.1),
          })}
        >
          <MarkEmailReadOutlinedIcon />
        </Box>
        <Box sx={{ minWidth: 0, flexGrow: 1 }}>
          <Typography id="mailbox-heading" variant="overline" component="h2" sx={{ color: "info.main", lineHeight: 1.6 }}>
            Shared mailboxes on paid seats
          </Typography>
          <Typography variant="figure" component="p" sx={{ fontSize: "1.75rem", lineHeight: 1.2 }}>
            <ProvenanceFigure estimated={estimated && data.monthlyValue !== null}>{copy.headline}</ProvenanceFigure>
          </Typography>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
            {copy.detail}
          </Typography>
          <Stack direction="row" spacing={1} useFlexGap role="list" aria-label="Shared mailbox candidates" sx={{ flexWrap: "wrap", mt: 1.25 }}>
            {data.candidates.slice(0, SHOWN).map((c) => (
              <Chip
                key={c.seatId}
                role="listitem"
                size="small"
                variant="outlined"
                label={c.monthlyCost ? `${c.primaryEmail} · ${money(c.monthlyCost)}` : c.primaryEmail}
              />
            ))}
            {rest > 0 && <Chip role="listitem" size="small" label={`and ${rest} more`} />}
          </Stack>
        </Box>
      </Stack>
    </Card>
  );
}
