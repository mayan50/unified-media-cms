import { defineConfig, devices } from '@playwright/test';

/** B01 整理记录滚动与返回 + B02 警告计数 + B03 读取失败边界（全模拟 API）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'records-experience-b01-b03.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 45_000,
  use: {
    baseURL: 'http://127.0.0.1:5236',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5236 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5236',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
