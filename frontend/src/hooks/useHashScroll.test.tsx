import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act, render } from "../test/render";
import { useHashScroll } from "./useHashScroll";

function Probe({ ready }: { ready: boolean }) {
  useHashScroll(["forwarding", "admin-changes"], ready);
  return (
    <>
      <div id="forwarding" />
      <div id="admin-changes" />
    </>
  );
}

describe("useHashScroll", () => {
  const original = Element.prototype.scrollIntoView;
  const scroll = vi.fn();
  beforeEach(() => {
    scroll.mockReset();
    Element.prototype.scrollIntoView = scroll;
  });
  afterEach(() => {
    Element.prototype.scrollIntoView = original;
    window.history.replaceState(null, "", "/");
  });

  it("brings the named section into view once it is ready, and again on a later hashchange", () => {
    window.history.replaceState(null, "", "/security#forwarding");
    const { rerender } = render(<Probe ready={false} />);
    expect(scroll).not.toHaveBeenCalled();
    rerender(<Probe ready />);
    expect(scroll).toHaveBeenCalledTimes(1);
    expect(scroll.mock.contexts[0]).toBe(document.getElementById("forwarding"));

    act(() => {
      window.history.replaceState(null, "", "/security#admin-changes");
      window.dispatchEvent(new HashChangeEvent("hashchange"));
    });
    expect(scroll).toHaveBeenCalledTimes(2);
    expect(scroll.mock.contexts[1]).toBe(document.getElementById("admin-changes"));
  });

  it("ignores a hash that names no section of this screen", () => {
    window.history.replaceState(null, "", "/security#leaver-seat-1");
    render(<Probe ready />);
    expect(scroll).not.toHaveBeenCalled();
  });
});
