import { defineConfig, devices } from '@playwright/test';

/**
 * DEV-05 — NodeAttempt 节点执行历史测试专用配置。
 * 使用 Playwright 官方 webServer 启动 Vite preview，测试结束后自动退出。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'node-attempt.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 30_000,
  use: {
    baseURL: 'http://127.0.0.1:5200',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [
    { name: 'chromium', use: { ...devices['Desktop Chrome'] } },
  ],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5200 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5200',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
