/**
 * Settings audit spec 2026-11-20 §2: every admin role assignment one scan read, groups and unmatched accounts included.
 * Rendered only when the security reads are on for the tenant. Nothing before the roles scope is held (the settings
 * section's offer asks for it); a read Radar could not make says so, and never reads as "no admins".
 */
import { Alert, Box, Card, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { RolesDto } from "../api/types";
import {
  groupsHold,
  ROLES_FAILED_FALLBACK,
  ROLES_HEADING,
  ROLES_INTRO,
  ROLES_LOAD_FAILED,
  ROLES_NONE,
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
