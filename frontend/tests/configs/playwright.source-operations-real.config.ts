import { defineConfig, devices } from '@playwright/test';

/** 真实 Spring/PG 隔离夹具下的源文件操作与多格式下载回归（由 BookContentLifecycleIntegrationTest 拉起）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'source-operations-real.spec.ts',
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 80_000,
  use: {
    baseURL: 'http://127.0.0.1:5272',
    channel: 'chrome',
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5272 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5272',
    reuseExistingServer: false,
    timeout: 30_000,
  },
});
