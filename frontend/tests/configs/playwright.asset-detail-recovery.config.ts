import { defineConfig, devices } from '@playwright/test'

/**
 * 作品详情两处就地恢复（2026-12-01）定向回归。
 * 作品详情走本机 5297 与真实 18106 数据；移除被拒、详情重读失败、搜索/采用用受控响应替换。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'asset-detail-recovery-20261201.spec.ts',
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list', timeout: 90_000,
  use: { baseURL: process.env.UMC_DEV_BASE || 'http://127.0.0.1:5297', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
