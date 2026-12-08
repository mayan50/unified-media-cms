import { defineConfig, devices } from '@playwright/test';

/** 文件管理与目录操作回归配置（模拟 API，覆盖文件列表、目录增删改、面包屑）。 */
export default defineConfig({
  testDir: '..',
  testMatch: ['file-manager.spec.ts', 'directory-operations.spec.ts', 'file-breadcrumb-layout.spec.ts'],
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 30_000,
  use: {
    baseURL: 'http://127.0.0.1:5204',
    channel: 'chrome',
    trace: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    cwd: '../..',
    command: 'node node_modules/vite/bin/vite.js preview --port 5204 --strictPort --host 127.0.0.1',
    url: 'http://127.0.0.1:5204',
    reuseExistingServer: false,
    timeout: 90_000,
  },
});
