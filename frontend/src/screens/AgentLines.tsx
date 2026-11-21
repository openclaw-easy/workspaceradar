/**
 * Home's "What changed" and "Worth watching" lines, and the open findings as compact chips. Each
 * line and chip links to where it can be looked at, when there is such a place. Counts and
 * figures are the DTO's; a figure says it is a cost (or, for released licences, a saving) and
 * whether it rests on a list price.
 */
import { Box, Chip, Link, Stack, Typography } from "@mui/material";
import { Link as RouterLink } from "react-router";
import type { ChangeLineDto, HomeDto, PlanType, WatchLineDto } from "../api/types";
import { formatMoney } from "../format/money";
import { changeHref, changeLabel, FINDING_ORDER, findingCountLabel, findingHref, unpricedAddOnNote, watchHref, watchLabel } from "../lib/agent";
import { DRIVE_HREF, SEE_DRIVE } from "../lib/driveSharing";

type Item = { key: string; text: string; href: string | null; after?: { label: string; href: string } };

/**
 * ", costing 43.20 EUR a month (estimate)". A cost needs no qualifier; a released licence's
 * figure is a saving, and says when the plan lets it land (CLAUDE.md §6 risk 1), as `figureText`
 * does: at once on Flexible, at renewal on an annual commitment, conditionally on an unknown plan.
 */
function lineFigure(l: ChangeLineDto | WatchLineDto, plan: PlanType): string {
  if (l.monthlyMinor === null || l.currency === null) return "";
  const money = `${formatMoney({ minorUnits: l.monthlyMinor, currency: l.currency })} ${l.currency} a month`;
  const estimate = l.estimated ? " (estimate)" : "";
  if (l.kind !== "RELEASED") return `, costing ${money}${estimate}`;
  switch (plan) {
    case "FLEXIBLE":
      return `, saving ${money}${estimate}`;
    case "ANNUAL_COMMITMENT":
      return `, worth ${money}${estimate}, saved at renewal if you renew for fewer licences`;
    case "UNKNOWN":
      return `, worth ${money}${estimate}, saved next cycle if you're on the Flexible plan`;
  }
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
            {item.after && (
              <>
                {" "}
                <Link component={RouterLink} to={item.after.href}>
                  {item.after.label}
                </Link>
              </>
            )}
          </Typography>
        ))}
      </Box>
    </Box>
  );
}

export function AgentLines({ home }: { home: HomeDto }) {
  // No number to read the plan from: the conditional wording, which never overstates.
  const plan: PlanType = home.number?.planType ?? "UNKNOWN";
  const changes: Item[] = home.changes.map((c) => ({ key: c.kind, text: changeLabel(c.kind, c.count) + lineFigure(c, plan), href: changeHref(c.kind) }));
  // Spec §2.4: the briefing's admin-log lead, with the way to the timeline. When ADMIN_LOG is the only part, the lead above
  // already says it: never twice (ruling 252).
  const line = home.adminLogLine;
  if (line && !home.lead?.text.includes(line)) {
    changes.push({ key: "ADMIN_LOG", text: line, href: null, after: { label: "See admin changes", href: "/security" } });
  }
  // Ruling 490: Google's account warnings, in the briefing's words (counts, no names), beside the other parts; once, as above.
  const flagged = home.flaggedLine;
  if (flagged && !home.lead?.text.includes(flagged)) {
    changes.push({ key: "FLAGGED", text: flagged, href: null, after: { label: "See Google's warnings", href: "/security" } });
  }
  // Drive sharing spec §6.4: the briefing's Drive lead (counts only, as the email: no name, no domain), with the way to the
  // section; once, as above. The server sends it only with the feature on.
  // Admin-log poll spec (2026-11-21) §4.2: what the daily check found since the scan, with the way to the rows. The server
  // sends it only with the daily read on, and only until the next scan reads it all.
  const daily = home.dailyCheckLine;
  if (daily) {
    // Ruling 891: the server says which section the line's counts are in (`dailyCheckAnchor`), never the sentence's words.
    const after =
      home.dailyCheckAnchor === "flagged-by-google"
        ? { label: "See Google's warnings", href: "/security#flagged-by-google" }
        : { label: "See admin changes", href: "/security#admin-changes" };
    changes.push({ key: "DAILY_CHECK", text: daily, href: null, after });
  }
  const drive = home.driveLine;
  if (drive && !home.lead?.text.includes(drive)) {
    changes.push({ key: "DRIVE_SHARING", text: drive, href: null, after: { label: SEE_DRIVE, href: DRIVE_HREF } });
  }
  // Alert center spec §5.3: the briefing's alert lead (counts only), with the way to the section; once, as above.
  const alerts = home.alertsLine;
  if (alerts && !home.lead?.text.includes(alerts)) {
    changes.push({ key: "ALERT_CENTER", text: alerts, href: null, after: { label: "See Google's alerts", href: "/security#google-alerts" } });
  }
  const watch = home.watch.map((w) => ({
    key: w.kind,
    text:
      watchLabel(w.kind, w.count, w.neverSignedIn ?? null) +
      lineFigure(w, plan) +
      (unpricedAddOnNote(w.kind, w.monthlyMinor) ? `, ${unpricedAddOnNote(w.kind, w.monthlyMinor)}` : "") +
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
