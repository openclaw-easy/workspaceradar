/**
 * Seats -- the fourth screen (Task 23, batch-3 plan). `Dashboard` shows the headline
 * reconciliation; this is the seat-by-seat ledger behind it, fetching one page of
 * `GET /api/v1/scans/{id}/seats` at a time and handing it to `SeatTable`, the same split
 * `Dashboard`/`Reconciliation` use: this component owns fetching, filtering and paging; the
 * table owns rendering the page it is given.
 *
 * `jobId` is a required prop rather than self-creating the way `Dashboard` can: Task 23's
 * ruling on the batch-3 brief lifts job creation to `App`, so both screens the admin can reach
 * from the nav switch always look at the same scan. `Dashboard`'s own self-creating fallback is
 * untouched -- it still exists for the case where nothing has created a job yet at all, which is
 * exactly the case `App` now covers once for both screens instead of leaving `Dashboard` to do
 * it alone.
 *
 * Rule 8 (CLAUDE.md, "we read; we do not delete"): nothing on this screen or in `SeatTable`
 * removes, suspends, or bulk-selects anything. There is no checkbox column.
 *
 * Task 24 adds the evidence drawer: activating a row (click, Enter, or Space, via `SeatTable`'s
 * `onSelectSeat`) sets `selectedSeatId`, and the drawer is rendered conditionally on that id being
 * non-null -- mounting/unmounting it, rather than an internal `open` flag, is what lets
 * `EvidenceDrawer`'s own mount-time `document.activeElement` capture always see the row that was
 * just activated. Closing it (`onClose`) clears the id, unmounting the drawer and, per its own
 * focus-restore contract, handing focus back to that row.
 */
import { useEffect, useState } from "react";
import { useSearchParams } from "react-router";
import { fetchJson } from "../api/client";
import type { Currency, DormancyState, ScanStatus, SeatPageDto } from "../api/types";
import EvidenceDrawer from "./EvidenceDrawer";
import ArchivedAccounts from "./ArchivedAccounts";
import Leavers, { LEAVERS_UNAVAILABLE } from "./Leavers";
import SeatTable from "./SeatTable";
import { visuallyHidden } from "../styles/visuallyHidden";
import ChevronLeftRoundedIcon from "@mui/icons-material/ChevronLeftRounded";
import ChevronRightRoundedIcon from "@mui/icons-material/ChevronRightRounded";
import { Alert, Box, Button, Chip, LinearProgress, Stack, TextField, Typography } from "@mui/material";

export interface SeatsProps {
  jobId: string;
  /** The tenant's own currency (`SessionDto.currency`) -- see `SeatTable`'s doc comment for why
   *  this is threaded all the way down rather than assumed. */
  sessionCurrency: Currency;
  /**
   * The scan's status, from `App`'s one poller. The seat list joins each seat's verdict, so
   * until the scan finishes it is empty -- and this screen used to fetch once and keep saying
   * "No seats on this page." after the scan had finished (pre-launch audit). A new status
   * refetches, as AiSeats, Security and History already do.
   */
  scanStatus?: ScanStatus | null;
  /** The agent is on (`SessionDto.agentEnabled`): each seat row gets a Propose menu. */
  agentEnabled?: boolean;
  /** `SessionDto.suspensionsEnabled`: the Propose menu offers a suspension. */
  suspensionsEnabled?: boolean;
}

const PAGE_SIZE = 50;

/**
 * The filter menu. Three of these are dormancy states; `MISSED_BY_LAST_LOGIN` is not -- it is a
 * subset of ACTIVE (seats in use that last sign-in alone would call dormant), sent to the backend
 * as its own query parameter rather than as a state. Kept in one menu anyway because to an admin
 * it is simply another way of asking "which seats?".
 */
export type SeatsFilterValue =
  | DormancyState
  | ""
  | "MISSED_BY_LAST_LOGIN"
  | "AT_RISK"
  | "NEVER_USED"
  | "NEVER_SIGNED_IN"
  | "IDLE"
  | "SUSPENDED_LICENSED"
  | BriefSeatsFilter;

/**
 * The filters a dashboard brief action links to (Rule 9): each lists exactly the seats its action
 * counts, so "Review" opens a list as long as the number on the card. `DORMANT` alone is both
 * kinds of dormant seat, and `AT_RISK` alone includes seats projected past the renewal date, so
 * neither would. The strings match `BriefFactsBuilder`'s link values.
 */
