import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
    css: false,
    include: ['src/**/*.test.{ts,tsx}'],
    // F8.1 ratchet: floors are the measured 2026-12-12 values (see coverage-baseline.properties),
    // never aspirational. A regression below these fails `npx vitest run --coverage`.
    coverage: {
      provider: 'v8',
      // `lcov` is what scripts/sonar.sh feeds to SonarQube; without it the local scan aborts.
      reporter: ['text', 'json-summary', 'html', 'lcov'],
      reportsDirectory: 'coverage',
      include: ['src/**/*.{ts,tsx}'],
      exclude: ['src/test/**', 'src/**/*.test.{ts,tsx}', 'src/main.tsx', 'src/api/mock.ts'],
      // Measured 2026-12-12: lines 98.18 / branches 92.79 / functions 96.91 / statements 97.10.
      thresholds: {
        lines: 98,
        branches: 92,
        functions: 96,
        statements: 97,
      },
    },
  },
});
