/**
 * Root component. A small state machine on the session response -- no router library, per the
 * Task 22 brief: unauthenticated -> Connect; authenticated -> a two-screen switch between
 * Dashboard and Seats. Task 21 flagged the session routing as unwired; Task 22 closed that. Task
 * 23's ruling closes a second gap the same review flagged: `Seats` was built with no way to
 * reach it, so this file now also owns a minimal `view` switch -- two buttons, local state, no
 * router library, per the same "no router" constraint the session switch already follows. Task
 * 25 (Settings) extends this same switch rather than introducing a second mechanism.
 *
 * Job creation moves here from `Dashboard` (Task 23's ruling). Both screens the nav can reach
 * need to look at the *same* scan, and `Dashboard` previously created its own job in local state
 * with no way for a sibling screen to see the id. `Dashboard`'s own self-creating fallback
 * (`jobId?: string`, and a POST of its own when the prop is absent) is untouched -- it still
 * exists for any caller that renders `Dashboard` on its own, tested directly in
 * `Dashboard.test.tsx`. Here, `App` always has a real `jobId` by the time it renders the nav, so
 * it passes it down as a prop and neither screen's own creation path ever fires.
 *
 * Two things Settings can change reach back up here. A saved plan replaces the session `App`
 * loaded at sign-in, so no screen -- Settings itself, on its next visit -- seeds from the old
 * plan. A confirmed disconnect moves the state machine to `disconnected`: the nav, the screens
 * and the poller all go, and only the outcome remains, with its way back to Connect.
 *
 * A third (pre-launch audit): a currency change or a price override reprices the scan
 * server-side, but the poll had stopped for good when the scan settled, so the dashboard's spend
 * row kept the old amount under the new currency's header. Settings now reports each repricing
 * save through `onRepriced`, which asks the poll for the scan again (`scanRefresh`). A plan save
 * does not: nothing the status endpoint returns depends on the plan.
 */
import { lazy, Suspense, useCallback, useEffect, useState } from "react";
import { fetchJson, startScan, type StartScanOutcome } from "./api/client";
import type { SessionDto } from "./api/types";
import { BillingProvider } from "./hooks/BillingProvider";
import { useScanPoll } from "./hooks/useScanPoll";
import { nextFreeScanText } from "./lib/billing";
import { scanLimitNotice, PRODUCT_NAME } from "./lib/copy";
import Connect from "./screens/Connect";
import LegalLinks from "./screens/LegalLinks";
import { DisconnectedNotice } from "./screens/DisconnectSection";
import type { SeatsFilterValue } from "./screens/Seats";

// The signed-in screens load on demand. A visitor arriving from the Marketplace or a search
// result only needs Connect, and until the bundle arrives they see nothing at all (the static
// fallback is hidden before first paint to avoid a flash) -- so the tables, drawer and forms
// behind sign-in must not ride along in the first download.
const Dashboard = lazy(() => import("./screens/Dashboard"));
import Logo from "./screens/Logo";
const Seats = lazy(() => import("./screens/Seats"));
const Settings = lazy(() => import("./screens/Settings"));
const AiSeats = lazy(() => import("./screens/AiSeats"));
const History = lazy(() => import("./screens/History"));
const Security = lazy(() => import("./screens/Security"));
import AutoAwesomeRoundedIcon from "@mui/icons-material/AutoAwesomeRounded";
import DashboardRoundedIcon from "@mui/icons-material/DashboardRounded";
import HistoryRoundedIcon from "@mui/icons-material/HistoryRounded";
import LogoutRoundedIcon from "@mui/icons-material/LogoutRounded";
import ShieldRoundedIcon from "@mui/icons-material/ShieldRounded";
import PeopleAltRoundedIcon from "@mui/icons-material/PeopleAltRounded";
import SettingsRoundedIcon from "@mui/icons-material/SettingsRounded";
import {
  Alert,
  AppBar,
  Box,
  Button,
  Chip,
  CircularProgress,
  Container,
  IconButton,
  LinearProgress,
  Link,
  Stack,
  Toolbar,
  Tooltip,
  Typography,
} from "@mui/material";
import type { ReactNode } from "react";

type SessionState =
  | { kind: "loading" }
  | { kind: "unauthenticated" }
  | { kind: "unavailable" }
  | { kind: "authenticated"; session: SessionDto }
  | { kind: "disconnected"; primaryDomain: string; revokedAtGoogle: boolean };

type View = "dashboard" | "seats" | "ai" | "history" | "security" | "settings";

const VIEWS: readonly View[] = ["dashboard", "seats", "ai", "history", "security", "settings"];

/**
 * The view a link asked for with `?view=`, e.g. the change email's "See what changed", which
 * opens History. Read once, then removed from the address bar, so a later reload does not keep
 * jumping back to it.
 */
