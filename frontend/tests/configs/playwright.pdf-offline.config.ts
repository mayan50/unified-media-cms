import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: '..',
  testMatch: 'pdf-offline-wasm.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  use: { baseURL: 'http://127.0.0.1:5209', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --host 127.0.0.1 --port 5209 --strictPort',
    url: 'http://127.0.0.1:5209',
    reuseExistingServer: false,
    timeout: 60_000,
  },
})