type BriefSeatsFilter = "DORMANT_SUSPENDED" | "DORMANT_ENABLED" | "AT_RISK_BEFORE_RENEWAL";

const FILTER_OPTIONS: Array<{ value: SeatsFilterValue; label: string }> = [
  { value: "", label: "All" },
  { value: "DORMANT", label: "Dormant" },
  { value: "DORMANT_SUSPENDED", label: "Dormant, suspended" },
  { value: "DORMANT_ENABLED", label: "Dormant, not suspended" },
  // Spec 2026-11-20 §2.4: the lists Ask Radar's answers counted (Rule 9).
  { value: "IDLE", label: "Idle (dormant, holds a licence)" },
  { value: "SUSPENDED_LICENSED", label: "Suspended, still licensed" },
  { value: "ACTIVE", label: "Active" },
  { value: "UNKNOWN", label: "Unknown" },
  { value: "MISSED_BY_LAST_LOGIN", label: "In use, but not signed in recently" },
  { value: "AT_RISK", label: "At risk" },
  { value: "AT_RISK_BEFORE_RENEWAL", label: "Likely unused by renewal" },
  { value: "NEVER_USED", label: "Never used" },
  { value: "NEVER_SIGNED_IN", label: "Never signed in" },
];

/** The views most admins want, one click away; the menu keeps every filter, including the
 *  narrower ones dashboard links open on. */
const QUICK_FILTERS: ReadonlyArray<{ value: SeatsFilterValue; label: string }> = [
  { value: "", label: "All" },
  { value: "DORMANT", label: "Dormant" },
  { value: "ACTIVE", label: "Active" },
  { value: "UNKNOWN", label: "Unknown" },
  { value: "NEVER_USED", label: "Never used" },
];

/** Every view the quick filters don't cover, for the menu beside them. */
const MORE_FILTERS = FILTER_OPTIONS.filter((option) => !QUICK_FILTERS.some((quick) => quick.value === option.value));

type SeatsError = "unauthenticated" | "notFound" | "scanFailed" | "error" | null;

function buildSeatsUrl(jobId: string, page: number, size: number, filter: SeatsFilterValue): string {
  const params = new URLSearchParams({ page: String(page), size: String(size) });
  if (filter === "MISSED_BY_LAST_LOGIN") {
    params.set("lastLoginMisleading", "true");
  } else if (filter === "AT_RISK") {
    params.set("atRisk", "true");
  } else if (filter === "NEVER_USED") {
    params.set("neverUsed", "true");
  } else if (filter === "NEVER_SIGNED_IN") {
    params.set("neverSignedIn", "true");
  } else if (filter === "IDLE") {
    params.set("state", "DORMANT");
    params.set("licensed", "true");
  } else if (filter === "SUSPENDED_LICENSED") {
    params.set("suspended", "true");
    params.set("licensed", "true");
  } else if (filter === "DORMANT_SUSPENDED" || filter === "DORMANT_ENABLED") {
    params.set("state", "DORMANT");
    params.set("suspended", String(filter === "DORMANT_SUSPENDED"));
    // The brief's "suspended, still licensed" action counts only seats with a licence to release.
    if (filter === "DORMANT_SUSPENDED") params.set("licensed", "true");
  } else if (filter === "AT_RISK_BEFORE_RENEWAL") {
    params.set("beforeRenewal", "true");
  } else if (filter !== "") {
    params.set("state", filter);
  }
  return `/api/v1/scans/${jobId}/seats?${params.toString()}`;
}

function noticeFor(error: SeatsError): string {
  switch (error) {
    case "unauthenticated":
      return "Your session expired. Reconnect to see the seat list.";
    case "notFound":
      return "We can't find that scan any more. Reload the page to start a new one.";
    case "scanFailed":
      return "This scan didn't finish, so there's no seat list to show.";
    default:
      return "We couldn't load the seat list. Reload to try again.";
  }
}

/**
 * The filter lives in the address (`/people?filter=DORMANT_ENABLED`), so a dashboard link, a
 * reload and the back button all land on the same list. An unknown value is "All".
 */
function filterFromParam(raw: string | null): SeatsFilterValue {
  return FILTER_OPTIONS.some((option) => option.value === raw) ? (raw as SeatsFilterValue) : "";
}

