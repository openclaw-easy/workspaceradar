/**
 * Connect screen -- the first thing an admin sees, and the product's first impression.
 *
 * Zero-friction onboarding is a rule, not a preference (CLAUDE.md §8, rule 4): no email capture, no
 * card, no demo booking gets between landing and the OAuth flow. The action is a plain link to
 * `/oauth2/authorize`, not a click handler, so it works without JavaScript and middle-clicks
 * correctly -- MUI's Button renders it as a real <a> because it is given an `href`.
 *
 * Layout, since the 2026-11-11 redesign (the owner found the full-width indigo-to-violet hero too
 * bright): a top bar and a hero on the calm deep-indigo `brand.ink` surface, the promise and the one
 * action beside the radar picture (`RadarScope`); the three promises as a strip under it; what one
 * scan finds, then what the agent does with it on a tinted band; the objection answer beside the
 * permission list; the questions; a closing action on the ink surface again; and a footer with the
 * guides, the legal links and the directory badges. Headings are set in IBM Plex Serif, the face the
 * app sets its money in, so the page's statements and the product's figures speak in one voice.
 *
 * **No figure appears on this screen, not even an illustrative one.** A plausible-looking sample
 * saving in a hero is the standard landing-page move, and it is exactly what this product exists
 * not to do: its credibility rests on never showing a number it cannot evidence (Rule 9), and
 * nothing has been scanned yet.
 *
 * The objection answer concedes the true part first ("Partly") before giving the concrete reason
 * the console's answer misleads. It is a genuine heading and paragraphs, not an accordion --
 * hiding the answer behind a disclosure would be the opposite of answering it.
 *
 * The "view and manage" paragraph exists because the consent screen would otherwise contradict
 * this one. `apps.licensing` is the ONLY licensing scope Google offers and is documented as
 * read/write, so Google's own screen asks to "view and manage" licences one click after this page
 * says "we only read". Stating that up front, with the reason and the evidence (the build fails on
 * any mutating Google call -- see `ArchitectureTest`), turns a trust-breaking surprise at the
 * moment of consent into a point in our favour.
 *
 * **A failed connect comes back here.** The OAuth callback never shows a bare error page: it
 * redirects to `/?connect_error=<reason>` and this screen says what happened, in words, above the
 * one action that fixes it. The parameter is read once and removed from the address bar, so a
 * reload does not repeat an old failure.
 *
 * KEEP IN SYNC WITH index.html: its #root holds a static copy of this screen's text for crawlers
 * that do not run JavaScript. `src/landing.test.tsx` fails if any heading, paragraph or list item
 * differs, in either direction.
 */
import { PRODUCT_NAME } from "../lib/copy";
import { DIRECTORY_BADGES, FAQ, FINDINGS, GUIDE_LINKS, MARKETPLACE_BADGE_NOTE, MARKETPLACE_LISTING, REVIEW_LISTINGS, SOURCE_CODE } from "../lib/landing";
import AlternateEmailRoundedIcon from "@mui/icons-material/AlternateEmailRounded";
import AutoAwesomeRoundedIcon from "@mui/icons-material/AutoAwesomeRounded";
import CheckCircleRoundedIcon from "@mui/icons-material/CheckCircleRounded";
import EventRepeatRoundedIcon from "@mui/icons-material/EventRepeatRounded";
import EventSeatRoundedIcon from "@mui/icons-material/EventSeatRounded";
import FiberNewRoundedIcon from "@mui/icons-material/FiberNewRounded";
import GppMaybeRoundedIcon from "@mui/icons-material/GppMaybeRounded";
import HourglassBottomRoundedIcon from "@mui/icons-material/HourglassBottomRounded";
import InsightsRoundedIcon from "@mui/icons-material/InsightsRounded";
import LayersRoundedIcon from "@mui/icons-material/LayersRounded";
import MarkEmailReadRoundedIcon from "@mui/icons-material/MarkEmailReadRounded";
import PersonOffRoundedIcon from "@mui/icons-material/PersonOffRounded";
import RuleRoundedIcon from "@mui/icons-material/RuleRounded";
import SavingsRoundedIcon from "@mui/icons-material/SavingsRounded";
import SellRoundedIcon from "@mui/icons-material/SellRounded";
import ShieldRoundedIcon from "@mui/icons-material/ShieldRounded";
import StorefrontRoundedIcon from "@mui/icons-material/StorefrontRounded";
import GitHubIcon from "@mui/icons-material/GitHub";
import TaskAltRoundedIcon from "@mui/icons-material/TaskAltRounded";
import UndoRoundedIcon from "@mui/icons-material/UndoRounded";
import Logo from "./Logo";
import RadarScope from "./RadarScope";
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  Container,
  Grid,
  Link,
  List,
  ListItem,
  ListItemIcon,
  ListItemText,
  Stack,
  SvgIcon,
  Typography,
} from "@mui/material";
import { alpha, type SxProps, type Theme } from "@mui/material/styles";
import { useState, type ReactNode } from "react";
import LegalLinks from "./LegalLinks";
import ConsentBanner from "./ConsentBanner";
import { analyticsAllowedHere, connectSourceQuery } from "../lib/analytics";

