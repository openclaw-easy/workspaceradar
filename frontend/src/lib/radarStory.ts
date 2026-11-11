/**
 * The timing of the landing page's radar (screens/RadarScope.tsx), apart from the drawing so it can be
 * tested: one beam turn, the idle seats' angles, and which seat's card shows at which step when.
 */

/** One turn of the beam. Linear, so when the beam passes a seat follows from the seat's angle. */
export const TURN_MS = 4500;
/** One idle seat's story spans two turns: found on the first, its card lives on into the second. */
export const STORY_MS = TURN_MS * 2;
/** The card's steps, in ms after the beam finds its seat; it hides at the last. */
export const STEP_AT = [0, 1300, 2600, 4300] as const;
/** Where the beam starts each turn, and rests under reduced motion: up and to the right, as in the logo. */
export const REST_DEG = -45;

export type Seat = { deg: number; share: number };
export type Step = 0 | 1 | 2 | 3;

/** Idle seats (degrees clockwise from 3 o'clock, share of the radius), in the order the beam meets them. */
export const IDLE: ReadonlyArray<Seat> = [
  { deg: -30, share: 0.62 },
  { deg: 66, share: 0.82 },
  { deg: 138, share: 0.66 },
  { deg: 242, share: 0.9 },
];

/** When the beam's leading edge reaches [deg], in whole ms into a turn (whole, so the CSS delays and the card's clock agree exactly). */
export function passedAt(deg: number): number {
  const turned = (((deg - REST_DEG) % 360) + 360) % 360;
  return Math.round((turned / 360) * TURN_MS);
}

/** The story at [elapsed] ms after the first turn began: whose card shows, and at which step (0 hidden). */
export function storyAt(elapsed: number): { seat: number; step: Step } {
  if (elapsed < 0) return { seat: 0, step: 0 };
  const seat = Math.floor(elapsed / STORY_MS) % IDLE.length;
  const since = (elapsed % STORY_MS) - passedAt(IDLE[seat].deg);
  if (since < STEP_AT[0] || since >= STEP_AT[3]) return { seat, step: 0 };
  return { seat, step: since < STEP_AT[1] ? 1 : since < STEP_AT[2] ? 2 : 3 };
}
