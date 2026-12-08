import { defineConfig, devices } from '@playwright/test'

/**
 * 运行详情后台刷新（2026-11-30 第四项）定向回归。
 * 直接复用本机 5297 开发入口（前端 Vite dev），用例内用 page.route 模拟全部 /api 请求，
 * 不读写真实后端或数据库；本机 rolldown 原生绑定不可用，故不走 vite preview 构建。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'job-refresh-in-place-20261130.spec.ts',
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list', timeout: 60_000,
  use: { baseURL: process.env.UMC_DEV_BASE || 'http://127.0.0.1:5297', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
