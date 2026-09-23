import { test, expect } from '@playwright/test';

const BASE = 'http://localhost:5173';
const errors: string[] = [];

test.beforeEach(async ({ page }) => {
  errors.length = 0;
  page.on('pageerror', err => {
    errors.push(`[PAGE_ERROR] ${err.message}`);
  });
  page.on('console', msg => {
    if (msg.type() === 'error') {
      errors.push(`[CONSOLE_ERROR] ${msg.text()}`);
    }
  });
});

test.afterEach(async () => {
  if (errors.length > 0) {
    console.log(`\n=== ERRORS on this test ===`);
    errors.forEach(e => console.log(e));
  }
});

// ─── 1. 首页 / Library ───
test('Library 页面加载无报错', async ({ page }) => {
  await page.goto(BASE);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  console.log(`[Library] errors: ${errors.length}`);
  // 截图留档
  await page.screenshot({ path: '/tmp/smoke-library.png', fullPage: true });
});

// ─── 2. 设置页 ───
test('Settings — 存储节点页面', async ({ page }) => {
  await page.goto(BASE + '/settings/storage');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  await page.screenshot({ path: '/tmp/smoke-settings-storage.png', fullPage: true });
  console.log(`[Settings-Storage] errors: ${errors.length}`);
  
  // 列出当前所有存储节点
  const rows = page.locator('table tbody tr, .v-data-table tbody tr, .v-card');
  const rowCount = await rows.count();
  console.log(`[Settings-Storage] rows/cards count: ${rowCount}`);
});

test('Settings — 节点插件管理页面', async ({ page }) => {
  await page.goto(BASE + '/settings/nodes');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  await page.screenshot({ path: '/tmp/smoke-settings-nodes.png', fullPage: true });
  console.log(`[Settings-Nodes] errors: ${errors.length}`);
  
  // 检查有没有内容
  const body = await page.locator('body').textContent();
  const hasContent = body && body.trim().length > 50;
  console.log(`[Settings-Nodes] has content: ${hasContent}, body length: ${body?.length}`);
});

test('Settings — LLM 配置页面', async ({ page }) => {
  await page.goto(BASE + '/settings/llm');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  await page.screenshot({ path: '/tmp/smoke-settings-llm.png', fullPage: true });
  console.log(`[Settings-LLM] errors: ${errors.length}`);
});

// ─── 3. Workshop — 模板页面 ───
test('Workshop — 模板列表', async ({ page }) => {
  await page.goto(BASE + '/workshop/templates');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  await page.screenshot({ path: '/tmp/smoke-workshop-templates.png', fullPage: true });
  console.log(`[Workshop-Templates] errors: ${errors.length}`);
});

// ─── 4. Workshop — 作业看板 ───
test('Workshop — 作业看板', async ({ page }) => {
  await page.goto(BASE + '/workshop/jobs');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  await page.screenshot({ path: '/tmp/smoke-workshop-jobs.png', fullPage: true });
  console.log(`[Workshop-Jobs] errors: ${errors.length}`);
  
  // 点进第一个 Job 看详情
  const firstJob = page.locator('table tbody tr, .v-card, .v-list-item').first();
  if (await firstJob.count() > 0) {
    await firstJob.click();
    await page.waitForTimeout(2000);
    await page.screenshot({ path: '/tmp/smoke-workshop-job-detail.png', fullPage: true });
    console.log(`[Workshop-Job-Detail] errors after clicking job: ${errors.length}`);
  } else {
    console.log('[Workshop-Jobs] No jobs found to click');
  }
});

// ─── 5. Library — 资产详情 ───
test('Library — 资产详情页', async ({ page }) => {
  await page.goto(BASE);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  
  // 找第一个资产卡片/行点击
  const firstAsset = page.locator('.v-card, table tbody tr, .asset-card').first();
  if (await firstAsset.count() > 0) {
    await firstAsset.click();
    await page.waitForTimeout(2000);
    await page.screenshot({ path: '/tmp/smoke-library-asset-detail.png', fullPage: true });
    console.log(`[Library-Asset-Detail] errors: ${errors.length}`);
  } else {
    console.log('[Library] No assets found to click');
  }
});
