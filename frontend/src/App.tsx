/**
 * Root component. Two layers. The session response decides which world the visitor is in:
 * unauthenticated -> Connect (at whatever path they arrived on); authenticated -> the shell, whose
 * screens are routes (`/home`, `/people`, `/people/ai`, `/activity`, `/security`, `/settings`),
 * so every screen has an address that survives a reload, a bookmark and an email link.
 *
 * Legacy addresses keep working. `?view=history` (the old change email's link) is mapped once to
 * its route and the parameter dropped; `/p/:id` (a proposal link) lands on Home with the proposal
 * selected; anything unknown is Home. The seats filter is the `?filter=` query of `/people`.
 *
 * Job creation lives here (Task 23's ruling). Every screen the nav can reach needs to look at the
 * *same* scan, so `App` creates it once and passes the id down; `Dashboard`'s own self-creating
 * fallback still exists for any caller that renders it on its own.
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
 *
 * A session whose admin was replaced may read but not write (rulings 37, 77), and every load asks
 * for a scan, which is a write. So a refused load falls back on the latest scan (`GET
 * /api/v1/scans`) and shows the normal app under the "sign in again" sentence, which is on every
 * screen because any screen's write would be refused. With no scan to show, the sentence stands
 * alone with Sign out. The one POST per load is not repeated.
 */
import { lazy, Suspense, useCallback, useEffect, useRef, useState } from "react";
import { Navigate, NavLink, Route, Routes, useLocation, useNavigate, useParams } from "react-router";
import { fetchJson, startScan, type StartScanOutcome } from "./api/client";
import type { LatestScanDto, SessionDto } from "./api/types";
import { BillingProvider } from "./hooks/BillingProvider";
import { useScanPoll } from "./hooks/useScanPoll";
import { SignInAgainAlert } from "./screens/SignInAgain";
import { freeScanUsedText } from "./lib/billing";
import { scanLimitNotice, PRODUCT_NAME } from "./lib/copy";
import Connect from "./screens/Connect";
import LegalLinks from "./screens/LegalLinks";
import { DisconnectedNotice } from "./screens/DisconnectSection";

// The signed-in screens load on demand. A visitor arriving from the Marketplace or a search
// result only needs Connect, and until the bundle arrives they see nothing at all (the static
// fallback is hidden before first paint to avoid a flash) -- so the tables, drawer and forms
// behind sign-in must not ride along in the first download.
const Home = lazy(() => import("./screens/Home"));
import Logo from "./screens/Logo";
const Seats = lazy(() => import("./screens/Seats"));
const Settings = lazy(() => import("./screens/Settings"));
const AiSeats = lazy(() => import("./screens/AiSeats"));
const Activity = lazy(() => import("./screens/Activity"));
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

/**
 * Whether the server marked this browser as signed in on this page load (`wr_app=1`, set or cleared
 * by `SecurityHeadersFilter` on every document it serves; the session cookie itself is HttpOnly).
 * index.html's inline script reads the same cookie to hide the static landing before first paint.
 * A browser without the mark was not signed in a moment ago, so until the session answers it is
 * shown Connect, the same text the static copy already painted, instead of nothing; and when the
 * session request fails in any way it stays on Connect rather than the outage alert. That is what
 * the crawlers that render JavaScript hit: Bing's and Google's renderers obey robots.txt for the
 * page's own requests, and with the session call blocked the page they indexed for `/` was the
 * alert, with no heading and none of the landing copy (Bing Webmaster Tools and Search Console,
 * 2026-11-03; Bing still rendered the alert after robots.txt allowed the call, so the page must not
 * depend on how that request fails). A marked browser keeps the old behaviour: a blank frame while
 * loading, and the alert on any failure, because showing a connected admin Connect during an
 * outage sent them through Google's consent for nothing, in a loop.
 */
function markedSignedIn(): boolean {
  return /(?:^|; )wr_app=1(?:;|$)/.test(document.cookie);
}

type SessionState =
  | { kind: "loading" }
  | { kind: "unauthenticated" }
  | { kind: "unavailable" }
  | { kind: "authenticated"; session: SessionDto }
  | { kind: "disconnected"; primaryDomain: string; revokedAtGoogle: boolean };