function initialView(): View {
  const params = new URLSearchParams(window.location.search);
  const requested = params.get("view");
  if (requested === null) return "dashboard";
  params.delete("view");
  const query = params.toString();
  window.history.replaceState(null, "", `${window.location.pathname}${query ? `?${query}` : ""}${window.location.hash}`);
  return (VIEWS as readonly string[]).includes(requested) ? (requested as View) : "dashboard";
}

function App() {
  const [state, setState] = useState<SessionState>({ kind: "loading" });
  const [jobId, setJobId] = useState<string | null>(null);
  const [jobCreationFailure, setJobCreationFailure] = useState<Exclude<StartScanOutcome, { kind: "started" }> | null>(
    null,
  );
  // Bumped to ask for the scan again: after Settings reprices it, or when the dashboard's "Start
  // a new scan" leads back to the same job (one still running), whose poll had already stopped.
  const [scanRefresh, setScanRefresh] = useState(0);
  const [view, setView] = useState<View>(initialView);
  // The filter the Seats view opens on. Only the dashboard's divergence sentence sets it to
  // anything but "All"; the nav's own Seats button resets it, so arriving at Seats the ordinary
  // way never silently inherits a filter from an earlier click.
  const [seatsFilter, setSeatsFilter] = useState<SeatsFilterValue>("");
  // A locked card's Upgrade, and the free-scan notice, open Settings, where the plan is chosen.
  const openPlan = useCallback(() => setView("settings"), []);

  // Settings gates its CSV export on the scan's own state: `ExportController` throws a 409 on a
  // FAILED job, so an always-live link navigates the browser straight to a raw JSON error body
  // (final whole-branch review, important 6). Only the terminal status is needed there, and
  // `useScanPoll` stops the moment it reaches one, so this costs nothing once a scan settles.
  // `Dashboard` is handed this same poll rather than running a second one for the same job
  // (audit B26); it keeps a poller of its own only for when it is rendered with no `App` above it.
  const scanPoll = useScanPoll(jobId, scanRefresh);

  // Bumped by the unavailable notice's Retry, to ask for the session again.
  const [sessionAttempt, setSessionAttempt] = useState(0);
  // Whether this page load began signed out. Only then may Connect offer Google Analytics: a
  // Connect reached by signing out shares a document with the app and must never load it.
  const [startedSignedOut, setStartedSignedOut] = useState<boolean | null>(null);

  useEffect(() => {
    let cancelled = false;

    fetchJson<SessionDto>("/api/v1/session").then((result) => {
      if (cancelled) return;
      setStartedSignedOut((started) => started ?? (result.kind !== "ok" && result.kind !== "error"));
      if (result.kind === "ok") {
        setState({ kind: "authenticated", session: result.value });
      } else if (result.kind === "error") {
        // The service is down or unreachable (a 5xx, or no response at all). Connect used to
        // be shown here too, which sent a connected admin through Google's consent for
        // nothing and back to Connect again, in a loop, for as long as the outage lasted.
        setState({ kind: "unavailable" });
      } else {
        // Not signed in. Zero-friction onboarding (CLAUDE.md rule 4): the screen that offers
        // to connect.
        setState({ kind: "unauthenticated" });
      }
    });

    return () => {
      cancelled = true;
    };
  }, [sessionAttempt]);

  useEffect(() => {
    if (state.kind !== "authenticated") return;
    let cancelled = false;

    startScan({}).then((outcome) => {
      if (cancelled) return;
      if (outcome.kind === "started") {
        setJobId(outcome.jobId);
      } else if (outcome.kind === "freeScanUsed" && outcome.latestJobId) {
        // Billing: this load asked for a scan, as every load does; the free one is used, so the
        // latest scan is shown, with the next free date on the dashboard.
        setJobId(outcome.latestJobId);
      } else {
        setJobCreationFailure(outcome);
      }
    });

    return () => {
      cancelled = true;
    };
  }, [state.kind]);

  if (state.kind === "loading") return null;
  if (state.kind === "unauthenticated") return <Connect analytics={startedSignedOut === true} />;
  if (state.kind === "unavailable") {
    return (
      <NoticePage>
        <Alert
          severity="warning"
          variant="outlined"
          sx={{ maxWidth: 560 }}
          action={
            <Button
              color="inherit"
              size="small"
              onClick={() => {
                setState({ kind: "loading" });
                setSessionAttempt((n) => n + 1);
              }}
            >
              Retry
            </Button>
          }
        >
          We can't reach the service right now. Nothing is lost: try again in a minute.
        </Alert>
      </NoticePage>
    );
  }
  if (state.kind === "disconnected") {
    return (
      <NoticePage>
        <Box sx={{ maxWidth: 560 }}>
          <DisconnectedNotice
            primaryDomain={state.primaryDomain}
            revokedAtGoogle={state.revokedAtGoogle}
            onReturn={() => setState({ kind: "unauthenticated" })}
          />
        </Box>
      </NoticePage>
    );
  }

  if (jobCreationFailure) {
    return (
      <NoticePage>
        <Alert severity="error" variant="outlined">
          {/* A reload would only send the same request into the same 429. This start carries no
              `force`, so only the daily cap can refuse it. */}
          {jobCreationFailure.kind === "rateLimited"
            ? scanLimitNotice("daily", jobCreationFailure.retryAfterSeconds)
            : jobCreationFailure.kind === "freeScanUsed" && jobCreationFailure.nextFreeScanAt
              ? nextFreeScanText(jobCreationFailure.nextFreeScanAt)
              : "We could not start a scan. Reload the page to try again."}
        </Alert>
      </NoticePage>
    );
  }

  if (jobId === null) {
    return (
      <NoticePage>
        <Stack direction="row" spacing={2} sx={{ alignItems: "center" }}>
          <CircularProgress size={22} thickness={5} />
          <Typography component="p">Reading your directory…</Typography>
        </Stack>
      </NoticePage>
    );
  }

  /** Whatever the server says, this browser is signed out: the next load starts at Connect. */
  const signOut = () => {
    void fetchJson<void>("/api/v1/session/logout", { method: "POST" }).then(() => {
      setJobId(null);
      setJobCreationFailure(null);
      setView("dashboard");
      setState({ kind: "unauthenticated" });
    });
  };

  const navItems: Array<{ view: View; label: string; icon: ReactNode; onClick: () => void }> = [
    { view: "dashboard", label: "Dashboard", icon: <DashboardRoundedIcon />, onClick: () => setView("dashboard") },
    {
      view: "seats",
      label: "Seats",
      icon: <PeopleAltRoundedIcon />,
      onClick: () => {
        setSeatsFilter("");
        setView("seats");
      },
    },
    { view: "ai", label: "AI seats", icon: <AutoAwesomeRoundedIcon />, onClick: () => setView("ai") },
    { view: "history", label: "History", icon: <HistoryRoundedIcon />, onClick: () => setView("history") },
    { view: "security", label: "Security", icon: <ShieldRoundedIcon />, onClick: () => setView("security") },
    { view: "settings", label: "Settings", icon: <SettingsRoundedIcon />, onClick: () => setView("settings") },
  ];

  return (
    <BillingProvider onOpenPlan={openPlan}>
      {/* The nav sits ahead of every screen's content, which is exactly the case a skip link
          exists for. Visually hidden until it receives keyboard focus. */}
      <Link
        href="#app-main"
        sx={{
          position: "absolute",
          left: 16,
          // Far enough off-screen that its shadow cannot peek over the top edge.
          top: -100,
          zIndex: (t) => t.zIndex.tooltip,
          px: 2,
          py: 1,
          borderRadius: 2,
          bgcolor: "background.paper",
          boxShadow: 3,
          "&:focus": { top: 12 },
        }}
      >
        Skip to content
      </Link>
      <AppBar position="sticky">
        <Container maxWidth="lg">
          <Toolbar disableGutters sx={{ gap: { xs: 1, sm: 2 }, minHeight: { xs: 60, md: 68 } }}>
            <Stack direction="row" spacing={1.25} sx={{ alignItems: "center", mr: { md: 3 } }}>
              <Logo size={32} />
              <Box component="span" sx={{ fontWeight: 600, display: { xs: "none", lg: "inline" } }}>
                {PRODUCT_NAME}
              </Box>
            </Stack>

            {/* Buttons with aria-current, not MUI Tabs: these switch the page, so they are
                navigation, and aria-current="page" is how navigation announces where you are.
                Tabs would announce "tab, selected" -- the semantics of a widget, not a site. */}
            <Box component="nav" aria-label="Main" sx={{ display: "flex", gap: { xs: 0, sm: 0.5 }, flexGrow: 1 }}>
              {navItems.map((item) => {
                const current = view === item.view;
                return (
                  <Button
                    key={item.view}
                    type="button"
                    onClick={item.onClick}
                    aria-current={current ? "page" : undefined}
                    startIcon={item.icon}
                    sx={{
                      color: current ? "primary.main" : "text.secondary",
                      // Six items must fit beside the logo at every width without the bar
                      // scrolling sideways: icons only on a phone, labels only up to a small
                      // laptop, both from `lg`. The label is always the button's accessible name.
                      minWidth: 0,
                      px: { xs: 1, sm: 1.25, lg: 2 },
                      whiteSpace: "nowrap",
                      bgcolor: current ? "brand.soft" : "transparent",
                      "& .MuiButton-startIcon": {
                        display: { xs: "inherit", sm: "none", lg: "inherit" },
                        ml: { xs: 0, lg: -0.5 },
                        mr: { xs: 0, lg: 1 },
                      },
                      "&:hover": { bgcolor: "brand.soft" },
                    }}
                  >
                    <Box component="span" sx={labelVisibility}>
                      {item.label}
                    </Box>
                  </Button>
                );
              })}
            </Box>

            <Chip
              label={state.session.primaryDomain}
              variant="outlined"
              size="small"
              sx={{ display: { xs: "none", md: "inline-flex" } }}
            />
            {/* B14: ends this browser's session only. Deleting the data is Settings' job. */}
            <Tooltip title="Sign out">
              <IconButton aria-label="Sign out" onClick={signOut} size="small" sx={{ color: "text.secondary" }}>
                <LogoutRoundedIcon fontSize="small" />
              </IconButton>
            </Tooltip>
          </Toolbar>
        </Container>
      </AppBar>
      <Box id="app-main" tabIndex={-1} sx={{ outline: "none" }}>
        <Container maxWidth="lg" sx={{ py: { xs: 3, md: 5 } }}>
          <Suspense fallback={<LinearProgress aria-label="Loading" />}>
            {view === "dashboard" && (
              <Dashboard
                jobId={jobId}
                poll={scanPoll}
                onScanStarted={(startedJobId) => {
                  setJobId(startedJobId);
                  setScanRefresh((n) => n + 1);
                }}
                sessionCurrency={state.session.currency}
                onDeclarePlan={() => setView("settings")}
                onOpenHistory={() => setView("history")}
                onShowMissedSeats={() => {
                  setSeatsFilter("MISSED_BY_LAST_LOGIN");
                  setView("seats");
                }}
                onOpenLink={(target, seatsFilter) => {
                  if (target === "seats") {
                    // The brief's `link.seatsFilter` is a bare `string | null` on the wire (it is
                    // not typed against `SeatsFilterValue` server-side), so the cast is still
                    // needed even though `SeatsFilterValue` covers every value the brief sends
                    // ("DORMANT_SUSPENDED", "DORMANT_ENABLED", "AT_RISK_BEFORE_RENEWAL",
                    // "NEVER_USED"), each listing exactly the seats its action counts.
                    setSeatsFilter((seatsFilter ?? "") as SeatsFilterValue);
                    setView("seats");
                  } else if (target === "ai" || target === "security" || target === "settings") {
                    setView(target);
                  }
                }}
              />
            )}
            {view === "seats" && (
              <Seats
                jobId={jobId}
                sessionCurrency={state.session.currency}
                initialFilter={seatsFilter}
                scanStatus={scanPoll.data?.status ?? null}
              />
            )}
            {view === "ai" && <AiSeats jobId={jobId} scanStatus={scanPoll.data?.status ?? null} />}
            {view === "history" && <History scanStatus={scanPoll.data?.status ?? null} />}
            {view === "security" && <Security jobId={jobId} scanStatus={scanPoll.data?.status ?? null} />}
            {view === "settings" && (
              <Settings
                session={state.session}
                jobId={jobId}
                scanStatus={scanPoll.data?.status ?? null}
                // The session is fetched once, at sign-in. A saved plan replaces it here so that
                // Settings, remounted on the next visit, never seeds its form from the old plan.
                onSessionChange={(session) => setState({ kind: "authenticated", session })}
                onRepriced={() => setScanRefresh((n) => n + 1)}
                onDisconnected={({ revokedAtGoogle }) => {
                  // Dropping the job stops the poller: there is no tenant left for it to ask about.
                  setJobId(null);
                  setState({ kind: "disconnected", primaryDomain: state.session.primaryDomain, revokedAtGoogle });
                }}
              />
            )}
          </Suspense>
        </Container>
      </Box>
      <Container component="footer" maxWidth="lg">
        <LegalLinks />
      </Container>
    </BillingProvider>
  );
}

/**
 * The nav label on a phone: hidden from sight, kept for screen readers. `display: none` would
 * remove the button's accessible name along with the text.
 */
const labelVisibility = {
  position: { xs: "absolute", sm: "static" },
  width: { xs: "1px", sm: "auto" },
  height: { xs: "1px", sm: "auto" },
  overflow: { xs: "hidden", sm: "visible" },
  clip: { xs: "rect(0 0 0 0)", sm: "auto" },
  whiteSpace: "nowrap",
} as const;

/** Full-height centred page for the states outside the signed-in shell: before a job exists,
 *  and after a disconnect. */
function NoticePage({ children }: { children: ReactNode }) {
  return (
    <Box component="main" sx={{ minHeight: "100vh", display: "grid", placeItems: "center", px: 2 }}>
      {children}
    </Box>
  );
}

export default App;
