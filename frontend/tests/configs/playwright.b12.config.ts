import { defineConfig, devices } from '@playwright/test'

/** B12 书源体检：来源设置→配置→检查访问/试搜 的命中、未命中、故障分类、标识直达、重试与中英文（全模拟 API）。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'source-health-b12-20261130.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 45_000,
  use: {
    baseURL: 'http://127.0.0.1:5242',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5242 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5242',
    reuseExistingServer: false,
    timeout: 90_000,
  },
})
