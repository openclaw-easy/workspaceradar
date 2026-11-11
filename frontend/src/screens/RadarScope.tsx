/**
 * The landing hero's picture: the logo's radar, drawn large. White dots are seats in use; the amber
 * ones, the logo's blip, are idle seats. One sweep on load lights the idle seats as it passes them,
 * then the scope rests with its beam where the logo has it. That is the page's one piece of motion
 * nobody asked for; under reduced motion the global rule in `theme.ts` jumps it to its end state.
 *
 * **No figure, and no count to read off** (Rule 9: nothing has been scanned yet). It is a picture of
 * what the product does, not a sample result: the dots are not a domain and add up to nothing.
 * Hidden from assistive technology, since the hero's text already says all of it; the legend tells a
 * sighted visitor what the two colours mean.
 *
 * Drawn on the landing page's ink surface, the same in both schemes, so its whites are literal
 * (allowed in `test/no-hard-coded-colours.test.ts` with the other files that draw on a brand
 * surface).
 */
import { Box, Stack } from "@mui/material";
import { alpha, keyframes } from "@mui/material/styles";

const SIZE = 340;
const C = SIZE / 2;
const R = 150;
/** One full turn, linear so the blips' delays can be computed from their angles. */
const SWEEP_MS = 3200;
/** Where the beam starts and rests: up and to the right, as in the logo. In degrees, clockwise from 3 o'clock. */
const REST_DEG = -45;

/** Seats in use: polar positions (degrees, share of the radius), spread by hand to look uneven. */
const ACTIVE: ReadonlyArray<[number, number]> = [
  [-160, 0.82], [-140, 0.45], [-122, 0.7], [-105, 0.28], [-92, 0.88], [-75, 0.55], [-60, 0.78],
  [-20, 0.36], [-8, 0.84], [12, 0.6], [28, 0.25], [44, 0.9], [58, 0.48], [76, 0.72], [96, 0.35],
  [110, 0.86], [120, 0.42], [146, 0.3], [162, 0.74], [178, 0.5], [196, 0.9], [-178, 0.2],
];

/** Idle seats, the amber ones. */
const IDLE: ReadonlyArray<[number, number]> = [
  [-30, 0.62], [66, 0.82], [138, 0.66], [-118, 0.9],
];

function at(deg: number, share: number): { x: number; y: number } {
  const rad = (deg * Math.PI) / 180;
  return { x: C + Math.cos(rad) * R * share, y: C + Math.sin(rad) * R * share };
}

/** When the beam's leading edge passes [deg], in ms after the sweep starts. */
function passedAt(deg: number): number {
  const turned = (((deg - REST_DEG) % 360) + 360) % 360;
  return (turned / 360) * SWEEP_MS;
}

const sweep = keyframes`
  from { transform: rotate(${REST_DEG - 360}deg); }
  to { transform: rotate(${REST_DEG}deg); }
`;

const light = keyframes`
  from { opacity: 0; transform: scale(0.3); }
  to { opacity: 1; transform: scale(1); }
`;

/**
 * Under reduced motion, no animation at all. The theme's global rule shortens durations but leaves
 * delays, and with `both` an idle seat would stay invisible for up to three seconds.
 */
const STILL = { "@media (prefers-reduced-motion: reduce)": { animation: "none" } } as const;

/** A wedge of the beam, trailing 38 degrees behind its leading edge at 0 degrees. */
const BEAM_TRAIL_DEG = 38;
const beamPath = (() => {
  const end = at(-BEAM_TRAIL_DEG, 1);
  return `M ${C} ${C} L ${C + R} ${C} A ${R} ${R} 0 0 0 ${end.x.toFixed(2)} ${end.y.toFixed(2)} Z`;
})();

