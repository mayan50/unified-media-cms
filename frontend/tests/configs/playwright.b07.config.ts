import { defineConfig, devices } from '@playwright/test';

/** B07 整理设置、路径规则与资源库的互链、生效范围与变量可见性（全模拟 API）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'organizer-links-b07-20261130.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 45_000,
  use: {
    baseURL: 'http://127.0.0.1:5238',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5238 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5238',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
