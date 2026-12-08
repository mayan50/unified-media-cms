import { defineConfig, devices } from '@playwright/test';

/** A04、A01、B04–B05 裁决定向回归（全模拟 API，独立端口 5233）。 */
export default defineConfig({
  testDir: '..',
  testMatch: ['arbitration-panels-20261129.spec.ts', 'continuous-arbitration-a01-b04-b05.spec.ts'],
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 30_000,
  use: {
    baseURL: 'http://127.0.0.1:5233',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5233 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5233',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
