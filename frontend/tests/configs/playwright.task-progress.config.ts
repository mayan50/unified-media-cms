import { defineConfig, devices } from '@playwright/test'

/**
 * 整理运行进度反馈（2026-12-01）定向回归。
 * 直接复用本机 5297 开发入口；用例内用受控响应模拟全部 /api 请求，
 * 不读写真实后端或数据库（本机 rolldown 原生绑定不可用，故不走 vite preview 构建）。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'task-progress-feedback-20261201.spec.ts',
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list', timeout: 60_000,
  use: { baseURL: process.env.UMC_DEV_BASE || 'http://127.0.0.1:5297', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
