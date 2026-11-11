import { describe, expect, it } from "vitest";
import { IDLE, passedAt, REST_DEG, STEP_AT, STORY_MS, storyAt, TURN_MS } from "./radarStory";

describe("the landing radar's timing", () => {
  it("meets a seat at the beam's starting angle at once, and one half turn later the seat opposite", () => {
    expect(passedAt(REST_DEG)).toBe(0);
    expect(passedAt(REST_DEG + 180)).toBe(TURN_MS / 2);
    expect(passedAt(REST_DEG - 1)).toBe(Math.round((359 / 360) * TURN_MS));
  });

  it("shows nothing before the first turn", () => {
    expect(storyAt(-1).step).toBe(0);
  });

  it("opens each idle seat's card exactly when the beam first finds it, in turn", () => {
    IDLE.forEach((seat, i) => {
      const found = i * STORY_MS + passedAt(seat.deg);
      expect(storyAt(found - 1)).toEqual({ seat: i, step: 0 });
      expect(storyAt(found)).toEqual({ seat: i, step: 1 });
      expect(storyAt(found + STEP_AT[1])).toEqual({ seat: i, step: 2 });
      expect(storyAt(found + STEP_AT[2])).toEqual({ seat: i, step: 3 });
      expect(storyAt(found + STEP_AT[3]).step).toBe(0);
    });
  });

  it("closes a card before the next one opens, so two never share the scope", () => {
    for (let i = 0; i < IDLE.length; i++) {
      const next = IDLE[(i + 1) % IDLE.length];
      const closes = i * STORY_MS + passedAt(IDLE[i].deg) + STEP_AT[3];
      const opens = (i + 1) * STORY_MS + passedAt(next.deg);
      expect(closes).toBeLessThan(opens);
    }
  });

  it("starts over with the first seat once every seat has told its story", () => {
    const again = IDLE.length * STORY_MS + passedAt(IDLE[0].deg);
    expect(storyAt(again)).toEqual({ seat: 0, step: 1 });
  });
});