export default function RadarScope() {
  const white = "#FFFFFF";
  const amber = "#FBBF24";
  return (
    <Box
      aria-hidden
      sx={{
        width: "100%",
        maxWidth: { xs: 300, md: 380 },
        mx: "auto",
        p: { xs: 2.5, md: 3 },
        borderRadius: "24px",
        border: `1px solid ${alpha(white, 0.12)}`,
        background: `radial-gradient(circle at 50% 45%, ${alpha(white, 0.06)}, ${alpha(white, 0.015)} 70%)`,
      }}
    >
      <Box component="svg" viewBox={`0 0 ${SIZE} ${SIZE}`} sx={{ display: "block", width: "100%", height: "auto" }}>
        <defs>
          <linearGradient id="radar-beam" gradientUnits="userSpaceOnUse" x1={C} y1={C} x2={C + R} y2={C - R * 0.62}>
            <stop offset="0" stopColor={white} stopOpacity="0.02" />
            <stop offset="1" stopColor={white} stopOpacity="0.22" />
          </linearGradient>
        </defs>

        {/* Rings and cross-hairs. */}
        {[1, 0.66, 0.33].map((share) => (
          <circle key={share} cx={C} cy={C} r={R * share} fill="none" stroke={white} strokeOpacity={share === 1 ? 0.28 : 0.13} strokeWidth={share === 1 ? 1.5 : 1} />
        ))}
        <line x1={C - R} y1={C} x2={C + R} y2={C} stroke={white} strokeOpacity="0.08" />
        <line x1={C} y1={C - R} x2={C} y2={C + R} stroke={white} strokeOpacity="0.08" />

        {/* The beam: one turn on load, then at rest. */}
        <Box
          component="g"
          sx={{
            transformOrigin: `${C}px ${C}px`,
            transformBox: "view-box",
            transform: `rotate(${REST_DEG}deg)`,
            animation: `${sweep} ${SWEEP_MS}ms linear 300ms both`,
            ...STILL,
          }}
        >
          <path d={beamPath} fill="url(#radar-beam)" />
          <line x1={C} y1={C} x2={C + R} y2={C} stroke={white} strokeOpacity="0.75" strokeWidth="2" strokeLinecap="round" />
        </Box>

        {ACTIVE.map(([deg, share]) => {
          const { x, y } = at(deg, share);
          return <circle key={`${deg}:${share}`} cx={x} cy={y} r={3.2} fill={white} fillOpacity={0.5} />;
        })}

        {IDLE.map(([deg, share]) => {
          const { x, y } = at(deg, share);
          return (
            <Box
              key={`${deg}:${share}`}
              component="g"
              sx={{
                transformOrigin: `${x}px ${y}px`,
                transformBox: "view-box",
                animation: `${light} 450ms cubic-bezier(.2,.8,.2,1) ${300 + passedAt(deg)}ms both`,
                ...STILL,
              }}
            >
              <circle cx={x} cy={y} r={12} fill={amber} fillOpacity={0.14} stroke={amber} strokeOpacity={0.45} />
              <circle cx={x} cy={y} r={5} fill={amber} />
            </Box>
          );
        })}

        <circle cx={C} cy={C} r={4} fill={white} />
      </Box>

      <Stack
        direction="row"
        spacing={2.5}
        sx={{ justifyContent: "center", flexWrap: "wrap", rowGap: 1, mt: 2, fontSize: "0.8125rem", color: alpha(white, 0.75) }}
      >
        <Stack direction="row" spacing={1} component="span" sx={{ alignItems: "center" }}>
          <Box component="span" sx={{ width: 8, height: 8, borderRadius: "50%", bgcolor: alpha(white, 0.6) }} />
          <span>Seat in use</span>
        </Stack>
        <Stack direction="row" spacing={1} component="span" sx={{ alignItems: "center" }}>
          <Box component="span" sx={{ width: 8, height: 8, borderRadius: "50%", bgcolor: amber }} />
          <span>Idle seat</span>
        </Stack>
      </Stack>
    </Box>
  );
}
