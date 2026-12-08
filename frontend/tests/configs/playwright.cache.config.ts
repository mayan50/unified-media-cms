import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: '..',
  testMatch: process.env.CACHE_TEST_METADATA === '1' ? 'metadata-cache-real-flow.spec.ts' : process.env.CACHE_REAL_BACKEND ? 'cache-real-flow.spec.ts' : ['cache-pages.spec.ts', 'novel-organizer.spec.ts'],
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list',
  use: { baseURL: 'http://127.0.0.1:5203', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --host 127.0.0.1 --port 5203 --strictPort',
    url: 'http://127.0.0.1:5203', reuseExistingServer: false, timeout: 120_000,
    env: process.env.CACHE_REAL_BACKEND ? {
      GRAPH01C_BACKEND: process.env.CACHE_REAL_BACKEND,
      GRAPH01C_WS: process.env.CACHE_REAL_BACKEND.replace(/^http/, 'ws'),
    } : {},
  },
})
