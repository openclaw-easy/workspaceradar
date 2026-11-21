/**
 * SeatTable -- the seat-by-seat ledger behind the Dashboard's reconciliation (Task 23, batch-3
 * plan). `Reconciliation` shows the sum; this shows the rows that sum was built from. Every seat
 * the scan judged gets a row here, including the ones `Reconciliation` never prices: an
 * `UNKNOWN` verdict or a partly-priced seat is *incomplete* evidence, not a bad result, and
 * hiding those rows would be the same "silent zero" failure mode `formatMoneyOrDash` exists to
 * prevent one screen up (see `src/format/money.ts`'s own doc comment).
 *
 * CLAUDE.md rule 2 pins the header text on the money column: a "licence cost", never a "saving".
 * `SeatDto.monthlyLicenceCost`'s own KDoc says the same thing (Batch 2's rename) -- it is a real,
 * useful number on its own, but whether it can actually be released this month depends on the
 * envelope's `planType` (`SeatPageDto.planType`), not on this row. Calling it a saving here would
 * turn a true number back into a promise this table has no way to keep.
 *
 * CLAUDE.md rule 3: `UNKNOWN` and an unpriced seat are rendered in muted ink with an em dash
 * where there is no figure -- never the `--alert` token, which this file reserves for nothing at
 * all. An unpriced or unjudged seat is not a failure, just an incomplete one; `--alert` is for
 * `PARTIAL`/`FAILED` scan-level qualifiers, not for a row's own missing figure.
 *
 * `currency` is threaded in as a prop rather than read off any row, because `SeatPageDto` carries
 * no currency field of its own (only the tenant's session and `SavingsDto` do) -- the licence-
 * cost column header states the unit once, exactly the convention `Reconciliation` uses for its
 * own currency column, rather than repeating a symbol on every row.
 *
 * A `LIST_PRICE_ESTIMATE` cost figure gets `Reconciliation`'s own `ESTIMATE_SOURCE` string as
 * both `title` and `aria-description` (imported, not retyped, so the two screens' copy cannot
 * drift apart) -- `Reconciliation.tsx`'s own doc comment explains why both are needed: the
 * dotted underline is a sighted-only cue, and `aria-description` alone is not reliably announced
 * by every screen reader (fix round finding 5 there), so `title` is not decoration, it is the
 * fallback. Dropped in this file's first pass; restored in the Task 23 fix round (Important 1).
 *
 * The envelope's own qualifiers (final whole-branch review, important 1). `SeatPageDto` carries
 * `planType`, `renewalDate` and `degradedVerdictCount` specifically so this screen can qualify
 * its money column the way `Reconciliation` qualifies its own totals -- its KDoc says in as many
 * words that "an `ANNUAL_COMMITMENT` tenant's seat list must not be rendered as a table of money
 * the admin can release this month" -- and all three were consumed by nothing here until the
 * final review. Now: under `ANNUAL_COMMITMENT` the money column header itself carries the
 * at-renewal qualifier (with the renewal date when known), and a `PARTIAL` page carries the
 * incomplete-evidence note. Both strings come from `../lib/copy`, the same module
 * `Reconciliation` reads them from, so the two screens cannot drift into two vocabularies for
 * one fact.
 *
 * `page.status` is rendered through `SCAN_STATUS_LABEL`, never as the bare enum: `PARTIAL` and
 * `COMPLETE` are wire values, and they were reaching the caption as user-facing text.
 *
 * `skuIds` is a real column (same review, important 4), shown by licence name. The raw id used to
 * sit under each name because Settings told the admin to copy it from here to declare a price;
 * since Settings lists every licence with its id and fills the form itself (SkuPriceList), the id
 * is only a hover title here, and stays in the CSV export (2026-11-11).
 *
 * Rows carry `data-seat-id` and a `tabIndex` so they are keyboard-reachable and individually
 * identifiable. `onSelectSeat` (Task 24) is the click/Enter/Space activation hook `EvidenceDrawer`
 * opens from -- optional, so any caller/test that only exercises the ledger view, with no drawer
 * wiring at all, keeps working unchanged.
 *
 * With the agent on (`agentEnabled`), each row ends in a Propose menu (agent spec §5.3): a release
 * of each licence the seat holds, or a suspension. Choosing one posts a proposal for the admin to
 * decide on Home, judged by the agent's own rules; nothing executes from the table (Rule 8). The
 * menu's clicks and keys stop at its cell, so opening it never opens the seat's evidence drawer.
 */
