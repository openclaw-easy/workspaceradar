/**
 * Spec 2026-11-20 §7: "Apps with access to your users' data", from Google's customer report: each app's name and how many
 * users gave it access, never who. Google listing none is said only for a present, empty list; a list Radar could not read
 * or count is "Could not read", never "no apps". Not a finding, not in email.
 */
import { Alert, Box, Paper, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, Typography } from "@mui/material";
import type { AuthorizedAppsDto } from "../api/types";
import {
  APPS_COLUMN_APP,
  APPS_COLUMN_USERS,
  APPS_HEADING,
  APPS_NONE,
  APPS_NOT_READ,
  APPS_NOT_RECORDED,
  APPS_PENDING,
  APPS_TRUNCATED,
  APPS_UNNAMED,
  appsFrom,
  formatUsers,
} from "../lib/hygieneCopy";

export default function AuthorizedAppsList({ apps }: { apps: AuthorizedAppsDto }) {
  return (
    <Box component="section" id="authorized-apps" aria-labelledby="authorized-apps-heading" sx={{ mb: 3 }}>
      <Typography id="authorized-apps-heading" variant="h3" component="h2" sx={{ mb: 1 }}>
        {APPS_HEADING}
      </Typography>
      <Body apps={apps} />
    </Box>
  );
}

function Body({ apps }: { apps: AuthorizedAppsDto }) {
  if (apps.state === "PENDING") {
    return (
      <Typography component="p" variant="body2">
        {APPS_PENDING}
      </Typography>
    );
  }
  if (apps.state === "NOT_RECORDED") {
    return (
      <Alert severity="info" variant="outlined">
        {APPS_NOT_RECORDED}
      </Alert>
    );
  }
  if (apps.state !== "READY" || (apps.readState !== "READ" && apps.readState !== "NONE_LISTED")) {
    return (
      <Alert severity="warning" variant="outlined">
        {APPS_NOT_READ}
      </Alert>
    );
  }
  if (apps.readState === "NONE_LISTED") {
    return (
      <>
        <Typography component="p">{APPS_NONE}</Typography>
        <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
          {appsFrom(apps.reportDate)}
        </Typography>
      </>
    );
  }
  if (apps.apps.length === 0) {
    // READ with no row kept: the backend never sends this, and it must not read as "none".
    return (
      <Alert severity="warning" variant="outlined">
        {APPS_NOT_READ}
      </Alert>
    );
  }
  return (
    <>
      <TableContainer component={Paper} variant="outlined">
        <Table size="small" aria-label={APPS_HEADING}>
          <TableHead>
            <TableRow>
              <TableCell component="th" scope="col">{APPS_COLUMN_APP}</TableCell>
              <TableCell component="th" scope="col" align="right">{APPS_COLUMN_USERS}</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {apps.apps.map((a, i) => (
              <TableRow key={`${a.name ?? ""}|${i}`}>
                <TableCell component="th" scope="row" sx={{ overflowWrap: "anywhere", color: a.name === null ? "text.secondary" : undefined }}>
                  {a.name ?? APPS_UNNAMED}
                </TableCell>
                <TableCell align="right">{formatUsers(a.users)}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
      {apps.truncated && (
        <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
          {APPS_TRUNCATED}
        </Typography>
      )}
      <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
        {appsFrom(apps.reportDate)}
      </Typography>
    </>
  );
}
