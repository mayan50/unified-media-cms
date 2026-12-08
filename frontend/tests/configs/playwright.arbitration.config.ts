import { defineConfig, devices } from '@playwright/test';

/** 裁决与续跑状态机单元测试回归配置；真实端到端裁决续跑由后端 SourceArbitrationClosedLoopIntegrationTest + playwright.source-resume-real.config.ts 承接。 */
export default defineConfig({
  testDir: '..',
  testMatch: 'source-arbitration.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: 'list',
  timeout: 30_000,
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
});