function Seats({ jobId, sessionCurrency, scanStatus = null, agentEnabled = false, suspensionsEnabled = false }: SeatsProps) {
  const [searchParams, setSearchParams] = useSearchParams();
  const stateFilter = filterFromParam(searchParams.get("filter"));
  const moreSelected = MORE_FILTERS.some((option) => option.value === stateFilter);
  // The page we ask for. Rendering (the "Page X of Y" text, the Previous/Next disabled state)
  // trusts `data.page` -- the server's own echo of the page it actually returned, after its own
  // clamping (`SeatController.normalizedPage`) -- rather than this local request value, so the
  // two can never silently drift the way `useScanPoll` avoids trusting anything but its own last
  // fetched `ScanStatusDto`.
  const [requestedPage, setRequestedPage] = useState(0);
  // What was loaded, and for which request. `data` is only the page for the CURRENT request:
  // while another filter's or page's rows are still in flight, the old ones are not shown under
  // the new heading (audit B25) -- the loading state is, as on first load.
  const requestKey = `${jobId}|${requestedPage}|${stateFilter}`;
  const [loaded, setLoaded] = useState<{ key: string; page: SeatPageDto } | null>(null);
  const data = loaded?.key === requestKey ? loaded.page : null;
  const [error, setError] = useState<SeatsError>(null);
  const [selectedSeatId, setSelectedSeatId] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;

    // `setError` is only ever called from inside this async continuation, never synchronously
    // at the top of the effect -- clearing it eagerly on every dependency change would fire a
    // second render before the fetch has even started, for no visible benefit (the "loading"
    // paragraph below already covers that gap: `data` is null until this request's page lands).
    fetchJson<SeatPageDto>(buildSeatsUrl(jobId, requestedPage, PAGE_SIZE, stateFilter)).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value) {
        setLoaded({ key: requestKey, page: result.value });
        setError(null);
        return;
      }
      if (result.kind === "unauthenticated" || result.kind === "notFound" || result.kind === "scanFailed") {
        setError(result.kind);
        return;
      }
      setError("error");
    });

    return () => {
      cancelled = true;
    };
    // `scanStatus` refetches without changing `requestKey`, so the rows already shown stay up
    // while the fresh page loads rather than flashing back to "Loading seats…".
  }, [jobId, requestedPage, stateFilter, requestKey, scanStatus]);

  function handleStateFilterChange(next: SeatsFilterValue) {
    setSearchParams(
      (current) => {
        const params = new URLSearchParams(current);
        if (next === "") params.delete("filter");
        else params.set("filter", next);
        return params;
      },
      { replace: true },
    );
    setRequestedPage(0);
  }

  // Nothing judged yet: the list is empty because the scan is still running, not because the
  // domain has no seats.
  const stillScanning =
    data !== null && data.seats.length === 0 && (data.status === "QUEUED" || data.status === "ROSTER_READY");

  const currentPage = data?.page ?? requestedPage;
  const totalPages = data ? Math.max(1, Math.ceil(data.totalCount / data.size)) : 1;

  return (
    <Box component="main">
      <Stack
        direction={{ xs: "column", sm: "row" }}
        spacing={2}
        sx={{ justifyContent: "space-between", alignItems: { xs: "stretch", sm: "flex-end" }, mb: { xs: 2.5, md: 3.5 } }}
      >
        <Box>
          <Typography variant="overline" component="p" sx={{ color: "primary.main" }}>
            Seat by seat
          </Typography>
          <Typography variant="h2" component="h1">
            Seats
          </Typography>
        </Box>

        {data !== null && !stillScanning && (
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", m: 0 }} aria-live="polite">
            {data.totalCount} {data.totalCount === 1 ? "seat" : "seats"}
          </Typography>
        )}
      </Stack>

      {/* One filter control, not two (2026-11-11): the common views as chips, the narrower ones (which
          the dashboard's links open on) in a menu beside them. The menu shows its placeholder while a
          chip's view is on. */}
      <Stack
        direction="row"
        spacing={1}
        useFlexGap
        role="group"
        aria-label="Quick filters"
        sx={{ flexWrap: "wrap", alignItems: "center", mb: 2 }}
      >
        {QUICK_FILTERS.map((f) => {
          const selected = stateFilter === f.value;
          return (
            <Chip
              key={f.value || "ALL"}
              label={f.label}
              clickable
              color={selected ? "primary" : "default"}
              variant={selected ? "filled" : "outlined"}
              aria-pressed={selected}
              onClick={() => handleStateFilterChange(f.value)}
              sx={selected ? undefined : { bgcolor: "background.paper" }}
            />
          );
        })}
        {/* A native <select>, styled by MUI: the browser's own control is better on mobile and
            with assistive technology than a hand-built listbox. */}
        <TextField
          select
          id="seats-state-filter"
          label="More views"
          size="small"
          value={moreSelected ? stateFilter : ""}
          onChange={(event) => handleStateFilterChange(event.target.value as SeatsFilterValue)}
          slotProps={{ select: { native: true }, inputLabel: { sx: visuallyHidden } }}
          sx={{
            minWidth: 200,
            bgcolor: "background.paper",
            "& .MuiOutlinedInput-root": { borderRadius: 999 },
            "& select": { py: "5px", fontSize: "0.8125rem", fontWeight: moreSelected ? 600 : 400 },
            "& legend": { display: "none" },
            "& fieldset": { top: 0, ...(moreSelected ? { borderColor: "primary.main", borderWidth: 2 } : {}) },
          }}
        >
          <option value="">More views</option>
          {MORE_FILTERS.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </TextField>
      </Stack>

      {error && (
        <Alert
          severity={error === "unauthenticated" ? "warning" : "error"}
          variant="outlined"
          action={
            error === "unauthenticated" ? (
              <Button href="/oauth2/authorize" size="small">
                Reconnect Google Workspace
              </Button>
            ) : undefined
          }
        >
          {noticeFor(error)}
        </Alert>
      )}

      {!error && data === null && (
        <Stack spacing={1.5} sx={{ maxWidth: 420 }}>
          <Typography component="p">Loading seats…</Typography>
          <LinearProgress aria-hidden />
        </Stack>
      )}

      {!error && stillScanning && (
        <Stack spacing={1.5} sx={{ maxWidth: 480 }}>
          <Typography component="p">
            Still checking which seats have been used. The list appears here as soon as the scan finishes.
          </Typography>
          <LinearProgress aria-hidden />
        </Stack>
      )}

      {!error && data !== null && !stillScanning && (
        <>
          <SeatTable page={data} currency={sessionCurrency} onSelectSeat={setSelectedSeatId} agentEnabled={agentEnabled} suspensionsEnabled={suspensionsEnabled} />
          <ArchivedAccounts archived={data.archivedAccounts ?? []} vaultFormerEmployees={data.vaultFormerEmployees ?? []} />
          {data.leaversUnavailable ? (
            <Typography component="p" variant="body2" role="status" sx={{ mt: 3, color: "text.secondary" }}>
              {LEAVERS_UNAVAILABLE}
            </Typography>
          ) : (
            <Leavers leavers={data.leavers ?? []} />
          )}
          {data.addOnsRead === false && (
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1.5 }}>
              Add-on licences could not be checked on this scan.
            </Typography>
          )}
          {(data.addOnsUnread ?? []).length > 0 && (
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1.5 }}>
              Could not read on this scan: {(data.addOnsUnread ?? []).join(", ")}.
            </Typography>
          )}

          {selectedSeatId !== null && (
            <EvidenceDrawer seatId={selectedSeatId} jobId={jobId} onClose={() => setSelectedSeatId(null)} />
          )}

          {totalPages > 1 && (
            <Stack
              component="nav"
              aria-label="Seats pages"
              direction="row"
              spacing={2}
              sx={{ justifyContent: "center", alignItems: "center", mt: 2.5 }}
            >
              <Button
                type="button"
                variant="outlined"
                startIcon={<ChevronLeftRoundedIcon />}
                onClick={() => setRequestedPage(currentPage - 1)}
                disabled={currentPage === 0}
              >
                Previous
              </Button>
              <Typography component="span" variant="body2" sx={{ color: "text.secondary" }}>
                Page {currentPage + 1} of {totalPages}
              </Typography>
              <Button
                type="button"
                variant="outlined"
                endIcon={<ChevronRightRoundedIcon />}
                onClick={() => setRequestedPage(currentPage + 1)}
                disabled={currentPage >= totalPages - 1}
              >
                Next
              </Button>
            </Stack>
          )}
        </>
      )}
    </Box>
  );
}

export default Seats;
