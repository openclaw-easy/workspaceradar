import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react()],
  server: {
    // Ruling C2: Vite dev serves on 5173, the backend on 8080. Same-origin paths like
    // /oauth2/authorize and /api/v1/* need a dev-time proxy or they 404 in `npm run dev`
    // while every test that mocks fetch stays green -- a passing suite over a broken dev
    // experience. Production serves the built frontend and the backend from the SAME origin
    // (Spring Boot serves the static bundle), so this proxy block has no effect there and
    // nothing else needs to change between dev and prod.
    proxy: {
      '/api': 'http://localhost:8080',
      '/oauth2': 'http://localhost:8080',
    },
  },
  test: {
    environment: 'jsdom',
    globals: false,
    css: true,
    setupFiles: ['./src/test/setup.ts'],
  },
})
