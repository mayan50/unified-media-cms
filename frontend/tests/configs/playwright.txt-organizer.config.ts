import { defineConfig, devices } from '@playwright/test';

/** 整理弹窗（目录递归预览、冻结范围与提交）前端回归配置；真实 TXT 端到端闭环由后端 Stage1And2IsolatedPostgresIntegrationTest 承接。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'organizer-directory-preview.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 30_000,
  use: {
    baseURL: 'http://127.0.0.1:5206',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5206 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5206',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
