import { defineConfig, devices } from '@playwright/test'

/**
 * 任务详情返回入口与 404 说明（2026-11-30 第三项）定向回归。
 * 直接复用本机 5297 开发入口，用例内模拟全部 /api 请求，不读写真实后端或数据。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'task-detail-return-20261130.spec.ts',
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list', timeout: 60_000,
  use: { baseURL: process.env.UMC_DEV_BASE || 'http://127.0.0.1:5297', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
