/**
 * The landing hero's picture: a radar over a Google Workspace domain, acting out what the product
 * does (owner, 2026-11-11: "a meaningful animation which demonstrates a radar for Google Workspace").
 *
 *  - The bearings name what it reads: Gmail, Drive and Chat activity, and the licences.
 *  - The beam sweeps without end. Each seat it passes pings white: its activity was just read.
 *  - An idle seat turns amber, the logo's blip, the first time the beam finds it, and stays amber.
 *  - One idle seat at a time tells the rest in a card beside it, a step at a time: found idle,
 *    priced by its licence, release proposed and waiting for the admin's approval. Then the next.
 *
 * **No figure, and no count to read off** (Rule 9: nothing has been scanned yet). No euro amount,
 * no number of seats: the dots are not a domain and add up to nothing.
 *
 * The beam and the pings are CSS animations of one period, so they stay in step by construction;
 * the card's steps are the only state, read from the same clock every 100 ms and set only when a
 * step changes. Under reduced motion nothing moves: the scope shows its finished frame, every idle
 * seat found and one card at its last step.
 *
 * Hidden from assistive technology: the hero's text says all of it in words. The card is built of
 * divs and spans, never p or li, which `landing.test.tsx` would count as page copy.
 *
 * Drawn on the landing page's ink surface, the same in both schemes, so its colours are literal
 * (allowed in `test/no-hard-coded-colours.test.ts` with the other files that draw on a brand surface).
 */
import SellRoundedIcon from "@mui/icons-material/SellRounded";
import TaskAltRoundedIcon from "@mui/icons-material/TaskAltRounded";
import { Box, Stack, useMediaQuery } from "@mui/material";
import { alpha, keyframes } from "@mui/material/styles";
import { useEffect, useState, type ReactNode } from "react";
import { IDLE, passedAt, REST_DEG, storyAt, TURN_MS, type Seat, type Step } from "../lib/radarStory";

/** The drawing's square; the margin outside the scope holds the bearings. */
const SIZE = 390;
const C = SIZE / 2;
const R = 132;
const WHITE = "#FFFFFF";
const AMBER = "#FBBF24";
const CARD_GROUND = "#1A1D45";

/** Before the first turn, so the page has settled. */
const START_MS = 500;
const REDUCED = "(prefers-reduced-motion: reduce)";

/** Seats in use: polar positions (degrees clockwise from 3 o'clock, share of the radius), uneven by hand. */
const ACTIVE: ReadonlyArray<Seat> = (
  [
    [-160, 0.82], [-140, 0.45], [-122, 0.7], [-105, 0.28], [-92, 0.88], [-75, 0.55], [-60, 0.78],
    [-20, 0.36], [-8, 0.84], [12, 0.6], [28, 0.25], [44, 0.9], [58, 0.48], [76, 0.72], [96, 0.35],
    [110, 0.86], [120, 0.42], [146, 0.3], [162, 0.74], [178, 0.5], [196, 0.9], [-178, 0.2],
  ] as const
).map(([deg, share]) => ({ deg, share }));

/** What the radar reads, at its four bearings. */
const BEARINGS: ReadonlyArray<{ deg: -90 | 0 | 90 | 180; label: string }> = [
  { deg: -90, label: "Gmail" },
  { deg: 0, label: "Drive" },
  { deg: 90, label: "Licences" },
  { deg: 180, label: "Chat" },
];

function at(deg: number, share: number): { x: number; y: number } {
  const rad = (deg * Math.PI) / 180;
  return { x: C + Math.cos(rad) * R * share, y: C + Math.sin(rad) * R * share };
}

const sweep = keyframes`
  from { transform: rotate(${REST_DEG - 360}deg); }
  to { transform: rotate(${REST_DEG}deg); }
`;
/** A seat in use, as the beam reads it: a bright flash that settles back. */
const read = keyframes`
  0% { opacity: 1; transform: scale(1.8); }
  14% { opacity: 0.5; transform: scale(1); }
  100% { opacity: 0.5; transform: scale(1); }
`;
/** An idle seat, found: amber from then on. */
const found = keyframes`
  from { opacity: 0; transform: scale(0.3); }
  to { opacity: 1; transform: scale(1); }
`;
const fade = keyframes`
  to { opacity: 0; }
`;
/** The ring an idle seat sends out each time the beam passes it. */
const ping = keyframes`
  0% { opacity: 0.9; transform: scale(1); }
  30% { opacity: 0; transform: scale(3.4); }
  100% { opacity: 0; transform: scale(3.4); }
`;

/** A wedge of the beam, trailing 40 degrees behind its leading edge at 0 degrees. */
const beamPath = (() => {
  const end = at(-40, 1);
  return `M ${C} ${C} L ${C + R} ${C} A ${R} ${R} 0 0 0 ${end.x.toFixed(2)} ${end.y.toFixed(2)} Z`;
})();

/** Transform about a point of the drawing, as SVG content needs. */
function about(x: number, y: number) {
  return { transformOrigin: `${x}px ${y}px`, transformBox: "view-box" } as const;
}

