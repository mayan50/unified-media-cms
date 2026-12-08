import { defineConfig, devices } from '@playwright/test'
export default defineConfig({
  testDir: '..', testMatch: 'continuous-arbitration-a01-b04-b05.spec.ts',
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list', timeout: 90_000,
  use: { baseURL: 'http://127.0.0.1:5297', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