import MoreVertRoundedIcon from "@mui/icons-material/MoreVertRounded";
import {
  Box,
  Button,
  Card,
  Chip,
  IconButton,
  ListSubheader,
  Menu,
  MenuItem,
  Snackbar,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Tooltip,
  Typography,
} from "@mui/material";
import { alpha, type Theme } from "@mui/material/styles";
import { useState } from "react";
import { Link as RouterLink } from "react-router";
import { fetchJson } from "../api/client";
import type { AddOnChipDto, CreateProposalRequestDto, Currency, DormancyState, PriceProvenance, ProposalDto, SeatDto, SeatPageDto } from "../api/types";
import { isSignInAgain, proposalCreateErrorText, SIGN_IN_AGAIN_TEXT } from "../lib/agent";
import { SignInAgainLink } from "./SignInAgain";
import { visuallyHidden } from "../styles/visuallyHidden";
import { formatRelativeDays, formatShortDate, formatShortDateTime } from "../format/date";
import { formatMoney, formatMoneyOrDash } from "../format/money";
import {
  atRenewalQualifier,
  archivedSkippedNote,
  degradedEvidenceNote,
  ESTIMATE_SOURCE,
  SCAN_STATUS_LABEL,
} from "../lib/copy";
import { licenceName } from "../lib/licence";
import { seatDevicesText } from "../lib/mobileDevices";
import { toneText } from "../theme";

export interface SeatTableProps {
  page: SeatPageDto;
  currency: Currency;
  /** Called with a seat's id when its row is activated -- click, Enter, or Space -- to open
   *  Task 24's evidence drawer. Optional so callers/tests that only exercise the ledger view
   *  (no drawer wiring at all) keep working unchanged. */
  onSelectSeat?: (seatId: string) => void;
  /** The agent is on: each row gets a Propose menu. Off (the default), the table is the ledger alone. */
  agentEnabled?: boolean;
  /** Suspensions are on (`SessionDto.suspensionsEnabled`): the Propose menu offers one. Off until Google has verified the write scope. */
  suspensionsEnabled?: boolean;
}

/** What a proposal from the menu came to: made (with its id, for Home's link), or why not. */
type Proposed = { ok: true; id: string } | { ok: false; text: string; signIn?: boolean };

/**
 * One row's Propose menu. A release per licence the seat holds, then a suspension if those are on; the server
 * judges each by the agent's rules and answers 409 with why when it makes nothing.
 */
