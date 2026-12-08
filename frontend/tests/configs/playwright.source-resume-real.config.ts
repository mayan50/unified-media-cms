import { defineConfig, devices } from '@playwright/test';

/** 真实 Spring/PG 隔离夹具下的裁决续跑端到端回归（由 SourceArbitrationClosedLoopIntegrationTest 拉起）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'source-resume-real.spec.ts',
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 55_000,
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
    timeout: 30_000,
  },
});
