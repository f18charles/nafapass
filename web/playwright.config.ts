import { defineConfig } from '@playwright/test';

const baseURL = process.env.PLAYWRIGHT_BASE_URL || 'http://127.0.0.1:4174';

export default defineConfig({
  testDir: './e2e',
  timeout: 60_000,
  use: {
    baseURL,
    trace: 'retain-on-failure',
  },
  webServer: process.env.PLAYWRIGHT_BASE_URL
    ? undefined
    : {
        command: 'npm run dev -- --port 4174',
        url: baseURL,
        reuseExistingServer: false,
        env: {
          VITE_USE_MOCKS: process.env.PLAYWRIGHT_USE_MOCKS || 'true',
          VITE_ENABLE_FAKE_PAYMENT: 'true',
        },
      },
});
