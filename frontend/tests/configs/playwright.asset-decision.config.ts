import { defineConfig, devices } from '@playwright/test';

/**
 * PLUGIN-01C — 通用资产裁决测试专用配置。
 * 使用 Playwright 官方 webServer 启动 Vite preview，测试结束后自动退出。
 * 全部 API 通过 page.route() 模拟，不需要后端/数据库。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'asset-decision.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 30_000,
  use: {
    // Optional installed-browser selection; default remains Playwright Chromium.
    channel: process.env.PLAYWRIGHT_BROWSER_CHANNEL,
    baseURL: 'http://127.0.0.1:5201',
    trace: 'off',
  },
  projects: [
    { name: 'chromium', use: { ...devices['Desktop Chrome'] } },
  ],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5201 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5201',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
