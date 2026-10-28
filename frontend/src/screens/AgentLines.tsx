/**
 * Home's "What changed" and "Worth watching" lines, and the open findings as compact chips. Each
 * line and chip links to where it can be looked at, when there is such a place. Counts and
 * figures are the DTO's; a figure says it is a cost (or, for released licences, a saving) and
 * whether it rests on a list price.
 */
import { Box, Chip, Link, Stack, Typography } from "@mui/material";
import { Link as RouterLink } from "react-router";
import type { ChangeLineDto, HomeDto, WatchLineDto } from "../api/types";
import { formatMoney } from "../format/money";
import { changeHref, changeLabel, FINDING_ORDER, findingCountLabel, findingHref, watchHref, watchLabel } from "../lib/agent";

type Item = { key: string; text: string; href: string | null };

/** ", costing 43.20 EUR a month (estimate)"; a released licence's figure is what it saves. */
function lineFigure(l: ChangeLineDto | WatchLineDto): string {
  if (l.monthlyMinor === null || l.currency === null) return "";
  const verb = l.kind === "RELEASED" ? "saving" : "costing";
  const money = `${formatMoney({ minorUnits: l.monthlyMinor, currency: l.currency })} ${l.currency} a month`;
  return `, ${verb} ${money}${l.estimated ? " (estimate)" : ""}`;
}

function LineList({ id, title, items }: { id: string; title: string; items: Item[] }) {
  if (items.length === 0) return null;
  return (
    <Box component="section" aria-labelledby={id} sx={{ mb: 2.5 }}>
      <Typography id={id} variant="h4" component="h2" sx={{ mb: 0.75 }}>
        {title}
      </Typography>
      <Box component="ul" sx={{ m: 0, pl: 2.5, "& li": { mb: 0.5 } }}>
        {items.map((item) => (
          <Typography key={item.key} component="li" variant="body2">
            {item.href ? (
              <Link component={RouterLink} to={item.href}>
                {item.text}
              </Link>
            ) : (
              item.text
            )}
          </Typography>
        ))}
      </Box>
    </Box>
  );
}

export function AgentLines({ home }: { home: HomeDto }) {
  const changes = home.changes.map((c) => ({ key: c.kind, text: changeLabel(c.kind, c.count) + lineFigure(c), href: changeHref(c.kind) }));
  const watch = home.watch.map((w) => ({
    key: w.kind,
    text:
      watchLabel(w.kind, w.count) +
      lineFigure(w) +
      (w.daysToRenewal !== null ? `, renewal in ${w.daysToRenewal} ${w.daysToRenewal === 1 ? "day" : "days"}` : ""),
    href: watchHref(w.kind),
  }));
  if (changes.length === 0 && watch.length === 0) return null;
  return (
    <Box sx={{ display: "grid", gap: { md: 3 }, gridTemplateColumns: { xs: "1fr", md: "1fr 1fr" } }}>
      <LineList id="agent-changes-heading" title="What changed" items={changes} />
      <LineList id="agent-watch-heading" title="Worth watching" items={watch} />
    </Box>
  );
}

export function FindingChips({ counts }: { counts: HomeDto["findingCounts"] }) {
  const kinds = FINDING_ORDER.filter((k) => (counts[k] ?? 0) > 0);
  if (kinds.length === 0) return null;
  return (
    <Box component="section" aria-labelledby="agent-findings-heading" sx={{ mb: 2.5 }}>
      <Typography id="agent-findings-heading" variant="h4" component="h2" sx={{ mb: 0.75 }}>
        Open findings
      </Typography>
      <Stack direction="row" spacing={0.75} useFlexGap sx={{ flexWrap: "wrap" }}>
        {kinds.map((k) => {
          const label = findingCountLabel(k, counts[k]!);
          const href = findingHref(k);
          return href ? (
            <Chip key={k} size="small" variant="outlined" clickable component={RouterLink} to={href} label={label} />
          ) : (
            <Chip key={k} size="small" variant="outlined" label={label} />
          );
        })}
      </Stack>
    </Box>
  );
}
