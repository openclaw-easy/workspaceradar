/**
 * Settings audit spec 2026-11-20 §2: every admin role assignment one scan read, groups and unmatched accounts included.
 * Rendered only when the security reads are on for the tenant. Nothing before any read scope is held (the settings
 * section's offer asks for them); after a grant without the roles scope, the missing-roles line with one "Allow", never the
 * offer (ruling 564); a read Radar could not make says so, and never reads as "no admins".
 */
import { Alert, Box, Button, Card, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import { useHashScroll } from "../hooks/useHashScroll";
import type { RolesDto } from "../api/types";
import { SECURITY_READ_GRANT_URL } from "../lib/actions";
import {
  ALLOW_AGAIN,
  groupsHold,
  ROLES_FAILED_FALLBACK,
  ROLES_HEADING,
  ROLES_INTRO,
  ROLES_LOAD_FAILED,
  ROLES_NONE,
  ROLES_NOT_ALLOWED_FALLBACK,
  ROLES_REFUSED_FALLBACK,
  ROLES_WAITING_FALLBACK,
} from "../lib/securityCopy";

type Answer = { kind: "ok"; value: RolesDto } | { kind: "hidden" } | { kind: "error" };

const HEADING_ID = "admin-roles-heading";

export default function AdminRolesList({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  const [answer, setAnswer] = useState<Answer | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchJson<RolesDto>(`/api/v1/security/roles?jobId=${encodeURIComponent(jobId)}`).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value && typeof result.value.state === "string" && Array.isArray(result.value.assignments)) {
        setAnswer({ kind: "ok", value: result.value });
      } else if (result.kind === "error") setAnswer({ kind: "error" });
      else setAnswer({ kind: "hidden" }); // gate off (404), signed out, a failed scan, or no body: the screen says so elsewhere
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, scanStatus]);

  // Home's chip for the group-held role links here (`/security#admin-roles`).
  useHashScroll(["admin-roles"], answer !== null && answer.kind !== "hidden");

  if (answer === null || answer.kind === "hidden") return null;
  if (answer.kind === "ok" && answer.value.state === "OFFER") return null;

  return (
    <Card id="admin-roles" variant="outlined" component="section" aria-labelledby={HEADING_ID} sx={{ p: { xs: 2, md: 2.5 }, mt: 3 }}>
      <Typography id={HEADING_ID} variant="h3" component="h2" sx={{ mb: 0.5 }}>
        {ROLES_HEADING}
      </Typography>
      {answer.kind === "error" ? (
        <Alert severity="warning" variant="outlined">
          {ROLES_LOAD_FAILED}
        </Alert>
      ) : (
        <Body roles={answer.value} />
      )}
    </Card>
  );
}

function Body({ roles }: { roles: RolesDto }) {
  switch (roles.state) {
    case "NOT_ALLOWED":
      // The button is always the app's own grant address; the answer's grantUrl is never followed (ruling 553).
      return (
        <Alert
          severity="info"
          variant="outlined"
          action={
            <Button color="inherit" size="small" href={SECURITY_READ_GRANT_URL}>
              {ALLOW_AGAIN}
            </Button>
          }
        >
          {roles.message || ROLES_NOT_ALLOWED_FALLBACK}
        </Alert>
      );
    case "WAITING":
      return (
        <Typography component="p" variant="body2" role="status">
          {roles.message || ROLES_WAITING_FALLBACK}
        </Typography>
      );
    case "REFUSED":
    case "FAILED":
      return (
        <Alert severity="warning" variant="outlined">
          {roles.message || (roles.state === "REFUSED" ? ROLES_REFUSED_FALLBACK : ROLES_FAILED_FALLBACK)}
        </Alert>
      );
    case "READ":
      return (
        <>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
            {ROLES_INTRO}
          </Typography>
          {roles.groupCount > 0 && (
            <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
              {groupsHold(roles.groupCount)}
            </Alert>
          )}
          {roles.assignments.length === 0 ? (
            <Typography component="p" variant="body2">
              {ROLES_NONE}
            </Typography>
          ) : (
            <Box component="ul" aria-label={ROLES_HEADING} sx={{ m: 0, pl: 2.5 }}>
              {roles.assignments.map((a, i) => (
                <Typography key={`${a.assignee}|${a.description}|${i}`} component="li" variant="body2" sx={{ mb: 0.5, overflowWrap: "anywhere" }}>
                  <Box component="span" sx={{ fontWeight: 500 }}>
                    {a.assignee}
                  </Box>
                  {`: ${a.description}`}
                </Typography>
              ))}
            </Box>
          )}
        </>
      );
    default:
      return (
        <Alert severity="warning" variant="outlined">
          {ROLES_LOAD_FAILED}
        </Alert>
      );
  }
}
