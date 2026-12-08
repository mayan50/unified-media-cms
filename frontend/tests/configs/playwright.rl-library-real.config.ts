import { defineConfig, devices } from '@playwright/test'

const baseURL = process.env.RL_FRONTEND
if (!baseURL) throw new Error('Run scripts/acceptance/resource-library-e2e.sh to start the isolated services.')

export default defineConfig({
  testDir: '..',
  testMatch: ['rl-library-real-flow.spec.ts', 'd01-drop-organize-real.spec.ts'],
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 180_000,
  use: { baseURL, channel: 'chrome', actionTimeout: 12_000, trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
