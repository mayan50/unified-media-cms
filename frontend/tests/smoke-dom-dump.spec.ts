import { test } from '@playwright/test';

const BASE = 'http://localhost:5173';
const errors: string[] = [];

test.beforeEach(async ({ page }) => {
  errors.length = 0;
  page.on('pageerror', err => errors.push(`[PAGE_ERROR] ${err.message}`));
  page.on('console', msg => {
    if (msg.type() === 'error') errors.push(`[CONSOLE_ERROR] ${msg.text()}`);
  });
});

function dumpErrors() {
  if (errors.length > 0) {
    console.log(`  ⚠️ ERRORS (${errors.length}):`);
    errors.forEach(e => console.log(`    ${e}`));
  } else {
    console.log(`  ✅ No errors`);
  }
}

// ─── 1. Library 首页 ───
test('Library 首页', async ({ page }) => {
  await page.goto(BASE);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  
  const body = await page.locator('body').innerText();
  console.log(`\n=== Library 首页 ===`);
  console.log(`  Body text (first 500): ${body.substring(0, 500)}`);
  
  // 找所有按钮
  const buttons = page.locator('button:visible');
  const btnCount = await buttons.count();
  console.log(`  Buttons count: ${btnCount}`);
  for (let i = 0; i < Math.min(btnCount, 20); i++) {
    const text = await buttons.nth(i).textContent().catch(() => '');
    const aria = await buttons.nth(i).getAttribute('aria-label').catch(() => '');
    console.log(`    [${i}] text="${text?.trim()}" aria="${aria}"`);
  }
  
  // 找卡片/列表项
  const cards = page.locator('.v-card, .v-list-item, table tbody tr');
  const cardCount = await cards.count();
  console.log(`  Cards/rows count: ${cardCount}`);
  dumpErrors();
});

// ─── 2. Settings — 存储 ───
test('Settings 存储', async ({ page }) => {
  await page.goto(BASE + '/settings/storage');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  
  const body = await page.locator('body').innerText();
  console.log(`\n=== Settings 存储 ===`);
  console.log(`  Body text (first 500): ${body.substring(0, 500)}`);
  
  const buttons = page.locator('button:visible');
  const btnCount = await buttons.count();
  console.log(`  Buttons count: ${btnCount}`);
  for (let i = 0; i < Math.min(btnCount, 20); i++) {
    const text = await buttons.nth(i).textContent().catch(() => '');
    const aria = await buttons.nth(i).getAttribute('aria-label').catch(() => '');
    console.log(`    [${i}] text="${text?.trim()}" aria="${aria}"`);
  }
  
  // 找表格/卡片内容
  const rows = page.locator('table tbody tr, .v-data-table__tr');
  const rowCount = await rows.count();
  console.log(`  Table rows: ${rowCount}`);
  if (rowCount > 0) {
    for (let i = 0; i < Math.min(rowCount, 10); i++) {
      const text = await rows.nth(i).textContent().catch(() => '');
      console.log(`    Row[${i}]: ${text?.trim().substring(0, 100)}`);
    }
  }
  dumpErrors();
});

// ─── 3. Settings — 节点插件管理 ───
test('Settings 节点插件管理', async ({ page }) => {
  await page.goto(BASE + '/settings/nodes');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  
  const body = await page.locator('body').innerText();
  console.log(`\n=== Settings 节点插件管理 ===`);
  console.log(`  Body text (first 800): ${body.substring(0, 800)}`);
  
  const buttons = page.locator('button:visible');
  const btnCount = await buttons.count();
  console.log(`  Buttons count: ${btnCount}`);
  for (let i = 0; i < Math.min(btnCount, 10); i++) {
    const text = await buttons.nth(i).textContent().catch(() => '');
    console.log(`    [${i}] text="${text?.trim()}"`);
  }
  dumpErrors();
});

// ─── 4. Settings — LLM ───
test('Settings LLM 配置', async ({ page }) => {
  await page.goto(BASE + '/settings/llm');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  
  const body = await page.locator('body').innerText();
  console.log(`\n=== Settings LLM ===`);
  console.log(`  Body text (first 500): ${body.substring(0, 500)}`);
  
  const selects = page.locator('.v-select, select');
  const selCount = await selects.count();
  console.log(`  Selects count: ${selCount}`);
  
  const inputs = page.locator('input:visible');
  const inpCount = await inputs.count();
  console.log(`  Inputs count: ${inpCount}`);
  dumpErrors();
});