const SERIF = '"IBM Plex Serif", Georgia, serif';
const WHITE = "#FFFFFF";

const HIGHLIGHTS: Array<{ icon: ReactNode; text: string }> = [
  { icon: <InsightsRoundedIcon />, text: "Idle seats judged by real Workspace activity, not last sign-in" },
  { icon: <SellRoundedIcon />, text: "Every saving priced by the licence it actually holds, and honest about your plan" },
  { icon: <ShieldRoundedIcon />, text: "The app changes nothing in your Workspace without your explicit approval of that specific change, and every change it makes is logged with Google's response. Until you approve something, it only reads." },
];

/**
 * An icon per finding, by title. The first six are what one scan finds; the last three are what the
 * agent does with it, and get a section of their own (FINDINGS keeps the order).
 */
const FINDING_ICONS: Record<string, ReactNode> = {
  "Idle seats": <PersonOffRoundedIcon />,
  "Licences never used": <FiberNewRoundedIcon />,
  "Seats going quiet": <HourglassBottomRoundedIcon />,
  "Paid but unassigned licences": <EventSeatRoundedIcon />,
  "A plan bigger than you need": <LayersRoundedIcon />,
  "Shared mailboxes on paid seats": <AlternateEmailRoundedIcon />,
  "Unused Gemini add-ons": <AutoAwesomeRoundedIcon />,
  "Security gaps": <GppMaybeRoundedIcon />,
  "A weekly briefing": <MarkEmailReadRoundedIcon />,
  "Changes you approve": <TaskAltRoundedIcon />,
  "Undo for 14 days": <UndoRoundedIcon />,
  "A renewal countdown": <EventRepeatRoundedIcon />,
  "Rules it remembers": <RuleRoundedIcon />,
  "What you've already saved": <SavingsRoundedIcon />,
};
/** The first eight are what one scan finds; the rest are what the agent does with them (paid). */
const SCAN_FINDS = FINDINGS.slice(0, 8);
const AGENT_DOES = FINDINGS.slice(8);

const SCOPES = [
  "See your users, which org unit they sit in, when they last signed in, and who is an administrator",
  "See per-account usage counts for Gmail (mail apps such as Outlook (IMAP/POP) included), Drive and Chat, each account's security facts (2-step verification, admin roles, third-party apps, password strength, less secure access), and your domain's total storage",
  "See which licence each user holds",
  // The audit logs: when people used Gemini (never what they asked it), and who turned on
  // forwarding outside the domain (only the destination's domain is kept), and Vault (yes or no).
  "See whether Gemini add-ons are used, whether any account forwards mail outside your domain, and whether anyone used Google Vault",
];

