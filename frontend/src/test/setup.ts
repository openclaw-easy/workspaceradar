// Vitest global setup: extends `expect` with Testing Library's DOM matchers
// (toBeInTheDocument, toHaveAccessibleName, etc.) for component tests written in later tasks.
import "@testing-library/jest-dom/vitest";

// `vite.config.ts` sets `test.globals: false` deliberately (no ambient `describe`/`it`/`expect`
// magic), which means Testing Library's automatic per-test cleanup -- which detects and hooks a
// *global* `afterEach` -- never registers. Without this, every `render()` call within a test
// file accumulates in `document.body` instead of being torn down, so the second render in a
// file sees both its own output and the previous test's leftovers. Wire it explicitly instead.
import { afterEach } from "vitest";
import { cleanup, configure } from "@testing-library/react";

// `findBy`/`waitFor` give up after 1 s by default, while several tests wait on a lazy screen whose
// chunk has to be transformed first, which takes longer than that when the whole suite runs at
// once. A real miss still fails, within `testTimeout` in `vite.config.ts`.
configure({ asyncUtilTimeout: 5000 });

afterEach(() => {
  cleanup();
});
