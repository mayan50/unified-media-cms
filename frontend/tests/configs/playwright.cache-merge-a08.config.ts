import { defineConfig, devices } from '@playwright/test'

/** A08 缓存入口合并收尾的定向回归，独立端口避免与既有缓存套件抢端口。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'cache-merge-a08-20261129.spec.ts',
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list',
  use: { baseURL: 'http://127.0.0.1:5235', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --host 127.0.0.1 --port 5235 --strictPort',
    url: 'http://127.0.0.1:5235', reuseExistingServer: false, timeout: 120_000,
  },
})
