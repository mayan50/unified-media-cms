import { defineConfig, devices } from '@playwright/test';

/** B09 文件全选上限 + B10 设置保存与恢复反馈（全模拟 API）。 */
export default defineConfig({
  testDir: '..',
  testMatch: ['file-selection-b09-20261129.spec.ts', 'settings-feedback-b10-20261129.spec.ts'],
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 40_000,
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
