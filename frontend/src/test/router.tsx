import { MemoryRouter } from "react-router";
import type { ReactElement } from "react";
import { render } from "./render";

/** Renders `ui` under the app theme at `path`, with a memory history the test can assert on through the DOM. */
export function renderAt(path: string, ui: ReactElement) {
  return render(<MemoryRouter initialEntries={[path]}>{ui}</MemoryRouter>);
}