/** The top bar's in-page links. */
const SECTIONS = [
  { href: "#findings", label: "What it finds" },
  { href: "#permissions", label: "Permissions" },
  { href: "#faq", label: "Questions" },
] as const;

/** What each `connect_error` reason from the OAuth callback means to the admin. Nothing was connected in any of them. */
const CONNECT_ERRORS: Record<string, { severity: "info" | "warning"; text: string }> = {
  cancelled: {
    severity: "info",
    text: "Nothing was connected: the Google sign-in was cancelled. You can connect whenever you're ready.",
  },
  invalid_state: {
    severity: "warning",
    text: "That sign-in had expired or was already used, so nothing was connected. Please connect again.",
  },
  partial_scopes: {
    severity: "warning",
    text:
      "Google gave us only some of the access we asked for, so nothing was connected. Connect again and keep " +
      "the boxes on Google's screen ticked. Each permission is listed below with what it is for.",
  },
  not_workspace: {
    severity: "warning",
    text:
      "That was a personal Google account, which has no Workspace licences to check. Sign in with an " +
      "administrator account of your Google Workspace domain.",
  },
  not_super_admin: {
    severity: "warning",
    text:
      "Only a Google Workspace super administrator can connect this app, and that account isn't one. Ask a " +
      "super administrator to connect, or sign in as one.",
  },
  failed: {
    severity: "warning",
    text: "We couldn't finish connecting to Google, and nothing was saved. Please try again in a moment.",
  },
};

/** Reads the callback's `connect_error` once and removes it from the address bar. */
function takeConnectError(): string | null {
  const params = new URLSearchParams(window.location.search);
  const reason = params.get("connect_error");
  if (reason === null) return null;
  params.delete("connect_error");
  const query = params.toString();
  window.history.replaceState(null, "", `${window.location.pathname}${query ? `?${query}` : ""}${window.location.hash}`);
  return reason;
}

/** A section heading, in the serif the app sets its figures in. */
const SECTION_HEADING_SX: SxProps<Theme> = {
  fontFamily: SERIF,
  fontWeight: 500,
  fontSize: { xs: "1.75rem", md: "2.125rem" },
  lineHeight: 1.2,
  letterSpacing: "-0.01em",
};

/** The icon in its tinted square, beside a finding or a promise. */
function IconTile({ children, onInk = false }: { children: ReactNode; onInk?: boolean }) {
  return (
    <Box
      sx={{
        width: 40,
        height: 40,
        flexShrink: 0,
        borderRadius: "10px",
        display: "grid",
        placeItems: "center",
        color: onInk ? WHITE : "primary.main",
        bgcolor: onInk ? alpha(WHITE, 0.1) : "brand.soft",
        "& svg": { fontSize: 22 },
      }}
    >
      {children}
    </Box>
  );
}

/**
 * The one action, on the ink surface: a plain link to the OAuth route (crawlers and no-JS visitors
 * follow the href as it is); a click adds where the visit came from, for the funnel count
 * (lib/analytics connectSourceQuery). [compact] is the top bar's smaller, outlined version.
 */
function ConnectButton({ compact = false }: { compact?: boolean }) {
  return (
    <Button
      className={compact ? undefined : "connect__action"}
      href="/oauth2/authorize"
      onClick={(event) => {
        event.currentTarget.setAttribute("href", `/oauth2/authorize?${connectSourceQuery()}`);
      }}
      size={compact ? "medium" : "large"}
      variant={compact ? "outlined" : "contained"}
      sx={
        compact
          ? { color: WHITE, borderColor: alpha(WHITE, 0.35), "&:hover": { borderColor: WHITE, bgcolor: alpha(WHITE, 0.08) } }
          : {
              bgcolor: WHITE,
              color: "primary.dark",
              boxShadow: "0 10px 30px -12px rgba(0,0,0,0.6)",
              "&:hover": { bgcolor: alpha(WHITE, 0.9) },
            }
      }
    >
      Connect Google Workspace
    </Button>
  );
}

