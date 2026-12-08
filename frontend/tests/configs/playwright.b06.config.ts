import { defineConfig, devices } from '@playwright/test';

/** B06 全局通知、批量合并与断线重连补读（模拟 STOMP + 模拟接口）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'notifications-b06-20261130.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 45_000,
  use: {
    baseURL: 'http://127.0.0.1:5237',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5237 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5237',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
