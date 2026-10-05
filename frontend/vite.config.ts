import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react()],
  server: {
    // Ruling C2: Vite dev serves on 5173, the backend on 8080. Same-origin paths like
    // /oauth2/authorize and /api/v1/* need a dev-time proxy or they 404 in `npm run dev`
    // while every test that mocks fetch stays green -- a passing suite over a broken dev
    // experience. This block has no effect on a production build.
    //
    // It is a DEV-ONLY story. In production the jar serves `frontend/dist` itself
    // (`backend/build.gradle.kts`, `copyFrontend`), so UI, API and OAuth callback share one
    // origin behind the load balancer -- see infra/aws/README.md.
    proxy: {
      '/api': 'http://localhost:8080',
      '/oauth2': 'http://localhost:8080',
      // The change email's unsubscribe pages are served by the backend, not the SPA.
      '/digest': 'http://localhost:8080',
      // So are the legal pages (LegalController), rendered from docs/legal/.
      '/privacy': 'http://localhost:8080',
      '/terms': 'http://localhost:8080',
      '/support': 'http://localhost:8080',
      '/dpa': 'http://localhost:8080',
      '/impressum': 'http://localhost:8080',
      '/contact': 'http://localhost:8080',
    },
  },
  test: {
    environment: 'jsdom',
    globals: false,
    css: true,
    // CI runners are slower than a laptop, and one Settings test already timed out once at the
    // 5 s default under local load. A real hang still fails, just 10 seconds later.
    testTimeout: 15_000,
    setupFiles: ['./src/test/setup.ts'],
    coverage: {
      provider: 'v8',
      reporter: ['text', 'html', 'json-summary'],
      include: ['src/**/*.{ts,tsx}'],
      // Named exclusions, each a deliberate judgement (Task 26), not a hiding place for a
      // real gap:
      //  - main.tsx: the Vite/React entry point -- createRoot(...).render(<App />) with no
      //    branch and nothing to assert against, the same reasoning as the backend's own
      //    excluded `main()`. App itself (everything main.tsx wires up) is fully exercised by
      //    App.test.tsx.
      //  - api/types.ts: type-only. Every export is a `type`/`interface` mirroring a Kotlin
      //    DTO field-for-field (see its own doc comment) -- erased entirely at compile time,
      //    so there is no runtime statement here to cover in the first place.
      exclude: ['src/main.tsx', 'src/api/types.ts'],
      thresholds: {
        lines: 80,
        functions: 80,
        branches: 80,
        statements: 80,
      },
    },
  },
})
