# Frontend

React + TypeScript + MUI v9 (Emotion), built with Vite. One typed theme in `src/theme.ts`, in a light
and a dark scheme chosen by the system setting (`src/AppTheme.tsx`); fonts are self-hosted. See the
root `README.md` for the backend and the whole product.

Colours come from the theme, never a literal in a screen (`src/test/no-hard-coded-colours.test.ts`).
A status colour used as text goes through `toneText`, which picks the shade readable in each scheme;
`src/theme.test.tsx` holds both schemes to WCAG AA.

## Commands

```
npm install                 # once
npm run dev                 # dev server on :5173
npm test                    # vitest run
npx vitest run --coverage   # what CI runs; 80% gate on lines, statements, branches, functions
npm run lint                # oxlint
npm run build               # tsc -b && vite build -> dist/
```

## Dev proxy

In `npm run dev`, `vite.config.ts` proxies `/api`, `/oauth2`, `/agent` (the email unsubscribe pages), the legal pages
(`/privacy`, `/terms`, `/support`, `/dpa`, `/impressum`) and `/contact` to the backend on
`http://localhost:8080`, so start that first (`./gradlew bootRun` in `backend/`). The proxy is
dev-only; it has no effect on a production build.

## Production

The frontend is not deployed on its own. `backend/build.gradle.kts` (`buildFrontend`,
`copyFrontend`) builds `dist/` and copies it into the jar's `static/`, and the jar serves the
UI, the API and the OAuth callback from one origin (see `Dockerfile` and
`infra/lightsail/README.md`). `index.html` carries a crawlable static landing page;
`src/landing.test.tsx` fails if it drifts from the Connect screen's copy.

## Analytics

Google Analytics runs on the signed-out start page only, and gtag.js loads only after the
visitor clicks Accept in the consent banner (`src/lib/analytics.ts`,
`src/screens/ConsentBanner.tsx`). Nothing from Google loads inside the signed-in app. The
backend's CSP allows Google's hosts on that one page (`SecurityHeadersFilter`).
