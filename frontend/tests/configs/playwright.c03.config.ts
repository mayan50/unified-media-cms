import { defineConfig, devices } from '@playwright/test'

/** C03 作品详情「文件与版本」：版本/文件/库组集中入口的真实页面行为（全模拟 API）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'asset-files-versions-c03-20261130.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 45_000,
  use: {
    baseURL: 'http://127.0.0.1:5241',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5241 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5241',
    reuseExistingServer: false,
    timeout: 90_000,
  },
})
