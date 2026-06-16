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

// ====== 分类与标签页面 - 测试创建/编辑 ======
test('分类与标签 - 创建分类', async ({ page }) => {
  await page.goto(`${BASE}/settings/categories-tags`);
  await page.waitForTimeout(3000);
  
  // 点击创建分类按钮
  const createBtn = page.locator('button:has-text("创建")').first();
  if (await createBtn.count() > 0) {
    await createBtn.click();
    await page.waitForTimeout(2000);
    
    const dialogContent = await page.evaluate(() => {
      const dialog = document.querySelector('.v-dialog, [role="dialog"]');
      return dialog ? dialog.textContent?.trim().substring(0, 300) : 'No dialog';
    });
    console.log(`[Create Category] Dialog: ${dialogContent}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Create Category] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 存储路由 - 创建规则 ======
test('存储路由 - 创建规则', async ({ page }) => {
  await page.goto(`${BASE}/settings/routing`);
  await page.waitForTimeout(3000);
  
  const createBtn = page.locator('button:has-text("新建规则")');
  if (await createBtn.count() > 0) {
    await createBtn.click();
    await page.waitForTimeout(2000);
    
    const dialogContent = await page.evaluate(() => {
      const dialog = document.querySelector('.v-dialog, [role="dialog"]');
      return dialog ? dialog.textContent?.trim().substring(0, 500) : 'No dialog';
    });
    console.log(`[Create Routing] Dialog: ${dialogContent}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Create Routing] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== LLM 配置页面 - 保存配置 ======
test('LLM 配置 - 查看和交互', async ({ page }) => {
  await page.goto(`${BASE}/settings/llm`);
  await page.waitForTimeout(3000);
  
  // 查看当前 LLM 配置
  const config = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/settings/llm');
    return res.json();
  });
  console.log(`[LLM Config] Current config: ${JSON.stringify(config)}`);
  
  // 试试切换提供商
  const providerSelect = page.locator('.v-select').first();
  if (await providerSelect.count() > 0) {
    await providerSelect.click();
    await page.waitForTimeout(1000);
    
    const options = await page.evaluate(() => {
      const items = document.querySelectorAll('.v-list-item');
      return Array.from(items).map(i => i.textContent?.trim() || '').slice(0, 5);
    });
    console.log(`[LLM Config] Provider options: ${JSON.stringify(options)}`);
  }
  
  if (pageErrors.length > 0) {
    console.log(`[LLM Config] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
});

// ====== 节点插件管理 - 扫描按钮 ======
test('节点插件管理 - 扫描并热重载', async ({ page }) => {
  await page.goto(`${BASE}/settings/plugins`);
  await page.waitForTimeout(3000);
  
  const scanBtn = page.locator('button:has-text("扫描并热重载")');
  if (await scanBtn.count() > 0) {
    await scanBtn.click();
    await page.waitForTimeout(3000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Plugins Scan] After scan: ${bodyText.substring(0, 500)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Plugins Scan] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 作业列表 - 筛选和搜索 ======
test('作业看板 - 筛选测试', async ({ page }) => {
  await page.goto(`${BASE}/workshop/pipeline/jobs`);
  await page.waitForTimeout(3000);
  
  // 看看有没有筛选器
  const selects = await page.locator('.v-select, select').all();
  console.log(`[Jobs Filter] Select count: ${selects.length}`);
  
  // 看看搜索框
  const searchInputs = await page.locator('input[type="text"], input[type="search"]').all();
  console.log(`[Jobs Filter] Search inputs: ${searchInputs.length}`);
  
  // 看看有没有状态筛选
  const statusBtns = await page.locator('button:has-text("成功"), button:has-text("失败"), button:has-text("待执行")').all();
  console.log(`[Jobs Filter] Status buttons: ${statusBtns.length}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Jobs Filter] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
});

// ====== 模板编辑器 - 编辑已有模板 ======
test('模板编辑器 - 编辑E2E测试模板', async ({ page }) => {
  // 点击 E2E测试模板 卡片
  await page.goto(`${BASE}/workshop/templates`);
  await page.waitForTimeout(3000);
  
  const e2eTemplate = page.locator('text=E2E测试模板').first();
  if (await e2eTemplate.count() > 0) {
    await e2eTemplate.click();
    await page.waitForTimeout(3000);
    
    const url = page.url();
    console.log(`[Template Edit] URL: ${url}`);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Template Edit] Body: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Template Edit] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
    
    // 看看有没有流程图
    const flowCanvas = await page.locator('[class*="flow"], [class*="canvas"], [class*="diagram"], svg, canvas').all();
    console.log(`[Template Edit] Flow canvas elements: ${flowCanvas.length}`);
  }
});

// ====== 任务列表页面 ======
test('任务列表 - 交互测试', async ({ page }) => {
  await page.goto(`${BASE}/workshop/pipeline/tasks`);
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Task List] Body: ${bodyText.substring(0, 500)}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Task List] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
  
  // 尝试点击任务卡片
  const taskCards = page.locator('[class*="task-card"], [class*="page-card"]');
  const cardCount = await taskCards.count();
  console.log(`[Task List] Task cards: ${cardCount}`);
  
  if (cardCount > 0) {
    await taskCards.first().click();
    await page.waitForTimeout(3000);
    
    const url = page.url();
    console.log(`[Task Detail] URL: ${url}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Task Detail] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});