/** The current story step, from one clock started at mount. Still (seat 0, last step) under reduced motion. */
function useStory(still: boolean): { seat: number; step: Step } {
  const [story, setStory] = useState<{ seat: number; step: Step }>({ seat: 0, step: 0 });
  useEffect(() => {
    if (still) return;
    const start = performance.now() + START_MS;
    const tick = () => {
      const next = storyAt(performance.now() - start);
      setStory((now) => (now.seat === next.seat && now.step === next.step ? now : next));
    };
    const id = window.setInterval(tick, 100);
    return () => window.clearInterval(id);
  }, [still]);
  return still ? { seat: 0, step: 3 } : story;
}

function CardLine({ shown, icon, children }: { shown: boolean; icon: ReactNode; children: ReactNode }) {
  return (
    <Box
      component="span"
      sx={{
        display: "flex",
        gap: 0.75,
        alignItems: "flex-start",
        mt: shown ? 0.75 : 0,
        maxHeight: shown ? 40 : 0,
        opacity: shown ? 1 : 0,
        overflow: "hidden",
        transition: "opacity 300ms ease, max-height 300ms ease, margin-top 300ms ease",
        color: alpha(WHITE, 0.85),
        "& svg": { fontSize: 14, mt: "1px", flexShrink: 0, color: AMBER },
      }}
    >
      {icon}
      <span>{children}</span>
    </Box>
  );
}

