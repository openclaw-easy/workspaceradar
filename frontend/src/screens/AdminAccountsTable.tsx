/**
 * Spec 2026-11-20 §1.4, §2.2: Security's "Admin accounts" table, one row per active account holding an admin role, naming
 * people as People does. How each sign-in is protected (Google's enrolled counts, never "used"), which second steps its
 * sign-ins used in 30 days, and, for super admins only, whether a recovery email and phone are set: presence only, never
 * a value. Every unknown reads "Unknown" or "Could not check", never "none". On a phone the last two columns fold into the
 * first cell, as the Actions tab folds its account column, so nothing is lost.
 */
import { Box, Paper, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, Typography } from "@mui/material";
import type { AdminAccountDto, AdminAccountsViewDto } from "../api/types";
import {
  ADMIN_ACCOUNTS_HEADING,
  ADMIN_ACCOUNTS_NONE,
  adminAccountsFooter,
  adminAccountsStateNote,
  COLUMN_ACCOUNT,
  COLUMN_PROTECTION,
  COLUMN_RECOVERY,
  COLUMN_ROLE,
  COLUMN_SECOND_STEPS,
  NOT_READ_DASH,
  NOT_READ_LABEL,
  overCapNotes,
  protectionText,
  recoveryText,
  roleText,
  secondStepsText,
  STRENGTH_UNREAD,
} from "../lib/hygieneCopy";
import { visuallyHidden } from "../styles/visuallyHidden";

export interface AdminAccountsTableProps {
  admins: AdminAccountDto[];
  view: AdminAccountsViewDto | null | undefined;
  strengthRead: boolean | null | undefined;
  reportDate: string | null;
}

const WIDE = { display: { xs: "none", sm: "table-cell" } } as const;

export default function AdminAccountsTable({ admins, view, strengthRead, reportDate }: AdminAccountsTableProps) {
  const notes = [strengthRead === true ? null : STRENGTH_UNREAD, adminAccountsStateNote(view), ...overCapNotes(view)].filter((n): n is string => n !== null);
  return (
    <Box component="section" aria-labelledby="admin-accounts-heading" sx={{ mb: 3 }}>
      <Typography id="admin-accounts-heading" variant="h3" component="h2" sx={{ mb: 1 }}>
        {ADMIN_ACCOUNTS_HEADING}
      </Typography>
      {notes.map((n) => (
        <Typography key={n} component="p" variant="body2" sx={{ color: "text.secondary", mb: 1 }}>
          {n}
        </Typography>
      ))}
      {admins.length === 0 ? (
        <Typography component="p">{ADMIN_ACCOUNTS_NONE}</Typography>
      ) : (
        <TableContainer component={Paper} variant="outlined">
          <Table size="small" aria-label={ADMIN_ACCOUNTS_HEADING}>
            <TableHead>
              <TableRow>
                <TableCell component="th" scope="col">{COLUMN_ACCOUNT}</TableCell>
                <TableCell component="th" scope="col" sx={WIDE}>{COLUMN_ROLE}</TableCell>
                <TableCell component="th" scope="col">{COLUMN_PROTECTION}</TableCell>
                <TableCell component="th" scope="col" sx={{ display: { xs: "none", md: "table-cell" } }}>{COLUMN_SECOND_STEPS}</TableCell>
                <TableCell component="th" scope="col" sx={{ display: { xs: "none", md: "table-cell" } }}>{COLUMN_RECOVERY}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {admins.map((a) => (
                <AdminRow key={a.seatId} admin={a} />
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
      <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
        {adminAccountsFooter(reportDate)}
      </Typography>
    </Box>
  );
}

function AdminRow({ admin }: { admin: AdminAccountDto }) {
  const steps = secondStepsText(admin);
  const recovery = recoveryText(admin);
  const recoveryCell =
    recovery ?? (
      <>
        <span aria-hidden>{NOT_READ_DASH}</span>
        <Box component="span" sx={visuallyHidden}>
          {NOT_READ_LABEL}
        </Box>
      </>
    );
  const folded = { display: { xs: "block", md: "none" }, color: "text.secondary" } as const;
  return (
    <TableRow>
      <TableCell component="th" scope="row" sx={{ overflowWrap: "anywhere", minWidth: 160 }}>
        {admin.primaryEmail}
        <Typography component="span" variant="caption" sx={{ display: { xs: "block", sm: "none" }, color: "text.secondary" }}>
          {roleText(admin.superAdmin)}
        </Typography>
        <Typography component="span" variant="caption" sx={folded}>
          {COLUMN_SECOND_STEPS}: {steps.text}
          {steps.note && ` ${steps.note}`}
        </Typography>
        {recovery !== null && (
          <Typography component="span" variant="caption" sx={folded}>
            {COLUMN_RECOVERY}: {recovery}
          </Typography>
        )}
      </TableCell>
      <TableCell sx={WIDE}>{roleText(admin.superAdmin)}</TableCell>
      <TableCell>{protectionText(admin.protection)}</TableCell>
      <TableCell sx={{ display: { xs: "none", md: "table-cell" } }}>
        {steps.text}
        {steps.note && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
            {steps.note}
          </Typography>
        )}
      </TableCell>
      <TableCell sx={{ display: { xs: "none", md: "table-cell" } }}>{recoveryCell}</TableCell>
    </TableRow>
  );
}
