import { useState } from "react";
import type { ActionDto } from "../api/types";
import type { Said } from "../lib/actions";
import type { UndoSettled } from "../screens/UndoButton";

/**
 * The undos under way, for the list that shows their buttons (ruling 32's `kept`, for an undo). The
 * server calls an action not undoable as soon as its undo exists, and the undo's own row can push it
 * off a list that is read again, either of which would unmount the button and abort its wait for
 * Google. So the list holds a copy until the undo has ended, and says what came of each.
 */
export function useUndoing() {
  const [undoing, setUndoing] = useState<ActionDto[]>([]);
  const [said, setSaid] = useState<Said[]>([]);
  return {
    said,
    /** The actions to list: `actions`, and any with an undo under way that it no longer holds. */
    withKept: (actions: ActionDto[]) => [...actions, ...undoing.filter((u) => !actions.some((a) => a.id === u.id))],
    /** Whether to offer Undo on this row. */
    offers: (a: ActionDto) => a.undoable || undoing.some((u) => u.id === a.id),
    started: (a: ActionDto) => setUndoing((all) => (all.some((u) => u.id === a.id) ? all : [...all, a])),
    settled: (a: ActionDto, outcome: UndoSettled) => {
      setUndoing((all) => all.filter((u) => u.id !== a.id));
      setSaid((all) => [...all.filter((s) => s.id !== a.id), { id: a.id, about: a.primaryEmail, ...outcome }]);
    },
  };
}