type Props = {
  /**
   * Whether this page may offer Google Analytics. App passes false when Connect follows a
   * signed-in screen without a reload (sign-out, an expired session), so GA never loads into a
   * document that held the app.
   */
  analytics?: boolean;
};

function Connect({ analytics = true }: Props): ReactNode {
  const [connectError] = useState(takeConnectError);
  const [consentReopen, setConsentReopen] = useState(0);
  // An unrecognised reason still means the connect failed: say so rather than nothing.
  const errorNotice = connectError === null ? null : (CONNECT_ERRORS[connectError] ?? CONNECT_ERRORS.failed);

  return (
    <Box component="main">
      {/* Top bar and hero, on the ink surface. */}
      <Box
        sx={{
          background: (t) => t.palette.brand.ink,
          color: WHITE,
          pb: { xs: 7, md: 11 },
          borderBottom: (t) => `1px solid ${t.palette.brand.inkLine}`,
        }}
      >
        <Container maxWidth="lg">
          <Stack direction="row" sx={{ alignItems: "center", justifyContent: "space-between", py: { xs: 2.5, md: 3 }, mb: { xs: 4, md: 7 } }}>
            <Stack direction="row" spacing={1.25} sx={{ alignItems: "center" }}>
              <Logo size={32} onColour />
              <Box component="span" sx={{ fontWeight: 600, fontSize: "1.0625rem", letterSpacing: "-0.01em" }}>
                {PRODUCT_NAME}
              </Box>
            </Stack>
            <Stack direction="row" spacing={3} sx={{ alignItems: "center" }}>
              <Stack direction="row" spacing={3} sx={{ alignItems: "center", display: { xs: "none", md: "flex" } }}>
                <Box component="nav" aria-label="On this page" sx={{ display: "flex", gap: 3 }}>
                  {SECTIONS.map(({ href, label }) => (
                    <Link key={href} href={href} underline="hover" variant="body2" sx={{ color: alpha(WHITE, 0.8), fontWeight: 500, "&:hover": { color: WHITE } }}>
                      {label}
                    </Link>
                  ))}
                </Box>
                <ConnectButton compact />
              </Stack>
              {/* The source code, in the corner on every screen size (phones hide the links beside it). */}
              <Link
                className="github-badge"
                href={SOURCE_CODE.href}
                target="_blank"
                rel="noopener"
                title={SOURCE_CODE.title}
                underline="none"
                variant="body2"
                sx={{
                  display: "inline-flex",
                  alignItems: "center",
                  gap: 0.75,
                  px: 1.5,
                  py: 0.75,
                  borderRadius: "999px",
                  border: `1px solid ${alpha(WHITE, 0.25)}`,
                  bgcolor: alpha(WHITE, 0.06),
                  color: alpha(WHITE, 0.9),
                  fontWeight: 500,
                  "&:hover": { color: WHITE, bgcolor: alpha(WHITE, 0.12), borderColor: alpha(WHITE, 0.4) },
                }}
              >
                <GitHubIcon sx={{ fontSize: 18 }} />
                {SOURCE_CODE.label}
              </Link>
            </Stack>
          </Stack>

          {/* Standard, not filled: the filled warning put white text on the theme's amber, about
              3.2:1 against WCAG AA's 4.5:1. The standard alert's dark text on its own pale
              ground reads on the ink behind it, and the amber stays the warning colour
              for every other use of it. */}
          {errorNotice && (
            <Alert severity={errorNotice.severity} variant="standard" role="alert" sx={{ mb: { xs: 4, md: 5 }, maxWidth: 760 }}>
              {errorNotice.text}
            </Alert>
          )}

          <Grid container spacing={{ xs: 6, md: 8 }} sx={{ alignItems: "center" }}>
            <Grid size={{ xs: 12, md: 7 }}>
              <Typography
                variant="h1"
                component="h1"
                sx={{ fontFamily: SERIF, fontWeight: 500, letterSpacing: "-0.015em", lineHeight: 1.08, mb: 3, maxWidth: "15em" }}
              >
                An AI agent that watches your Google Workspace for wasted licences and security gaps
              </Typography>
              <Typography variant="subtitle1" component="p" sx={{ color: alpha(WHITE, 0.78), maxWidth: "36em", mb: 4.5 }}>
                WorkspaceRadar is an AI agent that finds the Google Workspace (formerly G Suite) licences
                nobody uses and prices each one in euros: idle seats judged by real activity, licences on no
                one, a plan bigger than you need, shared mailboxes on paid seats. It also flags security gaps,
                such as admins without 2-step verification, a lone super admin and mail forwarded outside your
                domain. Free: one full scan every 30 days, usually in under a minute. On the paid plan it rescans
                every week, briefs you by email and proposes what to do. It changes nothing without your approval of that specific change, and every change is logged.
              </Typography>
              <Stack direction={{ xs: "column", sm: "row" }} spacing={{ xs: 2, sm: 3 }} sx={{ alignItems: { xs: "flex-start", sm: "center" } }}>
                <ConnectButton />
                <Stack className="marketplace-listing" direction="row" spacing={1} sx={{ alignItems: "center", color: alpha(WHITE, 0.8) }}>
                  <StorefrontRoundedIcon sx={{ fontSize: 18 }} />
                  <Link href={MARKETPLACE_LISTING.href} target="_blank" rel="noopener" variant="body2" underline="always" sx={{ color: "inherit", textDecorationColor: alpha(WHITE, 0.35), "&:hover": { color: WHITE } }}>
                    {MARKETPLACE_LISTING.label}
                  </Link>
                </Stack>
              </Stack>
            </Grid>

            <Grid size={{ xs: 12, md: 5 }}>
              <RadarScope />
            </Grid>
          </Grid>
        </Container>
      </Box>

      {/* The three promises. */}
      <Container maxWidth="lg">
        <Box
          component="ul"
          sx={{
            listStyle: "none",
            m: 0,
            p: 0,
            py: { xs: 4, md: 5 },
            display: "grid",
            gridTemplateColumns: { xs: "1fr", md: "1fr 1fr 1.4fr" },
            gap: { xs: 3, md: 5 },
            borderBottom: 1,
            borderColor: "divider",
          }}
        >
          {HIGHLIGHTS.map(({ icon, text }) => (
            <Box component="li" key={text} sx={{ display: "flex", gap: 2, alignItems: "flex-start" }}>
              <IconTile>{icon}</IconTile>
              <Typography component="span" variant="body2" sx={{ color: "text.primary", fontWeight: 500, pt: 0.25 }}>
                {text}
              </Typography>
            </Box>
          ))}
        </Box>
      </Container>

      {/* What one scan finds */}
      <Container maxWidth="lg" component="section" id="findings" aria-labelledby="findings-heading" sx={{ py: { xs: 7, md: 11 }, scrollMarginTop: 16 }}>
        <Grid container spacing={{ xs: 4, md: 8 }}>
          <Grid size={{ xs: 12, md: 4 }}>
            <Typography id="findings-heading" variant="h2" component="h2" sx={{ ...SECTION_HEADING_SX, mb: 2 }}>
              What it finds
            </Typography>
            <Typography variant="body1" component="p" sx={{ color: "text.secondary" }}>
              One scan checks your whole domain. Every figure says when you can actually save it: this month on a
              Flexible plan, at renewal on an annual one.
            </Typography>
          </Grid>
          <Grid size={{ xs: 12, md: 8 }}>
            <Box sx={{ display: "grid", gridTemplateColumns: { xs: "1fr", sm: "1fr 1fr" }, columnGap: 5 }}>
              {SCAN_FINDS.map((f) => (
                <Box key={f.title} sx={{ display: "flex", gap: 2, py: 3, borderTop: 1, borderColor: "divider" }}>
                  <IconTile>{FINDING_ICONS[f.title]}</IconTile>
                  <Box>
                    <Typography variant="h3" component="h3" sx={{ mb: 0.5 }}>
                      {f.title}
                    </Typography>
                    <Typography variant="body2" component="p" sx={{ color: "text.secondary" }}>
                      {f.text}
                    </Typography>
                  </Box>
                </Box>
              ))}
            </Box>
          </Grid>
        </Grid>
      </Container>

      {/* What the agent does with it, on a tinted band. */}
      <Box component="section" aria-labelledby="agent-heading" sx={{ bgcolor: "brand.soft", borderBlock: 1, borderColor: "divider" }}>
        <Container maxWidth="lg" sx={{ py: { xs: 7, md: 10 } }}>
          <Typography id="agent-heading" variant="h2" component="h2" sx={{ ...SECTION_HEADING_SX, mb: 1.5 }}>
            What the agent does with it
          </Typography>
          <Typography variant="body1" component="p" sx={{ color: "text.secondary", maxWidth: "40em", mb: { xs: 4, md: 5 } }}>
            With WorkspaceRadar Paid, the agent rescans every week, tells you what changed, and acts only on the proposals you approve.
          </Typography>
          <Grid container spacing={{ xs: 2, md: 3 }}>
            {AGENT_DOES.map((f) => (
              <Grid key={f.title} size={{ xs: 12, md: 4 }}>
                <Card sx={{ height: "100%" }}>
                  <CardContent sx={{ p: { xs: 3, md: 3.5 } }}>
                    <IconTile>{FINDING_ICONS[f.title]}</IconTile>
                    <Typography variant="h3" component="h3" sx={{ mt: 2.5, mb: 0.75 }}>
                      {f.title}
                    </Typography>
                    <Typography variant="body2" component="p" sx={{ color: "text.secondary" }}>
                      {f.text}
                    </Typography>
                  </CardContent>
                </Card>
              </Grid>
            ))}
          </Grid>
        </Container>
      </Box>

      {/* The objection, and what we ask for */}
      <Container maxWidth="lg" component="section" id="permissions" aria-label="The Admin console, and the permissions we ask for" sx={{ py: { xs: 7, md: 11 }, scrollMarginTop: 16 }}>
        <Grid container spacing={{ xs: 5, md: 8 }}>
          <Grid size={{ xs: 12, md: 5 }}>
            <Typography variant="h2" component="h2" sx={{ ...SECTION_HEADING_SX, mb: 2.5 }}>
              Can't I just use the Admin console?
            </Typography>
            <Typography variant="body1" component="p" sx={{ mb: 2, color: "text.secondary" }}>
              Partly. The console shows last sign-in and will export a user list. What it won't tell you
              is whether someone has actually <em>used</em> Gmail or Drive since that sign-in — a mailbox
              left open on a phone keeps a login fresh for months — or what each idle seat costs, because
              the user list carries no price.
            </Typography>
            <Typography variant="body1" component="p" sx={{ color: "text.primary", fontWeight: 500, pl: 2, borderLeft: 3, borderColor: "primary.main" }}>
              WorkspaceRadar joins the two: real activity from Google's Reports API, against the licence
              each seat actually holds and what it costs.
            </Typography>
          </Grid>

          <Grid size={{ xs: 12, md: 7 }}>
            <Card>
              <CardContent sx={{ p: { xs: 3, md: 4 } }}>
                <Typography variant="h2" component="h2" sx={{ ...SECTION_HEADING_SX, fontSize: { xs: "1.5rem", md: "1.625rem" }, mb: 1.5 }}>
                  What we ask for
                </Typography>
                <List disablePadding sx={{ mb: 2 }}>
                  {SCOPES.map((scope) => (
                    <ListItem key={scope} disableGutters sx={{ py: 0.75, alignItems: "flex-start" }}>
                      <ListItemIcon sx={{ minWidth: 34, mt: 0.5, color: "success.main" }}>
                        <CheckCircleRoundedIcon fontSize="small" />
                      </ListItemIcon>
                      <ListItemText primary={scope} />
                    </ListItem>
                  ))}
                </List>
                {/* role="note", not MUI's default role="alert": this is static guidance, and an alert role
                    makes screen readers announce it aloud the moment the page loads. */}
                <Alert severity="info" variant="outlined" role="note" sx={{ mb: 2 }}>
                  <Typography variant="body2" component="p">
                    One of these will look broader on Google's own screen. Google offers no read-only
                    permission for licences, so it will ask you to let us view <em>and manage</em> them. The
                    app changes a licence only when you approve that specific change, and its build fails if
                    any other code makes a changing request to Google.
                  </Typography>
                </Alert>
                <Typography variant="body2" component="p" sx={{ color: "text.secondary" }}>
                  We never ask for the contents of Gmail, Drive or Calendar. We read, and we never change anything without your approval of
                  that specific change.
                </Typography>
                <Typography variant="body2" component="p" sx={{ color: "text.secondary", mt: 2 }}>
                  WorkspaceRadar looks at licences, not at people: it reads whether an account shows activity, never what anyone wrote, read or did.
                </Typography>
              </CardContent>
            </Card>
          </Grid>
        </Grid>
      </Container>

      {/* Plain answers, also FAQPage structured data in index.html (GEO). */}
      <Container maxWidth="lg" component="section" id="faq" aria-labelledby="faq-heading" sx={{ pb: { xs: 7, md: 11 }, scrollMarginTop: 16 }}>
        <Grid container spacing={{ xs: 3, md: 8 }}>
          <Grid size={{ xs: 12, md: 4 }}>
            <Typography id="faq-heading" variant="h2" component="h2" sx={{ ...SECTION_HEADING_SX, position: { md: "sticky" }, top: { md: 24 } }}>
              Questions
            </Typography>
          </Grid>
          <Grid size={{ xs: 12, md: 8 }}>
            {FAQ.map(({ q, a }, i) => (
              <Box key={q} sx={{ py: 3, borderTop: 1, borderBottom: i === FAQ.length - 1 ? 1 : 0, borderColor: "divider" }}>
                <Typography variant="h3" component="h3" sx={{ mb: 1 }}>
                  {q}
                </Typography>
                <Typography variant="body1" component="p" sx={{ color: "text.secondary", maxWidth: "42em" }}>
                  {a}
                </Typography>
              </Box>
            ))}
          </Grid>
        </Grid>
      </Container>

      {/* The closing action, on the ink surface again. */}
      <Container maxWidth="lg" component="section" aria-labelledby="closing-heading" sx={{ pb: { xs: 7, md: 10 } }}>
        <Box
          sx={{
            background: (t) => t.palette.brand.ink,
            color: WHITE,
            borderRadius: "20px",
            px: { xs: 3, md: 7 },
            py: { xs: 5, md: 7 },
            display: "flex",
            flexDirection: { xs: "column", md: "row" },
            alignItems: { xs: "flex-start", md: "center" },
            justifyContent: "space-between",
            gap: 4,
          }}
        >
          <Box sx={{ maxWidth: "34em" }}>
            <Typography id="closing-heading" variant="h2" component="h2" sx={{ ...SECTION_HEADING_SX, mb: 1.5 }}>
              See what your Google Workspace is wasting
            </Typography>
            <Typography variant="body1" component="p" sx={{ color: alpha(WHITE, 0.78) }}>
              Free for one full scan every 30 days, with no card needed. Nothing in your Workspace changes without your approval.
            </Typography>
          </Box>
          <ConnectButton />
        </Box>
      </Container>

      {/* Footer: the guides, the legal links, the directory badges. */}
      <Box component="footer" sx={{ borderTop: 1, borderColor: "divider" }}>
        <Container maxWidth="lg" sx={{ pt: { xs: 5, md: 7 } }}>
          <Grid container spacing={{ xs: 4, md: 8 }}>
            <Grid size={{ xs: 12, md: 4 }}>
              <Stack direction="row" spacing={1.25} sx={{ alignItems: "center", mb: 2.5 }}>
                <Logo size={28} />
                <Box component="span" sx={{ fontWeight: 600, letterSpacing: "-0.01em" }}>
                  {PRODUCT_NAME}
                </Box>
              </Stack>
              {/* Our own badges (src/lib/landing.ts REVIEW_LISTINGS): the platform's mark and name, the full label as the link's name. */}
              <Box className="review-listings" sx={{ display: "flex", flexWrap: "wrap", gap: 1, mb: 2.5 }}>
                {REVIEW_LISTINGS.map(({ href, label, name, icon }) => (
                  <Link
                    key={href}
                    href={href}
                    target="_blank"
                    rel="noopener"
                    aria-label={label}
                    title={label}
                    underline="none"
                    variant="body2"
                    sx={{
                      display: "inline-flex",
                      alignItems: "center",
                      gap: 0.75,
                      px: 1.25,
                      py: 0.5,
                      borderRadius: "999px",
                      border: 1,
                      borderColor: "divider",
                      color: "text.secondary",
                      fontSize: "0.8125rem",
                      fontWeight: 500,
                      "&:hover": { color: "text.primary", borderColor: "text.secondary" },
                    }}
                  >
                    <SvgIcon aria-hidden sx={{ fontSize: 16 }}>
                      <path d={icon} />
                    </SvgIcon>
                    {name}
                  </Link>
                ))}
              </Box>
              {/* Gap 1.5 (12px) keeps Google's required clear space, a quarter of the 44px badge height. */}
              <Box className="directory-badges" sx={{ display: "flex", flexWrap: "wrap", gap: 1.5 }}>
                {DIRECTORY_BADGES.map(({ href, src, alt, width, height, dimmed }) => (
                  <a key={href} href={href} target="_blank" rel="noopener">
                    <img src={src} alt={alt} width={width} height={height} loading="lazy" style={{ display: "block", maxWidth: "100%", height: "auto", opacity: dimmed ? 0.75 : 1 }} />
                  </a>
                ))}
              </Box>
              <Box className="badge-note" sx={{ mt: 1.5, fontSize: "0.75rem", color: "text.secondary", maxWidth: 320 }}>
                {MARKETPLACE_BADGE_NOTE}
              </Box>
            </Grid>
            <Grid size={{ xs: 12, md: 8 }}>
              <Box sx={{ fontWeight: 600, fontSize: "0.875rem", mb: 1.5 }}>Guides</Box>
              <Box
                component="nav"
                aria-label="Guides"
                sx={{ display: "grid", gridTemplateColumns: { xs: "1fr", sm: "1fr 1fr" }, columnGap: 4, rowGap: 1.25 }}
              >
                {GUIDE_LINKS.map(({ href, label }) => (
                  <Link key={href} href={href} variant="body2" underline="hover" color="text.secondary">
                    {label}
                  </Link>
                ))}
              </Box>
            </Grid>
          </Grid>
          <Box sx={{ mt: { xs: 4, md: 6 }, borderTop: 1, borderColor: "divider" }}>
            <LegalLinks />
            {analytics && analyticsAllowedHere() && (
              <Link component="button" type="button" variant="body2" color="text.secondary" underline="hover" onClick={() => setConsentReopen((n) => n + 1)} sx={{ mb: 3 }}>
                Cookie settings
              </Link>
            )}
          </Box>
        </Container>
      </Box>
      {analytics && <ConsentBanner reopen={consentReopen} />}
    </Box>
  );
}

export default Connect;
