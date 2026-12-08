import { defineConfig, devices } from '@playwright/test';

/** B08 通用存储节点起始目录：显式路径 > 有效记忆 > 节点默认；窄屏、慢响应与读失败复验（全模拟 API）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'storage-start-directory-b08-20261130.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 45_000,
  use: {
    baseURL: 'http://127.0.0.1:5240',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5240 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5240',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