// ─── 5. Workshop 模板 ───
test('Workshop 模板列表', async ({ page }) => {
  await page.goto(BASE + '/workshop/templates');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  
  const body = await page.locator('body').innerText();
  console.log(`\n=== Workshop 模板 ===`);
  console.log(`  Body text (first 800): ${body.substring(0, 800)}`);
  
  const buttons = page.locator('button:visible');
  const btnCount = await buttons.count();
  console.log(`  Buttons count: ${btnCount}`);
  for (let i = 0; i < Math.min(btnCount, 15); i++) {
    const text = await buttons.nth(i).textContent().catch(() => '');
    console.log(`    [${i}] text="${text?.trim()}"`);
  }
  
  // 找模板卡片/行
  const cards = page.locator('.v-card, .v-list-item, table tbody tr');
  const cardCount = await cards.count();
  console.log(`  Cards/rows: ${cardCount}`);
  if (cardCount > 0) {
    for (let i = 0; i < Math.min(cardCount, 10); i++) {
      const text = await cards.nth(i).textContent().catch(() => '');
      console.log(`    [${i}]: ${text?.trim().substring(0, 100)}`);
    }
  }
  dumpErrors();
});

// ─── 6. Workshop 作业 ───
test('Workshop 作业看板', async ({ page }) => {
  await page.goto(BASE + '/workshop/jobs');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  
  const body = await page.locator('body').innerText();
  console.log(`\n=== Workshop 作业 ===`);
  console.log(`  Body text (first 800): ${body.substring(0, 800)}`);
  
  const rows = page.locator('table tbody tr, .v-data-table__tr, .v-card, .v-list-item');
  const rowCount = await rows.count();
  console.log(`  Rows/cards: ${rowCount}`);
  
  // 点进第一个 Job（如果有）
  if (rowCount > 0) {
    const firstRow = rows.first();
    const link = firstRow.locator('a, [role="link"], [role="button"]');
    if (await link.count() > 0) {
      await link.first().click();
    } else {
      await firstRow.click();
    }
    await page.waitForTimeout(2000);
    
    const detailBody = await page.locator('body').innerText();
    console.log(`\n=== Job 详情页 ===`);
    console.log(`  URL: ${page.url()}`);
    console.log(`  Body text (first 800): ${detailBody.substring(0, 800)}`);
    dumpErrors();
  } else {
    console.log(`  No jobs to click`);
  }
});

// ─── 7. 点击每个可见按钮测试 ───
test('逐个点击 Settings 存储节点页面的按钮', async ({ page }) => {
  await page.goto(BASE + '/settings/storage');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  
  const buttons = page.locator('button:visible');
  const btnCount = await buttons.count();
  console.log(`\n=== 点击测试 Settings 存储 ===`);
  
  for (let i = 0; i < btnCount; i++) {
    const text = await buttons.nth(i).textContent().catch(() => '');
    const aria = await buttons.nth(i).getAttribute('aria-label').catch(() => '');
    const label = text?.trim() || aria || `(button ${i})`;
    
    // 跳过导航/菜单按钮，只测功能按钮
    if (!label || label === '' || label === '☰' || label.includes('menu')) continue;
    
    console.log(`  Clicking [${i}]: "${label}"`);
    try {
      await buttons.nth(i).click({ timeout: 3000 });
      await page.waitForTimeout(1000);
      
      // 看有没有弹窗出现
      const dialog = page.locator('.v-dialog:visible, .v-overlay:visible');
      const dialogCount = await dialog.count();
      if (dialogCount > 0) {
        const dialogTitle = await dialog.first().locator('.v-card-title, .v-toolbar-title').textContent().catch(() => '');
        console.log(`    → Dialog opened: "${dialogTitle?.trim()}"`);
        await page.keyboard.press('Escape');
        await page.waitForTimeout(500);
      }
    } catch (e: any) {
      console.log(`    → CLICK FAILED: ${e.message?.substring(0, 100)}`);
    }
  }
  dumpErrors();
});

// ─── 8. 点击 Workshop 模板页按钮 ───
test('逐个点击 Workshop 模板页按钮', async ({ page }) => {
  await page.goto(BASE + '/workshop/templates');
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  
  const buttons = page.locator('button:visible');
  const btnCount = await buttons.count();
  console.log(`\n=== 点击测试 Workshop 模板 ===`);
  
  for (let i = 0; i < btnCount; i++) {
    const text = await buttons.nth(i).textContent().catch(() => '');
    const aria = await buttons.nth(i).getAttribute('aria-label').catch(() => '');
    const label = text?.trim() || aria || `(button ${i})`;
    if (!label || label === '' || label === '☰') continue;
    
    console.log(`  Clicking [${i}]: "${label}"`);
    try {
      await buttons.nth(i).click({ timeout: 3000 });
      await page.waitForTimeout(1000);
      
      const dialog = page.locator('.v-dialog:visible, .v-overlay:visible');
      if (await dialog.count() > 0) {
        const dialogText = await dialog.first().textContent().catch(() => '');
        console.log(`    → Dialog: "${dialogText?.trim().substring(0, 200)}"`);
        await page.keyboard.press('Escape');
        await page.waitForTimeout(500);
      }
    } catch (e: any) {
      console.log(`    → CLICK FAILED: ${e.message?.substring(0, 100)}`);
    }
  }
  dumpErrors();
});
