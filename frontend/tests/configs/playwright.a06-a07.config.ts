import { defineConfig, devices } from '@playwright/test';

/** A06 作品维护全库动作 + A07 书库筛选外层可见可清除（全模拟 API）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'maintenance-and-filters-20261129.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 30_000,
  use: {
    baseURL: 'http://127.0.0.1:5234',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5234 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5234',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
