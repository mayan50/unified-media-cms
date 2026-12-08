import { defineConfig, devices } from '@playwright/test'

/**
 * 书库工具栏与缓存管理内容列（2026-11-30 第一、二项）定向回归。
 * 直接复用本机 5297 开发入口，用例内模拟全部 /api 请求。
 */
export default defineConfig({
  testDir: '..',
  testMatch: 'library-cache-toolbar-20261130.spec.ts',
  fullyParallel: false, workers: 1, retries: 0, reporter: 'list', timeout: 60_000,
  use: { baseURL: process.env.UMC_DEV_BASE || 'http://127.0.0.1:5297', channel: 'chrome', trace: 'retain-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
