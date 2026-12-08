import { defineConfig, devices } from '@playwright/test'

/**
 * 重新处理弹窗的纠正归档交互（2026-12-01）定向回归。
 * 直接复用本机 5297 开发入口；用例内用受控响应模拟全部 /api 请求。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'reprocess-correct-20261201.spec.ts',
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list', timeout: 60_000,
  use: { baseURL: process.env.UMC_DEV_BASE || 'http://127.0.0.1:5297', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
