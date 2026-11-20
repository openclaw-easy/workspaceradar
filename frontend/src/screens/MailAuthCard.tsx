/**
 * Spec 2026-11-20 §3.3: the primary domain's public MX, SPF, DMARC and DKIM, all four, gaps or not. A gap is marked as a
 * gap; a lookup with no definite answer says it could not be looked up, never "missing" and never fine. The records are
 * set where the domain's DNS is hosted, so this card offers no button: Radar reads them and changes nothing.
 */
import { Alert, Box, Card, Chip, Typography } from "@mui/material";
import type { MailDnsDto } from "../api/types";
import {
  MAIL_AUTH_GAP,
  MAIL_AUTH_HEADING,
  MAIL_AUTH_NOT_RECORDED,
  MAIL_AUTH_OMITTED,
  MAIL_AUTH_PENDING,
  MAIL_AUTH_UNKNOWN,
  mailAuthFooter,
  mailAuthUnavailable,
  mailLines,
} from "../lib/hygieneCopy";

export default function MailAuthCard({ mailDns }: { mailDns: MailDnsDto }) {
  return (
    <Card id="mail-authentication" variant="outlined" component="section" aria-labelledby="mail-auth-heading" sx={{ p: { xs: 2, md: 2.5 }, mb: 3 }}>
      <Typography id="mail-auth-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
        {MAIL_AUTH_HEADING}
      </Typography>
      {mailDns.domain && (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5, overflowWrap: "anywhere" }}>
          {mailDns.domain}
        </Typography>
      )}
      <Body mailDns={mailDns} />
    </Card>
  );
}

function Body({ mailDns }: { mailDns: MailDnsDto }) {
  switch (mailDns.state) {
    case "PENDING":
      return (
        <Typography component="p" variant="body2">
          {MAIL_AUTH_PENDING}
        </Typography>
      );
    case "NOT_RECORDED":
      return (
        <Alert severity="info" variant="outlined">
          {MAIL_AUTH_NOT_RECORDED}
        </Alert>
      );
    case "UNAVAILABLE":
      return (
        <Alert severity="warning" variant="outlined">
          {mailAuthUnavailable(mailDns.domain)}
        </Alert>
      );
    case "READY":
      break;
  }
  return (
    <>
      <Box component="ul" aria-label={MAIL_AUTH_HEADING} sx={{ m: 0, p: 0, listStyle: "none", display: "grid", gap: 1 }}>
        {mailLines(mailDns).map((line) => (
          <Box component="li" key={line.key} data-mark={line.mark ?? "none"}>
            <Typography component="span" variant="body2">
              {line.text}
            </Typography>
            {line.mark && (
              <Chip
                size="small"
                variant="outlined"
                color={line.mark === "gap" ? "warning" : "default"}
                label={line.mark === "gap" ? MAIL_AUTH_GAP : MAIL_AUTH_UNKNOWN}
                sx={{ ml: 1, verticalAlign: "baseline" }}
              />
            )}
            {line.records.map((r, i) => (
              <Box
                key={i}
                component="code"
                sx={{ display: "block", mt: 0.25, fontFamily: "monospace", fontSize: "0.75rem", color: "text.secondary", overflowWrap: "anywhere" }}
              >
                {r}
              </Box>
            ))}
          </Box>
        ))}
      </Box>
      {mailDns.omitted && (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1.5 }}>
          {MAIL_AUTH_OMITTED}
        </Typography>
      )}
      <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1.5 }}>
        {mailAuthFooter(mailDns.checkedAt)}
      </Typography>
    </>
  );
}
