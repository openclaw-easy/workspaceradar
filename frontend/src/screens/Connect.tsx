/**
 * Connect screen -- the first thing an admin sees, and the product's first impression.
 *
 * Zero-friction onboarding is a rule, not a preference (CLAUDE.md §8, rule 4): no email capture, no
 * card, no demo booking gets between landing and the OAuth flow. The action is a plain link to
 * `/oauth2/authorize`, not a click handler, so it works without JavaScript and middle-clicks
 * correctly -- MUI's Button renders it as a real <a> because it is given an `href`.
 *
 * Layout, since the 2026-09-25 MUI redesign: a gradient hero carrying the promise and the one
 * action, beside a card that states what makes the product different; then the objection answer
 * and the permission list as two cards. The hero is where the product has to look trustworthy in
 * seconds, so it gets the brand gradient; everything below it is deliberately quiet.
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
import { FAQ, FINDINGS, GUIDE_LINKS } from "../lib/landing";
import CheckCircleRoundedIcon from "@mui/icons-material/CheckCircleRounded";
import InsightsRoundedIcon from "@mui/icons-material/InsightsRounded";
import Logo from "./Logo";
import SellRoundedIcon from "@mui/icons-material/SellRounded";
import ShieldRoundedIcon from "@mui/icons-material/ShieldRounded";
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
  Typography,
} from "@mui/material";
import { useState, type ReactNode } from "react";
import LegalLinks from "./LegalLinks";
import ConsentBanner from "./ConsentBanner";
import { analyticsAllowedHere, connectSourceQuery } from "../lib/analytics";

const HIGHLIGHTS: Array<{ icon: ReactNode; text: string }> = [
  { icon: <InsightsRoundedIcon />, text: "Idle seats judged by real Workspace activity, not last sign-in" },
  { icon: <SellRoundedIcon />, text: "Every saving priced by the licence it actually holds, and honest about your plan" },
  { icon: <ShieldRoundedIcon />, text: "The app changes nothing in your Workspace without your explicit approval of that specific change, and every change it makes is logged with Google's response. Until you approve something, it only reads." },
];

/**
 * True once Google's data-access verification passes. Until then Google shows "Google hasn't
 * verified this app" after the Connect click; the note under the button says so first, because a
 * warning the admin was told about reads as a step, not a threat. Set to true, and the note goes.
 */
const GOOGLE_VERIFIED = false;