/** Where the old `?view=` values lead. History became Activity, with its tab kept in the address. */
const LEGACY_VIEW_ROUTES: Record<string, string> = {
  dashboard: "/home",
  seats: "/people",
  ai: "/people/ai",
  history: "/activity?tab=history",
  security: "/security",
  settings: "/settings",
};

/**
 * The legacy `?view=` link, e.g. the old change email's "See what changed". Mapped once and
 * dropped from the address, so a later reload does not keep jumping back to it. A value it does
 * not know is dropped and the page stays where it is.
 */
function LegacyViewRedirect() {
  const location = useLocation();
  const params = new URLSearchParams(location.search);
  const requested = params.get("view");
  if (requested === null) return null;
  params.delete("view");
  const target = LEGACY_VIEW_ROUTES[requested];
  if (target === undefined) {
    const rest = params.toString();
    return <Navigate to={`${location.pathname}${rest ? `?${rest}` : ""}${location.hash}`} replace />;
  }
  const [path, ownQuery = ""] = target.split("?");
  const merged = new URLSearchParams(ownQuery);
  params.forEach((value, key) => merged.set(key, value));
  const query = merged.toString();
  return <Navigate to={`${path}${query ? `?${query}` : ""}${location.hash}`} replace />;
}

/**
 * A proposal link opened signed out: its id waits here, across the round trip through Google's
 * consent, and Home opens on it once signed in. `sessionStorage` can be unavailable (a private
 * window, blocked site data); the link then simply lands on Home.
 */
const PENDING_PROPOSAL_KEY = "wr.pendingProposal";

function stashProposal(pathname: string) {
  const match = /^\/p\/([^/]+)\/?$/.exec(pathname);
  if (!match) return;
  try {
    sessionStorage.setItem(PENDING_PROPOSAL_KEY, decodeURIComponent(match[1]));
  } catch {
    // Storage unavailable: nothing to restore later, which is the same as no link.
  }
}

function takeStashedProposal(): string | null {
  try {
    const id = sessionStorage.getItem(PENDING_PROPOSAL_KEY);
    sessionStorage.removeItem(PENDING_PROPOSAL_KEY);
    return id;
  } catch {
    return null;
  }
}

