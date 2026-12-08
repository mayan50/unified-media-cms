import { defineConfig, devices } from '@playwright/test';

/**
 * DEV-04.2 — Run 运行历史测试专用配置。
 * 使用 Playwright 官方 webServer 启动 Vite preview，测试结束后自动退出。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'run-history.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 30_000,
  use: {
    baseURL: 'http://127.0.0.1:5199',
    trace: 'off',
    channel: 'chrome',
  },
  projects: [
    { name: 'chromium', use: { ...devices['Desktop Chrome'] } },
  ],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5199 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5199',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