const SCOPES = [
  "See your users, which org unit they sit in, when they last signed in, and who is an administrator",
  "See per-account usage counts for Gmail, Drive and Chat, each account's security facts (2-step verification, admin roles, third-party apps, password strength, less secure access), and your domain's total storage",
  "See which licence each user holds",
  // The audit logs: when people used Gemini (never what they asked it), and who turned on
  // forwarding outside the domain (only the destination's domain is kept), and Vault (yes or no).
  "See whether Gemini add-ons are used, whether any account forwards mail outside your domain, and whether anyone used Google Vault",
];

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
      {/* Hero */}
      <Box
        sx={{
          background: (t) => t.palette.brand.gradient,
          color: "common.white",
          pt: { xs: 7, md: 10 },
          pb: { xs: 8, md: 12 },
          position: "relative",
          overflow: "hidden",
          // A soft light bloom so the gradient reads as depth rather than a flat fill.
          "&::after": {
            content: '""',
            position: "absolute",
            inset: "-40% -10% auto auto",
            width: 520,
            height: 520,
            borderRadius: "50%",
            background: "radial-gradient(closest-side, rgba(255,255,255,0.18), transparent)",
            pointerEvents: "none",
          },
        }}
      >
        <Container maxWidth="lg" sx={{ position: "relative", zIndex: 1 }}>
          <Stack direction="row" spacing={1} sx={{ alignItems: "center", mb: { xs: 5, md: 7 } }}>
            <Logo size={32} onColour />
            <Box component="span" sx={{ fontWeight: 600, letterSpacing: "-0.01em" }}>
              {PRODUCT_NAME}
            </Box>
          </Stack>

          {/* Standard, not filled: the filled warning put white text on the theme's amber, about
              3.2:1 against WCAG AA's 4.5:1. The standard alert's dark text on its own pale
              ground reads on the gradient behind it, and the amber stays the warning colour
              for every other use of it. */}
          {errorNotice && (
            <Alert severity={errorNotice.severity} variant="standard" role="alert" sx={{ mb: { xs: 4, md: 5 }, maxWidth: 760 }}>
              {errorNotice.text}
            </Alert>
          )}

          <Grid container spacing={{ xs: 5, md: 8 }} sx={{ alignItems: "center" }}>
            <Grid size={{ xs: 12, md: 7 }}>
              <Typography variant="h1" component="h1" sx={{ mb: 2.5 }}>
                Find the Google Workspace licences you pay for and nobody uses
              </Typography>
              <Typography variant="subtitle1" component="p" sx={{ opacity: 0.92, maxWidth: 560, mb: 4 }}>
                WorkspaceRadar is an app that finds the Google Workspace (formerly G Suite) licences
                nobody uses and prices each one in euros. Connect your domain and see what idle seats,
                unassigned licences and an oversized plan cost you, usually under a minute. WorkspaceRadar watches your domain, briefs you, and proposes what to do. It changes nothing without your approval of that specific change, and every change is logged.
              </Typography>
              <Button
                className="connect__action"
                href="/oauth2/authorize"
                // The href stays plain for crawlers and no-JS visitors; a click adds where the
                // visit came from, for the funnel count (lib/analytics connectSourceQuery).
                onClick={(event) => {
                  event.currentTarget.setAttribute("href", `/oauth2/authorize?${connectSourceQuery()}`);
                }}
                size="large"
                variant="contained"
                sx={{
                  bgcolor: "common.white",
                  color: "primary.dark",
                  boxShadow: "0 10px 30px -10px rgba(15,23,42,0.45)",
                  "&:hover": { bgcolor: "rgba(255,255,255,0.92)" },
                }}
              >
                Connect Google Workspace
              </Button>
              {!GOOGLE_VERIFIED && (
                <Typography
                  role="note"
                  aria-label="Before Google's screen"
                  variant="body2"
                  component="p"
                  sx={{ mt: 2, maxWidth: 520, color: "rgba(255,255,255,0.85)" }}
                >
                  Google's review of WorkspaceRadar is still in progress, so Google will first show a
                  "Google hasn't verified this app" screen. To continue, choose Advanced, then Go to
                  WorkspaceRadar. The app changes nothing without your explicit approval of that specific change; until you approve something, it only reads.
                </Typography>
              )}
            </Grid>

            <Grid size={{ xs: 12, md: 5 }}>
              <Card
                sx={{
                  bgcolor: "rgba(255,255,255,0.10)",
                  color: "common.white",
                  border: "1px solid rgba(255,255,255,0.22)",
                  backdropFilter: "blur(8px)",
                  boxShadow: "0 20px 50px -20px rgba(15,23,42,0.55)",
                }}
              >
                <CardContent sx={{ p: { xs: 3, md: 3.5 } }}>
                  <List disablePadding>
                    {HIGHLIGHTS.map(({ icon, text }) => (
                      <ListItem key={text} disableGutters sx={{ alignItems: "flex-start", py: 1.25 }}>
                        <ListItemIcon sx={{ color: "common.white", minWidth: 40, mt: 0.25 }}>{icon}</ListItemIcon>
                        <ListItemText primary={text} slotProps={{ primary: { sx: { fontWeight: 500 } } }} />
                      </ListItem>
                    ))}
                  </List>
                </CardContent>
              </Card>
            </Grid>
          </Grid>
        </Container>
      </Box>

      {/* What one scan finds */}
      <Container maxWidth="lg" sx={{ pt: { xs: 6, md: 9 } }}>
        <Typography variant="h2" component="h2" sx={{ mb: 1 }}>
          What it finds
        </Typography>
        <Typography variant="body1" component="p" sx={{ color: "text.secondary", mb: 3, maxWidth: 720 }}>
          One scan checks your whole domain. Every figure says when you can actually save it: this month on a
          Flexible plan, at renewal on an annual one.
        </Typography>
        <Grid container spacing={{ xs: 2, md: 2.5 }}>
          {FINDINGS.map((f) => (
            <Grid key={f.title} size={{ xs: 12, sm: 6, md: 4 }}>
              <Card sx={{ height: "100%" }}>
                <CardContent sx={{ p: { xs: 2.5, md: 3 } }}>
                  <Typography variant="h3" component="h3" sx={{ mb: 0.75 }}>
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

      {/* The objection, and what we ask for */}
      <Container maxWidth="lg" sx={{ py: { xs: 6, md: 9 } }}>
        <Grid container spacing={{ xs: 3, md: 4 }}>
          <Grid size={{ xs: 12, md: 6 }}>
            <Card sx={{ height: "100%" }}>
              <CardContent sx={{ p: { xs: 3, md: 4 } }}>
                <Typography variant="h2" component="h2" sx={{ mb: 2 }}>
                  Can't I just use the Admin console?
                </Typography>
                <Typography variant="body1" component="p" sx={{ mb: 2, color: "text.secondary" }}>
                  Partly. The console shows last sign-in and will export a user list. What it won't tell you
                  is whether someone has actually <em>used</em> Gmail or Drive since that sign-in — a mailbox
                  left open on a phone keeps a login fresh for months — or what each idle seat costs, because
                  the user list carries no price.
                </Typography>
                <Typography variant="body1" component="p" sx={{ color: "text.secondary" }}>
                  WorkspaceRadar joins the two: real activity from Google's Reports API, against the licence
                  each seat actually holds and what it costs.
                </Typography>
              </CardContent>
            </Card>
          </Grid>

          <Grid size={{ xs: 12, md: 6 }}>
            <Card sx={{ height: "100%" }}>
              <CardContent sx={{ p: { xs: 3, md: 4 } }}>
                <Typography variant="h2" component="h2" sx={{ mb: 1 }}>
                  What we ask for
                </Typography>
                <List disablePadding sx={{ mb: 2 }}>
                  {SCOPES.map((scope) => (
                    <ListItem key={scope} disableGutters sx={{ py: 0.75 }}>
                      <ListItemIcon sx={{ minWidth: 36, color: "success.main" }}>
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

        {/* Plain answers, also FAQPage structured data in index.html (GEO). */}
        <Box component="section" aria-labelledby="faq-heading" sx={{ mt: { xs: 6, md: 8 }, maxWidth: 860 }}>
          <Typography id="faq-heading" variant="h2" component="h2" sx={{ mb: 2 }}>
            Questions
          </Typography>
          {FAQ.map(({ q, a }) => (
            <Box key={q} sx={{ mb: 2.5 }}>
              <Typography variant="h3" component="h3" sx={{ mb: 0.5 }}>
                {q}
              </Typography>
              <Typography variant="body1" component="p" sx={{ color: "text.secondary" }}>
                {a}
              </Typography>
            </Box>
          ))}
        </Box>
        <Box component="nav" aria-label="Guides" sx={{ display: "flex", flexWrap: "wrap", gap: 2.5, mt: { xs: 4, md: 6 } }}>
          {GUIDE_LINKS.map(({ href, label }) => (
            <Link key={href} href={href} variant="body2" underline="hover">
              {label}
            </Link>
          ))}
        </Box>
        <LegalLinks />
        {analytics && analyticsAllowedHere() && (
          <Link component="button" type="button" variant="body2" color="text.secondary" underline="hover" onClick={() => setConsentReopen((n) => n + 1)} sx={{ mb: 3 }}>
            Cookie settings
          </Link>
        )}
      </Container>
      {analytics && <ConsentBanner reopen={consentReopen} />}
    </Box>
  );
}

export default Connect;
