import { test, expect, Page } from '@playwright/test';

let pageErrors: string[] = [];
let consoleErrors: string[] = [];
test.beforeEach(async ({ page }) => {
  pageErrors = [];
  consoleErrors = [];
  page.on('console', msg => { if (msg.type() === 'error') consoleErrors.push(msg.text()); });
  page.on('pageerror', err => pageErrors.push(err.message));
});

const BASE = 'http://localhost:5173';

// ====== Step 3: 创建新模板 ======
test('Step 3: 创建新模板 - WebDAV→ChapterParser→BookTextAnalyzer→ArchiveNode', async ({ page }) => {
  await page.goto(`${BASE}/workshop/templates`);
  await page.waitForTimeout(3000);
  
  // 点击新建模板
  await page.locator('button:has-text("新建模板")').click();
  await page.waitForTimeout(3000);
  
  // 验证编辑器加载
  const bodyText = await page.locator('body').innerText();
  console.log(`[Step 3] Editor loaded: ${bodyText.includes('检查流程')}`);
  console.log(`[Step 3] Has node palette: ${bodyText.includes('节点组件')}`);
  console.log(`[Step 3] Has save button: ${bodyText.includes('保存并部署')}`);
  
  // 检查节点组件列表中有多少可用节点
  const nodeCount = await page.evaluate(() => {
    const nodes = document.querySelectorAll('.cat-node, [class*="node-item"], [draggable="true"]');
    return nodes.length;
  });
  console.log(`[Step 3] Draggable nodes: ${nodeCount}`);
  
  // 验证节点分类
  expect(bodyText.includes('数据处理'), 'Should have 数据处理 category').toBeTruthy();
  expect(bodyText.includes('数据输出'), 'Should have 数据输出 category').toBeTruthy();
  expect(bodyText.includes('流程控制'), 'Should have 流程控制 category').toBeTruthy();
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

// ====== Step 4: 创建作业 ======
test('Step 4: 创建作业弹窗测试', async ({ page }) => {
  await page.goto(`${BASE}/workshop/pipeline/jobs`);
  await page.waitForTimeout(3000);
  
  // 应该显示空作业列表
  const bodyText = await page.locator('body').innerText();
  console.log(`[Step 4] Job board: ${bodyText.substring(0, 300)}`);
  
  // 点击创建作业
  const createBtn = page.locator('button:has-text("创建作业")');
  if (await createBtn.count() > 0) {
    await createBtn.click();
    await page.waitForTimeout(2000);
    
    const dialogContent = await page.evaluate(() => {
      const dialog = document.querySelector('.v-dialog, [role="dialog"]');
      return dialog ? dialog.textContent?.trim().substring(0, 500) : 'No dialog';
    });
    console.log(`[Step 4] Create job dialog: ${dialogContent}`);
  }
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

// ====== Step 5: Library 空状态 ======
test('Step 5: Library 空状态', async ({ page }) => {
  await page.goto(`${BASE}/`);
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Step 5] Library: ${bodyText.substring(0, 300)}`);
  
  // 应该是空的或显示无资产
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

// ====== Step 6: 所有页面无报错 ======
const routes = [
  '/',
  '/settings/storage',
  '/settings/routing',
  '/settings/llm',
  '/settings/categories-tags',
  '/settings/plugins',
  '/settings/ops',
  '/workshop/templates',
  '/workshop/pipeline/jobs',
  '/workshop/pipeline/tasks',
];

for (const route of routes) {
  test(`页面无报错 ${route}`, async ({ page }) => {
    await page.goto(`${BASE}${route}`);
    await page.waitForTimeout(3000);
    expect(pageErrors.length, `${route} page errors: ${pageErrors.join('; ')}`).toBe(0);
  });
}
