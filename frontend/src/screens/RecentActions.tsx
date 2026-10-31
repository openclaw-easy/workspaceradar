/**
 * "Done recently" on Home (agent spec §5.2): what the agent did lately, how Google answered, and
 * the way back. Each line is a fact from the action's own row (`ActionDto`); an undo carries no
 * figure, so none is shown for it. "Undo" appears only where the server says the action is
 * `undoable`, and is its own approval (`UndoButton`).
 */
import { Alert, Box, Button, Chip, Link, Stack, Typography } from "@mui/material";
import { useState } from "react";
import { Link as RouterLink } from "react-router";
import type { ActionDto } from "../api/types";
import { formatShortDateTime } from "../format/date";
import { actionOutcomeText, actionTitle } from "../lib/actions";
import UndoButton, { type UndoSettled } from "./UndoButton";

export interface RecentActionsProps {
  actions: ActionDto[];
  /** An undo ended: the caller asks for Home again. */
  onUndone: () => void;
  pollMs?: number;
}

export default function RecentActions({ actions, onUndone, pollMs }: RecentActionsProps) {
  const [message, setMessage] = useState<UndoSettled | null>(null);

  return (
    <Box component="section" aria-labelledby="agent-recent-heading" sx={{ mb: 3 }}>
      <Stack direction="row" spacing={2} sx={{ alignItems: "baseline", justifyContent: "space-between", flexWrap: "wrap" }}>
        <Typography id="agent-recent-heading" variant="h3" component="h2">
          Done recently
        </Typography>
        <Link component={RouterLink} to="/activity?tab=actions" variant="body2">
          All actions
        </Link>
      </Stack>
      {message && (
        <Alert
          severity={message.severity}
          variant="outlined"
          role="status"
          sx={{ mt: 1.5 }}
          action={
            message.link ? (
              <Button color="inherit" size="small" href={message.link.href}>
                {message.link.label}
              </Button>
            ) : undefined
          }
        >
          {message.text}
        </Alert>
      )}
      <Stack component="ul" spacing={1} sx={{ listStyle: "none", p: 0, m: 0, mt: 1.5 }}>
        {actions.map((a) => {
          const outcome = actionOutcomeText(a);
          return (
            <Stack
              key={a.id}
              component="li"
              direction={{ xs: "column", sm: "row" }}
              spacing={1}
              sx={{ alignItems: { sm: "center" }, justifyContent: "space-between", py: 1, borderBottom: 1, borderColor: "divider" }}
            >
              <Box sx={{ minWidth: 0 }}>
                <Typography component="p" sx={{ fontWeight: 600 }}>
                  {actionTitle(a)}
                </Typography>
                {a.primaryEmail && (
                  <Typography component="p" variant="body2" sx={{ overflowWrap: "anywhere" }}>
                    {a.primaryEmail}
                  </Typography>
                )}
                {outcome.detail && (
                  <Typography component="p" variant="caption" sx={{ color: "text.secondary" }}>
                    {outcome.detail}
                  </Typography>
                )}
              </Box>
              <Stack direction="row" spacing={1} sx={{ alignItems: "center", flexShrink: 0 }}>
                <Chip size="small" variant="outlined" color={outcome.tone} label={outcome.label} />
                <Typography component="span" variant="caption" sx={{ color: "text.secondary", whiteSpace: "nowrap" }}>
                  {formatShortDateTime(a.finishedAt ?? a.startedAt)}
                </Typography>
                {a.undoable && (
                  <UndoButton
                    action={a}
                    pollMs={pollMs}
                    onSettled={(result) => {
                      setMessage(result);
                      // Even a refusal can mean the list is out of date (the window passed): ask again.
                      onUndone();
                    }}
                  />
                )}
              </Stack>
            </Stack>
          );
        })}
      </Stack>
    </Box>
  );
}
