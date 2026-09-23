// Vitest global setup: extends `expect` with Testing Library's DOM matchers
// (toBeInTheDocument, toHaveAccessibleName, etc.) for component tests written in later tasks.
import "@testing-library/jest-dom/vitest";

// `vite.config.ts` sets `test.globals: false` deliberately (no ambient `describe`/`it`/`expect`
// magic), which means Testing Library's automatic per-test cleanup -- which detects and hooks a
// *global* `afterEach` -- never registers. Without this, every `render()` call within a test
// file accumulates in `document.body` instead of being torn down, so the second render in a
// file sees both its own output and the previous test's leftovers. Wire it explicitly instead.
import { afterEach } from "vitest";
import { cleanup } from "@testing-library/react";

afterEach(() => {
  cleanup();
});
