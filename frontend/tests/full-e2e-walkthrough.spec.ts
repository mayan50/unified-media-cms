/**
 * 全流程 E2E 测试 - 逐页面点击、逐按钮测试
 * 不使用图片，用 DOM 文本内容验证
 */
import { test, expect, Page } from '@playwright/test';

let consoleErrors: string[] = [];
let pageErrors: string[] = [];

// 每个测试前清空错误
test.beforeEach(async ({ page }) => {
  consoleErrors = [];
  pageErrors = [];
  page.on('console', msg => {
    if (msg.type() === 'error') {
      consoleErrors.push(msg.text());
    }
  });
  page.on('pageerror', err => {
    pageErrors.push(err.message);
  });
});

// 每个测试后检查是否有报错
test.afterEach(async ({}, testInfo) => {
  if (consoleErrors.length > 0) {
    console.log(`[${testInfo.title}] Console Errors: ${JSON.stringify(consoleErrors)}`);
  }
  if (pageErrors.length > 0) {
    console.log(`[${testInfo.title}] Page Errors: ${JSON.stringify(pageErrors)}`);
  }
});

// ====== 1. Library 页面 ======
test('Library - 资产列表加载', async ({ page }) => {
  await page.goto('http://localhost:5173/');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Library] Body text preview: ${bodyText.substring(0, 500)}`);
  
  // 检查有无错误提示
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  
  // 应该有内容，不应该是空白
  expect(bodyText.length, '页面不应该为空').toBeGreaterThan(50);
});

test('Library - 点击侧边栏菜单项', async ({ page }) => {
  await page.goto('http://localhost:5173/');
  await page.waitForTimeout(2000);
  
  // 获取所有侧边栏链接
  const sidebarLinks = await page.locator('nav a, aside a, .sidebar a, [class*="sidebar"] a, [class*="menu"] a').all();
  console.log(`[Library] Sidebar links count: ${sidebarLinks.length}`);
  
  for (let i = 0; i < sidebarLinks.length; i++) {
    const text = await sidebarLinks[i].innerText().catch(() => '');
    const href = await sidebarLinks[i].getAttribute('href').catch(() => '');
    console.log(`  Link ${i}: text="${text.trim()}" href="${href}"`);
  }
});

// ====== 2. Settings - 存储节点 ======
test('Settings 存储节点 - 列表加载', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Storage] Body text preview: ${bodyText.substring(0, 800)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  
  // 查找表格行或卡片
  const rows = await page.locator('table tr, [class*="card"], [class*="item"], [class*="row"]').all();
  console.log(`[Storage] Table rows/cards count: ${rows.length}`);
});

test('Settings 存储节点 - 点击新建按钮', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(2000);
  
  // 查找新建/添加按钮
  const addBtn = page.locator('button:has-text("新建"), button:has-text("添加"), button:has-text("创建"), button:has-text("Add"), button:has-text("Create"), [class*="add"], [class*="create"]').first();
  const btnCount = await addBtn.count();
  
  if (btnCount > 0) {
    await addBtn.click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Storage Add] After click add button: ${bodyText.substring(0, 800)}`);
    expect(pageErrors.length, `Page errors after clicking add: ${pageErrors.join('; ')}`).toBe(0);
  } else {
    console.log('[Storage Add] No add button found');
    // 看看有什么按钮
    const allBtns = await page.locator('button').all();
    for (const btn of allBtns) {
      const text = await btn.innerText().catch(() => '');
      console.log(`  Button: "${text.trim()}"`);
    }
  }
});

