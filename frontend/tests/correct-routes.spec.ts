import { test, expect, Page } from '@playwright/test';

let pageErrors: string[] = [];
let consoleErrors: string[] = [];

test.beforeEach(async ({ page }) => {
  consoleErrors = [];
  pageErrors = [];
  page.on('console', msg => { if (msg.type() === 'error') consoleErrors.push(msg.text()); });
  page.on('pageerror', err => pageErrors.push(err.message));
});

const BASE = 'http://localhost:5173';

// 修正后的路由列表
const routes = [
  { path: '/', name: 'Library首页', expectContent: true },
  { path: '/settings/storage', name: '存储节点', expectContent: true },
  { path: '/settings/routing', name: '存储路由', expectContent: true },
  { path: '/settings/llm', name: 'LLM配置', expectContent: true },
  { path: '/settings/categories-tags', name: '分类与标签', expectContent: true },
  { path: '/settings/plugins', name: '节点插件管理', expectContent: true },
  { path: '/settings/ops', name: '运维任务', expectContent: true },
  { path: '/workshop/templates', name: '模板编排', expectContent: true },
  { path: '/workshop/pipeline/jobs', name: '作业看板', expectContent: true },
  { path: '/workshop/pipeline/tasks', name: '任务记录', expectContent: true },
];

for (const route of routes) {
  test(`路由 ${route.name} (${route.path})`, async ({ page }) => {
    await page.goto(`${BASE}${route.path}`);
    await page.waitForTimeout(3000);
    
    const bodyText = await page.locator('body').innerText();
    const mainHtml = await page.evaluate(() => {
      const app = document.querySelector('#app');
      return app ? app.innerHTML.length : 0;
    });
    
    const hasContent = bodyText.trim().length > 30;
    console.log(`[${route.name}] bodyLen=${bodyText.length} htmlLen=${mainHtml} hasContent=${hasContent}`);
    console.log(`[${route.name}] Preview: ${bodyText.substring(0, 400)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[${route.name}] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
    if (consoleErrors.length > 0) {
      // 过滤掉一些常见的无关错误
      const realErrors = consoleErrors.filter(e => !e.includes('favicon') && !e.includes('DevTools'));
      if (realErrors.length > 0) {
        console.log(`[${route.name}] CONSOLE ERRORS: ${realErrors.join('\n')}`);
      }
    }
    
    if (route.expectContent) {
      expect(hasContent, `${route.name} 页面不应白屏`).toBeTruthy();
    }
    expect(pageErrors.length, `${route.name} 有页面错误: ${pageErrors.join('; ')}`).toBe(0);
  });
}

// ====== 作业详情页 ======
test('作业详情 - 正确路由', async ({ page }) => {
  await page.goto(`${BASE}/workshop/pipeline/jobs`);
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Job Board] Body: ${bodyText.substring(0, 800)}`);
  
  // 找作业卡片或行
  const jobItems = await page.locator('[class*="job"], [class*="card"], [class*="item"], table tr').all();
  console.log(`[Job Board] Items count: ${jobItems.length}`);
  
  // 看看有没有可点击的作业
  const links = await page.locator('a[href*="pipeline/jobs/"]').all();
  console.log(`[Job Board] Job detail links: ${links.length}`);
  
  if (links.length > 0) {
    await links[0].click();
    await page.waitForTimeout(3000);
    
    const detailText = await page.locator('body').innerText();
    console.log(`[Job Detail] Body: ${detailText.substring(0, 800)}`);
    expect(pageErrors.length, `Job detail page errors: ${pageErrors.join('; ')}`).toBe(0);
  }
});

// ====== 资产详情 - 正确路由 ======
test('资产详情 - 正确路由', async ({ page }) => {
  await page.goto(`${BASE}/`);
  await page.waitForTimeout(3000);
  
  // 找资产卡片或链接
  const assetLinks = await page.locator('a[href*="/asset/"]').all();
  console.log(`[Asset Links] Count: ${assetLinks.length}`);
  
  if (assetLinks.length > 0) {
    const href = await assetLinks[0].getAttribute('href');
    console.log(`[Asset Links] First link href: ${href}`);
    
    await assetLinks[0].click();
    await page.waitForTimeout(3000);
    
    const detailText = await page.locator('body').innerText();
    console.log(`[Asset Detail] Body: ${detailText.substring(0, 800)}`);
    expect(pageErrors.length, `Asset detail page errors: ${pageErrors.join('; ')}`).toBe(0);
  } else {
    console.log('[Asset Links] No asset links found - checking page structure');
    const bodyText = await page.locator('body').innerText();
    console.log(`[Library] Body: ${bodyText.substring(0, 500)}`);
  }
});