function ProposeMenu({
  seat,
  skuNames,
  onProposed,
  suspensionsEnabled,
}: {
  seat: SeatDto;
  skuNames?: Record<string, string>;
  onProposed: (outcome: Proposed) => void;
  suspensionsEnabled: boolean;
}) {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const [busy, setBusy] = useState(false);
  const menuId = `propose-menu-${seat.seatId}`;

  async function propose(body: CreateProposalRequestDto) {
    setAnchor(null);
    setBusy(true);
    const result = await fetchJson<ProposalDto>("/api/v1/agent/proposals", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    setBusy(false);
    if (result.kind === "ok" && result.value) onProposed({ ok: true, id: result.value.id });
    else if (isSignInAgain(result)) onProposed({ ok: false, text: SIGN_IN_AGAIN_TEXT, signIn: true });
    else onProposed({ ok: false, text: proposalCreateErrorText(result.kind === "error" ? result.reason : undefined) });
  }

  return (
    <>
      <Tooltip title="Propose…">
        <span>
          <IconButton
            size="small"
            aria-label={`Propose for ${seat.primaryEmail}`}
            aria-haspopup="menu"
            aria-controls={anchor ? menuId : undefined}
            aria-expanded={anchor ? "true" : undefined}
            disabled={busy}
            onClick={(e) => setAnchor(e.currentTarget)}
          >
            <MoreVertRoundedIcon fontSize="small" />
          </IconButton>
        </span>
      </Tooltip>
      <Menu id={menuId} anchorEl={anchor} open={anchor !== null} onClose={() => setAnchor(null)}>
        <ListSubheader sx={{ lineHeight: 2.5 }}>Propose (you decide on Home)</ListSubheader>
        {seat.skuIds.map((skuId) => (
          <MenuItem key={skuId} onClick={() => void propose({ seatId: seat.seatId, kind: "RELEASE_LICENCE", skuId })}>
            Release {licenceName(skuId, skuNames)}
          </MenuItem>
        ))}
        {suspensionsEnabled && <MenuItem onClick={() => void propose({ seatId: seat.seatId, kind: "SUSPEND_USER" })}>Suspend account</MenuItem>}
      </Menu>
    </>
  );
}

/** Stops a click or key in the Propose cell (its menu's too, which bubble here through the portal) reaching the row. */
const stop = (e: { stopPropagation: () => void }) => e.stopPropagation();

/**
 * How each dormancy state is shown. UNKNOWN reads as incomplete, not bad: a muted, default-colour
 * chip, never a warning or error colour (CLAUDE.md rule 3 -- absence of data is not a finding).
 * DORMANT is the finding this product exists for, so it carries the brand colour; ACTIVE is calm.
 * The money column, not the state column, is where a seat's cost genuinely differs.
 */
/** A line under a seat's state chip, in a theme colour or in a tone's text shade (`toneText`). */
type Qualifier = { text: string; color: string | ((t: Theme) => string) };

const STATE_CHIP: Record<DormancyState, { label: string; color: "primary" | "success" | "default" }> = {
  DORMANT: { label: "Dormant", color: "primary" },
  ACTIVE: { label: "Active", color: "success" },
  UNKNOWN: { label: "Unknown", color: "default" },
};

/**
 * Below tablet width, the secondary columns step aside so the first screenful shows who, what
 * state, and what it costs -- the three things an admin opened this screen for. Nothing is lost:
 * org unit, last activity and SKU are all in the seat's evidence drawer, one tap away.
 */
const SECONDARY_COLUMN = { display: { xs: "none", md: "table-cell" } } as const;

/** Where a priced add-on chip's cost comes from (Rule 9): on hover, so the chip stays short. */
const ADD_ON_COST_SOURCE: Record<PriceProvenance, string | undefined> = {
  ADMIN_DECLARED: "Your rate, from Settings",
  LIST_PRICE_ESTIMATE: "Google's list price (estimate)",
  UNPRICED: undefined,
};

const DASH = (
  <Box component="span" sx={{ color: "text.disabled" }}>
    —
  </Box>
);

/** Ruling 1018: People shows a count only from a read that was made (READ, or PARTIAL with "at least"). */
function devicesShown(read: string | null | undefined): boolean {
  return read === "READ" || read === "PARTIAL";
}

function SeatRow({
  seat,
  skuNames,
  addOns = [],
  onSelectSeat,
  onProposed,
  suspensionsEnabled = false,
  devices,
  devicesAtLeast = false,
}: {
  seat: SeatDto;
  addOns?: AddOnChipDto[];
  /** Mobile devices spec §1: this seat's phones and tablets on this scan, when the read was made and found some. */
  devices?: number;
  devicesAtLeast?: boolean;
  skuNames?: Record<string, string>;
  onSelectSeat?: (seatId: string) => void;
  /** Set when the agent is on: the row ends in a Propose menu. */
  onProposed?: (outcome: Proposed) => void;
  suspensionsEnabled?: boolean;
}) {
  const unpriced = seat.unpricedSkuCount > 0;
  const chip = STATE_CHIP[seat.state];
  // A soft tint for the two meaningful states; UNKNOWN stays an uncoloured outline.
  const tone = chip.color === "default" ? null : chip.color;
  const estimated = seat.provenance === "LIST_PRICE_ESTIMATE";
  // An active seat has no figure because only idle seats are priced: say so, rather than a dash that
  // reads as missing data. An UNKNOWN seat keeps the dash (Rule 3: not judged, so no figure).
  const inUse = seat.state === "ACTIVE" && seat.monthlyLicenceCost === null;
  // What the chip alone doesn't say. "not signed in recently" qualifies ACTIVE (a last-sign-in
  // tool would have called it dormant); "at risk" is a projection, never a verdict (CLAUDE.md §6).
  const qualifiers = ([
    seat.lastLoginMisleading && { text: "not signed in recently", color: "text.secondary" },
    seat.atRisk && { text: `at risk by ${formatShortDate(seat.atRisk.projectedDormantOn)}`, color: toneText("warning") },
    seat.neverUsed && { text: "never used", color: "text.secondary" },
    seat.neverSignedIn && { text: "never signed in", color: "text.secondary" },
    seat.suspended && { text: "suspended", color: "text.secondary" },
  ] as (Qualifier | false | null)[]).filter((q): q is Qualifier => Boolean(q));

  return (
    <TableRow
      hover={Boolean(onSelectSeat)}
      tabIndex={0}
      data-seat-id={seat.seatId}
      onClick={onSelectSeat ? () => onSelectSeat(seat.seatId) : undefined}
      onKeyDown={
        onSelectSeat
          ? (event) => {
              // Enter and Space are the two keys that "activate" a focused, non-native-button
              // element -- the same convention a real <button> gets for free.
              if (event.key !== "Enter" && event.key !== " ") return;
              event.preventDefault();
              onSelectSeat(seat.seatId);
            }
          : undefined
      }
      sx={{
        cursor: onSelectSeat ? "pointer" : "default",
        "&:focus-visible": { outline: 2, outlineColor: "primary.main", outlineOffset: -2 },
      }}
    >
      <TableCell
        component="th"
        scope="row"
        title={seat.primaryEmail}
        // A long address truncates (full text on hover and to screen readers) rather than pushing
        // the cost column off the card.
        sx={{ fontWeight: 500, color: "text.primary", maxWidth: 220, overflow: "hidden", textOverflow: "ellipsis" }}
      >
        {seat.primaryEmail}
        {/* Mobile devices spec §1 (ruling 1018): only a count above zero from a read that was made; never "0". */}
        {devices !== undefined && devices > 0 && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary", fontWeight: 400 }}>
            {seatDevicesText(devices, devicesAtLeast)}
          </Typography>
        )}
      </TableCell>
      <TableCell sx={{ color: "text.secondary", ...SECONDARY_COLUMN }}>{seat.orgUnitPath}</TableCell>
      <TableCell data-state={seat.state} title={seat.why} sx={{ whiteSpace: "normal", minWidth: 120 }}>
        <Chip
          label={chip.label}
          color={chip.color}
          size="small"
          variant={tone ? "filled" : "outlined"}
          sx={tone ? { bgcolor: (t) => alpha(t.palette[tone].main, 0.12), color: toneText(tone) } : undefined}
        />
        {qualifiers.length > 0 && (
          // Qualifiers sit under the chip, so a seat with several never stretches the row sideways.
          // Plain text rather than icons, so they read the same to a screen reader as on screen.
          <Stack component="span" sx={{ mt: 0.25 }}>
            {qualifiers.map((q) => (
              <Typography key={q.text} component="span" variant="caption" sx={{ color: q.color, lineHeight: 1.4 }}>
                {q.text}
              </Typography>
            ))}
          </Stack>
        )}
        {addOns.length > 0 && (
          <Stack component="span" direction="row" sx={{ mt: 0.5, flexWrap: "wrap", gap: 0.5 }}>
            {addOns.map((a) => (
              <Chip
                key={a.skuId}
                label={a.monthlyCost ? `${a.skuName} · ${formatMoney(a.monthlyCost)} ${a.monthlyCost.currency} a month` : a.skuName}
                title={a.monthlyCost ? ADD_ON_COST_SOURCE[a.provenance] : undefined}
                size="small"
                variant="outlined"
              />
            ))}
          </Stack>
        )}
        {/* An inventory licence (AppSheet Core, Archived User, ...) costs nothing to keep or is kept on purpose: never asked to be priced. */}
        {addOns.some((a) => a.provenance === "UNPRICED" && a.treatment !== "INVENTORY") && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
            Set a price in Settings to see what it costs.
          </Typography>
        )}
      </TableCell>
      <TableCell align="right" sx={{ typography: "figure" }}>
        {seat.daysInactive === null ? DASH : seat.daysInactive}
      </TableCell>
      <TableCell sx={{ color: "text.secondary", ...SECONDARY_COLUMN }}>
        {seat.lastActivityAt ? (
          <Box component="span" title={formatShortDateTime(seat.lastActivityAt)}>
            {formatRelativeDays(seat.lastActivityAt)}
          </Box>
        ) : (
          DASH
        )}
      </TableCell>
      <TableCell data-cell="skus" sx={{ ...SECONDARY_COLUMN }}>
        {seat.skuIds.length === 0 ? (
          "—"
        ) : (
          // The name only; the id is on hover and in the CSV export. Settings lists every licence
          // with its id and fills the price form from it, so no one copies an id from here (2026-11-11).
          <Box component="span" title={`SKU ${seat.skuIds.join(", ")}`} sx={{ display: "block", color: "text.primary" }}>
            {seat.skuIds.map((id) => licenceName(id, skuNames)).join(", ")}
          </Box>
        )}
      </TableCell>
      <TableCell align="right">
        <Box
          component="span"
          data-cell="cost"
          data-incomplete={seat.monthlyLicenceCost === null || undefined}
          data-provenance={estimated ? "estimated" : undefined}
          // The dotted underline is a sighted-only cue. `title` and `aria-description` carry the
          // same explanation for a mouse tooltip and a screen reader respectively --
          // `aria-description` is ARIA 1.3 and not reliably announced by every screen reader
          // (VoiceOver/Safari in particular), so `title` is not decoration, it is the fallback.
          {...(estimated ? { "aria-description": ESTIMATE_SOURCE, title: ESTIMATE_SOURCE } : {})}
          {...(inUse ? { title: "Only idle seats are priced. This one is in use." } : {})}
          sx={{
            typography: inUse ? "body2" : "figure",
            color: inUse ? "text.secondary" : seat.monthlyLicenceCost === null ? "text.disabled" : "text.primary",
            ...(estimated && {
              textDecorationLine: "underline",
              textDecorationStyle: "dotted",
              textUnderlineOffset: "0.2em",
            }),
          }}
        >
          {inUse ? "in use" : formatMoneyOrDash(seat.monthlyLicenceCost)}
        </Box>
        {unpriced && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
            {seat.unpricedSkuCount} SKU{seat.unpricedSkuCount === 1 ? "" : "s"} unpriced
          </Typography>
        )}
      </TableCell>
      {onProposed && (
        <TableCell align="right" onClick={stop} onKeyDown={stop} sx={{ cursor: "default" }}>
          {(suspensionsEnabled || seat.skuIds.length > 0) && (
            <ProposeMenu seat={seat} skuNames={skuNames} onProposed={onProposed} suspensionsEnabled={suspensionsEnabled} />
          )}
        </TableCell>
      )}
    </TableRow>
  );
}