/** `/p/:id`, the link a proposal is sent with: Home, with that proposal selected. */
function ProposalRedirect() {
  const { id = "" } = useParams();
  return <Navigate to={`/home?proposal=${encodeURIComponent(id)}`} replace />;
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
  // Another admin has connected since this session began: it may look, and every write says so.
  const [replaced, setReplaced] = useState(false);
  const navigate = useNavigate();
  const location = useLocation();
  // Where this page load arrived: a signed-out proposal link is read from it.
  const arrivalPath = useRef(location.pathname);
  // A locked card's Upgrade, and the free-scan notice, open Settings, where the plan is chosen.
  const openPlan = useCallback(() => navigate("/settings"), [navigate]);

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
      if (result.kind === "ok" && result.value) {
        setState({ kind: "authenticated", session: result.value });
      } else if (result.kind !== "unauthenticated" && markedSignedIn()) {
        // The service is down or unreachable (a 5xx, or no response at all). Connect used to
        // be shown here too, which sent a connected admin through Google's consent for
        // nothing and back to Connect again, in a loop, for as long as the outage lasted.
        // Only a browser marked signed in can loop, so only it gets the alert: one that was
        // never signed in stays on Connect whatever the failure looked like. A rendering
        // crawler's blocked request may reject, or resolve as a 4xx or as a 200 with an empty
        // or foreign body (an empty 200 reads as `ok` with no session: not a sign-in), and the
        // page it indexes must be Connect in every one of those cases.
        setState({ kind: "unavailable" });
      } else {
        // Not signed in. Zero-friction onboarding (CLAUDE.md rule 4): the screen that offers
        // to connect. A proposal link is kept for after the sign-in.
        stashProposal(arrivalPath.current);
        setState({ kind: "unauthenticated" });
      }
    });

    return () => {
      cancelled = true;
    };
  }, [sessionAttempt]);

  // Once signed in: the proposal link that was opened signed out, once. A link opened signed in
  // is `/p/:id` itself, which redirects on its own; its stash, if any, is dropped either way.
  useEffect(() => {
    if (state.kind !== "authenticated") return;
    const id = takeStashedProposal();
    if (id !== null && !location.pathname.startsWith("/p/")) {
      navigate(`/home?proposal=${encodeURIComponent(id)}`, { replace: true });
    }
    // Read once per sign-in: the location is not a reason to look again.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state.kind]);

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
      } else if (outcome.kind === "signInAgain") {
        setReplaced(true);
        void fetchJson<LatestScanDto>("/api/v1/scans").then((latest) => {
          if (cancelled) return;
          if (latest.kind === "ok" && latest.value?.jobId) setJobId(latest.value.jobId);
          else setJobCreationFailure(outcome);
        });
      } else {
        setJobCreationFailure(outcome);
      }
    });

    return () => {
      cancelled = true;
    };
  }, [state.kind]);

  /** Whatever the server says, this browser is signed out: the next load starts at Connect. */
  const signOut = () => {
    void fetchJson<void>("/api/v1/session/logout", { method: "POST" }).then(() => {
      setJobId(null);
      setJobCreationFailure(null);
      setReplaced(false);
      navigate("/home");
      setState({ kind: "unauthenticated" });
    });
  };

  // Not yet known: nothing for a browser marked signed in (its dashboard follows in a moment),
  // Connect for every other one, which is what its static copy already shows.
  if (state.kind === "loading") return markedSignedIn() ? null : <Connect analytics={false} />;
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
        <Stack spacing={2} sx={{ alignItems: "center", maxWidth: 560 }}>
          {jobCreationFailure.kind === "signInAgain" ? <SignInAgainAlert /> : <Alert severity="error" variant="outlined">
            {/* A reload would only send the same request into the same 429. This start carries no
                `force`, so only the daily cap can refuse it. */}
            {jobCreationFailure.kind === "rateLimited"
              ? scanLimitNotice("daily", jobCreationFailure.retryAfterSeconds)
              : jobCreationFailure.kind === "freeScanUsed"
                ? freeScanUsedText(jobCreationFailure.nextFreeScanAt)
                : "We could not start a scan. Reload the page to try again."}
          </Alert>}
          <Button size="small" onClick={signOut}>
            Sign out
          </Button>
        </Stack>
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

  const navItems: Array<{
    to: string;
    label: string;
    icon: ReactNode;
    end?: boolean;
  }> = [
    { to: "/home", label: "Home", icon: <DashboardRoundedIcon /> },
    // `end`: /people/ai is its own item, and must not light up People as well.
    {
      to: "/people",
      label: "People",
      icon: <PeopleAltRoundedIcon />,
      end: true,
    },
    { to: "/people/ai", label: "AI seats", icon: <AutoAwesomeRoundedIcon /> },
    { to: "/activity", label: "Activity", icon: <HistoryRoundedIcon /> },
    { to: "/security", label: "Security", icon: <ShieldRoundedIcon /> },
    { to: "/settings", label: "Settings", icon: <SettingsRoundedIcon /> },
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

            {/* Links with aria-current, not MUI Tabs: these switch the page, so they are
                navigation, and aria-current="page" is how navigation announces where you are
                (NavLink sets it). Tabs would announce "tab, selected" -- the semantics of a
                widget, not a site. */}
            <Box component="nav" aria-label="Main" sx={{ display: "flex", gap: { xs: 0, sm: 0.5 }, flexGrow: 1 }}>
              {navItems.map((item) => (
                <Button
                  key={item.to}
                  component={NavLink}
                  to={item.to}
                  end={item.end}
                  startIcon={item.icon}
                  sx={{
                    color: "text.secondary",
                    // Six items must fit beside the logo at every width without the bar
                    // scrolling sideways: icons only on a phone, labels only up to a small
                    // laptop, both from `lg`. The label is always the link's accessible name.
                    minWidth: 0,
                    px: { xs: 1, sm: 1.25, lg: 2 },
                    whiteSpace: "nowrap",
                    bgcolor: "transparent",
                    "&.active": {
                      color: "primary.main",
                      bgcolor: "brand.soft",
                    },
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
              ))}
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
          {replaced && <SignInAgainAlert sx={{ mb: 2.5 }} />}
          <Suspense fallback={<LinearProgress aria-label="Loading" />}>
            {/* Instead of the routes, not beside them: both would redirect in the same commit. */}
            {new URLSearchParams(location.search).has("view") ? (
              <LegacyViewRedirect />
            ) : (
              <Routes>
                <Route path="/" element={<Navigate to="/home" replace />} />
                <Route
                  path="/home"
                  element={
                    <Home
                      session={state.session}
                      onSessionChange={(session) => setState({ kind: "authenticated", session })}
                      onRepriced={() => setScanRefresh((n) => n + 1)}
                      jobId={jobId}
                      poll={scanPoll}
                      onScanStarted={(startedJobId) => {
                        setJobId(startedJobId);
                        setScanRefresh((n) => n + 1);
                      }}
                      sessionCurrency={state.session.currency}
                      onDeclarePlan={() => navigate("/settings")}
                      onOpenHistory={() => navigate("/activity?tab=history")}
                      onShowMissedSeats={() => navigate("/people?filter=MISSED_BY_LAST_LOGIN")}
                      onOpenLink={(target, seatsFilter) => {
                        if (target === "seats") {
                          // The brief's `link.seatsFilter` is a bare `string | null` on the wire:
                          // "DORMANT_SUSPENDED", "DORMANT_ENABLED", "AT_RISK_BEFORE_RENEWAL" or
                          // "NEVER_USED", each listing exactly the seats its action counts.
                          navigate(seatsFilter ? `/people?filter=${encodeURIComponent(seatsFilter)}` : "/people");
                        } else if (target === "ai") {
                          navigate("/people/ai");
                        } else if (target === "security" || target === "settings") {
                          navigate(`/${target}`);
                        }
                      }}
                    />
                  }
                />
                <Route
                  path="/people"
                  element={
                    <Seats
                      jobId={jobId}
                      sessionCurrency={state.session.currency}
                      scanStatus={scanPoll.data?.status ?? null}
                      agentEnabled={state.session.agentEnabled}
                      suspensionsEnabled={state.session.suspensionsEnabled}
                    />
                  }
                />
                <Route
                  path="/people/ai"
                  element={<AiSeats jobId={jobId} scanStatus={scanPoll.data?.status ?? null} />}
                />
                {/* The agent's emails, proposals and the scan history; `?tab=` picks one. History alone with the agent off. */}
                <Route
                  path="/activity"
                  element={<Activity session={state.session} scanStatus={scanPoll.data?.status ?? null} />}
                />
                <Route
                  path="/security"
                  element={
                    <Security
                      jobId={jobId}
                      scanStatus={scanPoll.data?.status ?? null}
                      securityReadsEnabled={state.session.securityReadsEnabled === true}
                      driveSharingEnabled={state.session.driveSharingEnabled === true}
                      tokenLogEnabled={state.session.tokenLogEnabled === true}
                      alertCenterEnabled={state.session.alertCenterEnabled === true}
                      mobileDevicesEnabled={state.session.mobileDevicesEnabled === true}
                      groupsAuditEnabled={state.session.groupsAuditEnabled === true}
                    />
                  }
                />
                <Route
                  path="/settings"
                  element={
                    <Settings
                      session={state.session}
                      jobId={jobId}
                      scanStatus={scanPoll.data?.status ?? null}
                      // The session is fetched once, at sign-in. A saved plan replaces it here so
                      // that Settings, remounted on the next visit, never seeds its form from the
                      // old plan.
                      onSessionChange={(session) => setState({ kind: "authenticated", session })}
                      onRepriced={() => setScanRefresh((n) => n + 1)}
                      onDisconnected={({ revokedAtGoogle }) => {
                        // Dropping the job stops the poller: there is no tenant left for it to ask about.
                        setJobId(null);
                        setState({
                          kind: "disconnected",
                          primaryDomain: state.session.primaryDomain,
                          revokedAtGoogle,
                        });
                      }}
                    />
                  }
                />
                <Route path="/p/:id" element={<ProposalRedirect />} />
                <Route path="*" element={<Navigate to="/home" replace />} />
              </Routes>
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