export default function RadarScope() {
  const still = useMediaQuery(REDUCED, { noSsr: true });
  const { seat, step } = useStory(still);
  const focus = at(IDLE[seat].deg, IDLE[seat].share);
  const toLeft = focus.x > C;
  const pct = (v: number) => `${(v / SIZE) * 100}%`;
  const moving = (animation: string) => (still ? {} : { animation });

  return (
    <Box
      aria-hidden
      sx={{
        width: "100%",
        maxWidth: { xs: 320, md: 400 },
        mx: "auto",
        p: { xs: 2, md: 2.5 },
        borderRadius: "24px",
        border: `1px solid ${alpha(WHITE, 0.12)}`,
        background: `radial-gradient(circle at 50% 45%, ${alpha(WHITE, 0.06)}, ${alpha(WHITE, 0.015)} 70%)`,
      }}
    >
      <Box sx={{ position: "relative" }}>
        <Box component="svg" viewBox={`0 0 ${SIZE} ${SIZE}`} sx={{ display: "block", width: "100%", height: "auto" }}>
          <defs>
            <linearGradient id="radar-beam" gradientUnits="userSpaceOnUse" x1={C} y1={C} x2={C + R} y2={C - R * 0.62}>
              <stop offset="0" stopColor={WHITE} stopOpacity="0.02" />
              <stop offset="1" stopColor={WHITE} stopOpacity="0.24" />
            </linearGradient>
          </defs>

          {/* Rings, cross-hairs, and the bearings: what the radar reads. */}
          {[1, 0.66, 0.33].map((share) => (
            <circle key={share} cx={C} cy={C} r={R * share} fill="none" stroke={WHITE} strokeOpacity={share === 1 ? 0.28 : 0.12} strokeWidth={share === 1 ? 1.5 : 1} />
          ))}
          <line x1={C - R} y1={C} x2={C + R} y2={C} stroke={WHITE} strokeOpacity="0.08" />
          <line x1={C} y1={C - R} x2={C} y2={C + R} stroke={WHITE} strokeOpacity="0.08" />
          {Array.from({ length: 36 }, (_, i) => {
            const outer = at(i * 10, 1);
            const inner = at(i * 10, i % 9 === 0 ? 0.93 : 0.965);
            return <line key={i} x1={inner.x} y1={inner.y} x2={outer.x} y2={outer.y} stroke={WHITE} strokeOpacity="0.25" />;
          })}
          {BEARINGS.map(({ deg, label }) => {
            const gap = 12;
            const [x, y, anchor]: [number, number, "start" | "middle" | "end"] =
              deg === -90 ? [C, C - R - gap - 4, "middle"]
              : deg === 90 ? [C, C + R + gap + 5, "middle"]
              : deg === 0 ? [C + R + gap, C, "start"]
              : [C - R - gap, C, "end"];
            return (
              <text
                key={label}
                x={x}
                y={y}
                textAnchor={anchor}
                dominantBaseline="central"
                fill={WHITE}
                fillOpacity="0.6"
                style={{ fontSize: 13, fontWeight: 500, letterSpacing: "0.02em" }}
              >
                {label}
              </text>
            );
          })}

          {/* The beam. */}
          <Box
            component="g"
            sx={{ ...about(C, C), transform: `rotate(${REST_DEG}deg)`, ...moving(`${sweep} ${TURN_MS}ms linear ${START_MS}ms infinite`) }}
          >
            <path d={beamPath} fill="url(#radar-beam)" />
            <line x1={C} y1={C} x2={C + R} y2={C} stroke={WHITE} strokeOpacity="0.8" strokeWidth="2" strokeLinecap="round" />
          </Box>

          {/* Seats in use: each pings as the beam reads it. */}
          {ACTIVE.map(({ deg, share }) => {
            const { x, y } = at(deg, share);
            return (
              <Box
                key={`${deg}:${share}`}
                component="circle"
                cx={x}
                cy={y}
                r={3.2}
                fill={WHITE}
                sx={{ ...about(x, y), opacity: 0.5, ...moving(`${read} ${TURN_MS}ms ease-out ${START_MS + passedAt(deg)}ms infinite none`) }}
              />
            );
          })}

          {/* Idle seats: white until the beam first finds them, amber after, a ring on every pass. */}
          {IDLE.map(({ deg, share }, i) => {
            const { x, y } = at(deg, share);
            const delay = START_MS + passedAt(deg);
            const focused = i === seat && step > 0;
            return (
              <g key={`${deg}:${share}`}>
                <Box component="circle" cx={x} cy={y} r={3.2} fill={WHITE} sx={{ opacity: still ? 0 : 0.5, ...moving(`${fade} 300ms ease ${delay}ms forwards`) }} />
                <Box
                  component="circle"
                  cx={x}
                  cy={y}
                  r={5}
                  fill="none"
                  stroke={AMBER}
                  strokeWidth={1.5}
                  sx={{ ...about(x, y), opacity: 0, ...moving(`${ping} ${TURN_MS}ms ease-out ${delay}ms infinite none`) }}
                />
                <Box component="g" sx={{ ...about(x, y), opacity: still ? 1 : 0, ...moving(`${found} 450ms cubic-bezier(.2,.8,.2,1) ${delay}ms forwards`) }}>
                  <circle cx={x} cy={y} r={focused ? 14 : 11} fill={AMBER} fillOpacity={focused ? 0.22 : 0.12} stroke={AMBER} strokeOpacity={focused ? 0.8 : 0.4} style={{ transition: "r 300ms ease, fill-opacity 300ms ease, stroke-opacity 300ms ease" }} />
                  <circle cx={x} cy={y} r={5} fill={AMBER} />
                </Box>
              </g>
            );
          })}

          <circle cx={C} cy={C} r={4} fill={WHITE} />
        </Box>

        {/* The focused idle seat's story. */}
        <Box
          sx={{
            position: "absolute",
            top: pct(Math.min(Math.max(focus.y, 70), SIZE - 70)),
            ...(toLeft ? { right: `calc(${pct(SIZE - focus.x)} + 20px)` } : { left: `calc(${pct(focus.x)} + 20px)` }),
            transform: `translateY(-50%) translateX(${step > 0 ? 0 : toLeft ? 6 : -6}px)`,
            width: { xs: 158, md: 178 },
            px: 1.5,
            py: 1.25,
            borderRadius: "12px",
            bgcolor: alpha(CARD_GROUND, 0.94),
            border: `1px solid ${alpha(AMBER, 0.35)}`,
            boxShadow: "0 12px 30px -12px rgba(0,0,0,0.7)",
            backdropFilter: "blur(6px)",
            color: WHITE,
            fontSize: { xs: "0.6875rem", md: "0.75rem" },
            lineHeight: 1.35,
            opacity: step > 0 ? 1 : 0,
            transition: "opacity 300ms ease, transform 300ms ease",
            pointerEvents: "none",
          }}
        >
          <Box component="span" sx={{ display: "flex", alignItems: "center", gap: 0.75, fontWeight: 600 }}>
            <Box component="span" sx={{ width: 8, height: 8, borderRadius: "50%", bgcolor: AMBER, flexShrink: 0 }} />
            Idle seat
          </Box>
          <Box component="span" sx={{ display: "block", mt: 0.5, color: alpha(WHITE, 0.72) }}>
            No Gmail, Drive or Chat use for months
          </Box>
          <CardLine shown={step >= 2} icon={<SellRoundedIcon />}>
            Priced by its licence
          </CardLine>
          <CardLine shown={step >= 3} icon={<TaskAltRoundedIcon />}>
            Release proposed, awaiting your approval
          </CardLine>
        </Box>
      </Box>

      <Stack
        direction="row"
        spacing={2.5}
        sx={{ justifyContent: "center", flexWrap: "wrap", rowGap: 1, mt: 1.5, fontSize: "0.8125rem", color: alpha(WHITE, 0.75) }}
      >
        <Stack direction="row" spacing={1} component="span" sx={{ alignItems: "center" }}>
          <Box component="span" sx={{ width: 8, height: 8, borderRadius: "50%", bgcolor: alpha(WHITE, 0.6) }} />
          <span>Seat in use</span>
        </Stack>
        <Stack direction="row" spacing={1} component="span" sx={{ alignItems: "center" }}>
          <Box component="span" sx={{ width: 8, height: 8, borderRadius: "50%", bgcolor: AMBER }} />
          <span>Idle seat</span>
        </Stack>
      </Stack>
    </Box>
  );
}
