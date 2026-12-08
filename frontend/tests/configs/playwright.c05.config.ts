import { defineConfig, devices } from '@playwright/test'

/** C05 EPUB/TXT 书内搜索：真实适配器＋受控正文/EPUB 夹具（正式阅读路由，全模拟 API）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'reader-search-c05-20261130.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 60_000,
  use: {
    baseURL: 'http://127.0.0.1:5244',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5244 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5244',
    reuseExistingServer: false,
    timeout: 90_000,
  },
})