function SeatTable({ page, currency, onSelectSeat, agentEnabled = false, suspensionsEnabled = false }: SeatTableProps) {
  const [proposed, setProposed] = useState<Proposed | null>(null);
  return (
    <Card>
      {/*
       * The envelope's own qualifiers -- same convention as `Reconciliation`'s caption
       * (`data-scan-status`/`data-snapshot-date`) -- sit above the table itself, in visible
       * text, so a PARTIAL page never reads as confidently as a COMPLETE one (CLAUDE.md rule 3,
       * this DTO's own KDoc on `SeatPageDto`).
       */}
      <Box sx={{ px: { xs: 2, md: 3 }, pt: 2, pb: 1.5, display: "grid", gap: 1 }}>
        <Typography
          component="p"
          variant="body2"
          data-testid="seat-table-caption"
          data-scan-status={page.status}
          data-snapshot-date={page.snapshotDate ?? ""}
          data-degraded-verdict-count={page.degradedVerdictCount}
          data-plan-type={page.planType}
          data-renewal-date={page.renewalDate ?? ""}
          sx={{ color: "text.secondary" }}
        >
          {SCAN_STATUS_LABEL[page.status]}
          {page.snapshotDate ? ` · Measured ${formatShortDate(page.snapshotDate)}` : " · Not yet measured"}
        </Typography>

        {page.status === "PARTIAL" && (
          <Typography
            component="p"
            variant="body2"
            sx={{ borderLeft: 3, borderColor: "warning.main", pl: 1.5 }}
          >
            {degradedEvidenceNote(page.degradedVerdictCount)}
          </Typography>
        )}

        {page.archivedSkippedCount > 0 && (
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            {archivedSkippedNote(page.archivedSkippedCount)}
          </Typography>
        )}
      </Box>

      {page.seats.length === 0 ? (
        <Typography component="p" sx={{ px: { xs: 2, md: 3 }, pb: 3, color: "text.secondary" }}>
          No seats on this page.
        </Typography>
      ) : (
        // Scrolls sideways inside the card on a narrow screen, so the page itself never does.
        <TableContainer>
          {/* One line per cell: on a narrow screen the table scrolls sideways inside the card as
              a whole, rather than breaking addresses mid-word and stacking headers into a band. */}
          <Table aria-label="Seats" size="small" sx={{ "& .MuiTableCell-root": { py: 1.25, whiteSpace: "nowrap" } }}>
            <TableHead>
              <TableRow>
                <TableCell component="th" scope="col">Seat</TableCell>
                <TableCell component="th" scope="col" sx={SECONDARY_COLUMN}>Org unit</TableCell>
                <TableCell component="th" scope="col">State</TableCell>
                <TableCell component="th" scope="col" align="right">Days inactive</TableCell>
                <TableCell component="th" scope="col" sx={SECONDARY_COLUMN}>Last activity</TableCell>
                <TableCell component="th" scope="col" sx={SECONDARY_COLUMN}>Licence</TableCell>
                <TableCell component="th" scope="col" align="right">
                  Licence cost ({currency})
                  {/* Wraps, unlike the rest of the table: on one line it pushes the Propose column out of the card. */}
                  {page.planType === "ANNUAL_COMMITMENT" && (
                    <Typography component="span" variant="caption" sx={{ display: "block", fontWeight: 400, whiteSpace: "normal", width: 190, ml: "auto" }}>
                      {atRenewalQualifier(page.renewalDate)}
                    </Typography>
                  )}
                </TableCell>
                {agentEnabled && (
                  <TableCell component="th" scope="col" align="right">
                    <Box component="span" sx={visuallyHidden}>
                      Propose
                    </Box>
                  </TableCell>
                )}
              </TableRow>
            </TableHead>
            <TableBody>
              {page.seats.map((seat) => (
                <SeatRow
                  key={seat.seatId}
                  seat={seat}
                  skuNames={page.skuNames}
                  addOns={page.addOns?.[seat.seatId] ?? []}
                  devices={devicesShown(page.devicesRead) ? page.devices?.[seat.seatId] : undefined}
                  devicesAtLeast={page.devicesRead === "PARTIAL"}
                  onSelectSeat={onSelectSeat}
                  onProposed={agentEnabled ? setProposed : undefined}
                  suspensionsEnabled={suspensionsEnabled}
                />
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
      {agentEnabled && (
        <Snackbar
          open={proposed !== null}
          autoHideDuration={8000}
          onClose={(_, why) => {
            if (why !== "clickaway") setProposed(null);
          }}
          message={proposed?.ok ? "Proposed. It's on Home." : proposed?.text}
          action={
            proposed?.ok ? (
              <Button color="inherit" size="small" component={RouterLink} to={`/home?proposal=${encodeURIComponent(proposed.id)}`}>
                Open Home
              </Button>
            ) : proposed?.signIn ? (
              <SignInAgainLink />
            ) : undefined
          }
        />
      )}
    </Card>
  );
}

export default SeatTable;
