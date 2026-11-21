/**
 * "Done recently" on Home (agent spec §5.2): what the agent did lately, how Google answered, and
 * the way back. Each line is a fact from the action's own row (`ActionDto`); an undo carries no
 * figure, so none is shown for it. "Undo" appears only where the server says the action is
 * `undoable`, and is its own approval (`UndoButton`).
 */
import { Box, Chip, Link, Stack, Typography } from "@mui/material";
import { Link as RouterLink } from "react-router";
import type { ActionDto } from "../api/types";
import { formatShortDateTime } from "../format/date";
import { actionOutcomeText, actionTitle } from "../lib/actions";
import { runNowSuffix, scheduledForSuffix } from "../lib/scheduleCopy";
import { useUndoing } from "../hooks/useUndoing";
import SaidList from "./SaidList";
import UndoButton from "./UndoButton";

export interface RecentActionsProps {
  actions: ActionDto[];
  /** An undo ended: the caller asks for Home again. */
  onUndone: () => void;
  pollMs?: number;
}

export default function RecentActions({ actions, onUndone, pollMs }: RecentActionsProps) {
  const undo = useUndoing();
  const rows = undo.withKept(actions);
  if (rows.length === 0 && undo.said.length === 0) return null;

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
      <SaidList said={undo.said} sx={{ mt: 1.5 }} />
      <Stack component="ul" spacing={1} sx={{ listStyle: "none", p: 0, m: 0, mt: 1.5 }}>
        {rows.map((a) => {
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
                  {/* Scheduled actions spec §5.3: a scheduled run or preflight skip says so after its title. */}
                  {a.scheduledFor && (
                    <Typography component="span" variant="body2" sx={{ fontWeight: 400, color: "text.secondary" }}>
                      {`, ${scheduledForSuffix(a.scheduledFor)}`}
                    </Typography>
                  )}
                  {/* Ruling 657: one whose date the admin overrode says it was run now. */}
                  {!a.scheduledFor && a.runNowAt && (
                    <Typography component="span" variant="body2" sx={{ fontWeight: 400, color: "text.secondary" }}>
                      {`, ${runNowSuffix(a.runNowAt)}`}
                    </Typography>
                  )}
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
                {undo.offers(a) && (
                  <UndoButton
                    action={a}
                    pollMs={pollMs}
                    onStarted={() => undo.started(a)}
                    onSettled={(result) => {
                      undo.settled(a, result);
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