test('Settings 存储节点 - 点击已有节点查看详情', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  // 查找可点击的节点项
  const clickableItems = await page.locator('table tr a, [class*="card"] a, [class*="item"][role="button"], [class*="node-item"], a[href*="storage"]').all();
  console.log(`[Storage Detail] Clickable items: ${clickableItems.length}`);
  
  if (clickableItems.length > 0) {
    await clickableItems[0].click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Storage Detail] After click: ${bodyText.substring(0, 800)}`);
    expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  }
});

// ====== 3. Settings - 节点插件管理 ======
test('Settings 节点插件 - 页面加载', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/plugins');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Plugins] Body text: ${bodyText.substring(0, 800)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  expect(bodyText.length, '插件页面不应该为空').toBeGreaterThan(20);
});

// ====== 4. Settings - LLM 配置 ======
test('Settings LLM - 页面加载', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/llm');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[LLM] Body text: ${bodyText.substring(0, 800)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

// ====== 5. Settings - 算力配置 ======
test('Settings 算力配置 - 页面加载', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/compute');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Compute] Body text: ${bodyText.substring(0, 800)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

// ====== 6. Workshop - 模板列表 ======
test('Workshop 模板 - 列表加载', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop');
  await page.waitForTimeout(5000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Workshop] Body text: ${bodyText.substring(0, 800)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

// ====== 7. Workshop - 模板详情/编辑 ======
test('Workshop 模板 - 打开模板编辑器', async ({ page }) => {
  // 先获取模板列表
  const templates = await page.evaluate(async () => {
    const res = await fetch('/api/templates');
    return res.json();
  }).catch(() => []);
  
  console.log(`[Workshop Editor] Templates from API: ${JSON.stringify(templates)?.substring(0, 300)}`);
  
  if (Array.isArray(templates) && templates.length > 0) {
    const templateId = templates[0].id;
    await page.goto(`http://localhost:5173/workshop/${templateId}`);
    await page.waitForTimeout(5000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Workshop Editor] Body text: ${bodyText.substring(0, 800)}`);
    expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  } else {
    console.log('[Workshop Editor] No templates found, skipping');
  }
});

// ====== 8. Jobs - 作业列表 ======
test('Jobs 作业 - 列表加载', async ({ page }) => {
  await page.goto('http://localhost:5173/jobs');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Jobs] Body text: ${bodyText.substring(0, 800)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

test('Jobs 作业 - 点击作业详情', async ({ page }) => {
  // 获取作业列表
  const jobs = await page.evaluate(async () => {
    const res = await fetch('/api/jobs');
    return res.json();
  }).catch(() => []);
  
  console.log(`[Jobs Detail] Jobs from API: ${Array.isArray(jobs) ? jobs.length : 'not array'}`);
  
  if (Array.isArray(jobs) && jobs.length > 0) {
    const jobId = jobs[0].id;
    await page.goto(`http://localhost:5173/jobs/${jobId}`);
    await page.waitForTimeout(3000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Job Detail] Body text: ${bodyText.substring(0, 800)}`);
    expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  } else {
    console.log('[Job Detail] No jobs found');
  }
});

// ====== 9. Library - 资产详情 ======
test('Library 资产 - 点击资产详情', async ({ page }) => {
  // 先获取资产列表
  await page.goto('http://localhost:5173/');
  await page.waitForTimeout(3000);
  
  // 尝试点击第一个资产
  const assetLinks = await page.locator('a[href*="asset"], a[href*="library"], [class*="card"] a, [class*="asset"] a, [class*="item"] a').all();
  console.log(`[Asset Detail] Asset links found: ${assetLinks.length}`);
  
  if (assetLinks.length > 0) {
    await assetLinks[0].click();
    await page.waitForTimeout(3000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Asset Detail] Body text: ${bodyText.substring(0, 800)}`);
    expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  } else {
    // 用 API 直接找资产
    const assets = await page.evaluate(async () => {
      const res = await fetch('/api/assets');
      return res.json();
    }).catch(() => []);
    
    if (Array.isArray(assets) && assets.length > 0) {
      console.log(`[Asset Detail] Found ${assets.length} assets via API, first: ${assets[0].id}`);
      await page.goto(`http://localhost:5173/library/${assets[0].id}`);
      await page.waitForTimeout(3000);
      
      const bodyText = await page.locator('body').innerText();
      console.log(`[Asset Detail] Body text: ${bodyText.substring(0, 800)}`);
      expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
    } else {
      console.log('[Asset Detail] No assets found');
    }
  }
});

// ====== 10. 所有路由遍历 - 确保没有白屏 ======
const routes = [
  { path: '/', name: 'Library首页' },
  { path: '/settings/storage', name: '存储节点' },
  { path: '/settings/plugins', name: '节点插件' },
  { path: '/settings/llm', name: 'LLM配置' },
  { path: '/settings/compute', name: '算力配置' },
  { path: '/workshop', name: '模板列表' },
  { path: '/jobs', name: '作业列表' },
];

for (const route of routes) {
  test(`路由遍历 - ${route.name} (${route.path})`, async ({ page }) => {
    await page.goto(`http://localhost:5173${route.path}`);
    await page.waitForTimeout(3000);
    
    const bodyText = await page.locator('body').innerText();
    const hasContent = bodyText.trim().length > 20;
    
    console.log(`[${route.name}] Has content: ${hasContent}, Length: ${bodyText.length}`);
    console.log(`[${route.name}] Text preview: ${bodyText.substring(0, 300)}`);
    
    expect(hasContent, `${route.name} 页面不应白屏`).toBeTruthy();
    expect(pageErrors.length, `${route.name} page errors: ${pageErrors.join('; ')}`).toBe(0);
  });
}
