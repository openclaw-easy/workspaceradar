/**
 * Mail forwarded outside the domain (docs/FEATURES.md, feature 14), from the login audit log. A
 * finding, not an accusation: Google logs forwarding being turned ON, not off, so this says who set
 * it up and when, never that mail "is" leaving. Only the destination's domain is shown -- the outside
 * address is all we never kept. "Couldn't check" is said as such, never as "nobody".
 */
import ForwardToInboxOutlinedIcon from "@mui/icons-material/ForwardToInboxOutlined";
import { Alert, Box, Card, Chip, List, ListItem, ListItemText, Stack, Typography } from "@mui/material";
import { alpha } from "@mui/material/styles";
import type { ForwardingViewDto } from "../api/types";
import { formatLongDate, formatShortDate } from "../format/date";

export default function ForwardingSection({ forwarding }: { forwarding: ForwardingViewDto }) {
  if (forwarding.state === "PENDING" || forwarding.state === "NOT_RECORDED") return null;
  const found = forwarding.state === "READY" && forwarding.events.length > 0;
  const since = forwarding.windowStart ? formatLongDate(forwarding.windowStart.slice(0, 10)) : null;

  return (
    <Card
      variant="outlined"
      component="section"
      id="forwarding"
      aria-labelledby="forwarding-heading"
      sx={(t) => ({
        p: { xs: 2, md: 2.5 },
        mb: 3,
        borderLeft: `4px solid ${found ? t.palette.error.main : forwarding.state === "READY" ? t.palette.success.main : t.palette.divider}`,
      })}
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
            color: found ? t.palette.error.main : t.palette.text.secondary,
            backgroundColor: found ? alpha(t.palette.error.main, 0.1) : t.palette.action.hover,
          })}
        >
          <ForwardToInboxOutlinedIcon />
        </Box>
        <Box sx={{ minWidth: 0, flexGrow: 1 }}>
          <Typography id="forwarding-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
            Mail forwarded outside your domain
          </Typography>
          {forwarding.state === "UNAVAILABLE" ? (
            <Alert severity="warning" variant="outlined" sx={{ mt: 1 }}>
              We couldn't read Google's sign-in audit log on this scan, so we can't say whether anyone forwards mail
              outside your domain. If you declined the audit-log permission, reconnecting and allowing it will turn
              this check on.
            </Alert>
          ) : found ? (
            <>
              <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
                {forwarding.events.length === 1 ? "This person" : "These people"} turned on automatic forwarding of their
                mail to an address outside your domain{since ? ` since ${since}` : ""}. Check that it is still wanted: forwarded
                mail leaves your control. Google records forwarding being turned on, not off.
              </Typography>
              <List dense aria-label="Forwarding turned on" sx={{ mt: 0.5 }}>
                {forwarding.events.map((e) => (
                  <ListItem key={`${e.primaryEmail}-${e.destinationDomain}`} disableGutters>
                    <ListItemText
                      primary={e.primaryEmail}
                      secondary={`Turned on ${formatShortDate(e.turnedOnAt.slice(0, 10))}`}
                      slotProps={{ primary: { sx: { overflowWrap: "anywhere", fontWeight: 500 } } }}
                    />
                    <Chip size="small" variant="outlined" color="error" label={`to ${e.destinationDomain}`} sx={{ ml: 1 }} />
                  </ListItem>
                ))}
              </List>
            </>
          ) : (
            <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
              Nobody turned on forwarding to an outside address{since ? ` since ${since}` : " in the last six months"}.
            </Typography>
          )}
        </Box>
      </Stack>
    </Card>
  );
}
