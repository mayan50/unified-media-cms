import { test, expect, Page } from '@playwright/test';

let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => {
  pageErrors = [];
  page.on('pageerror', err => pageErrors.push(err.message));
});

// 获取一个有数据的资产ID
const BASE = 'http://localhost:5173';

test('资产详情 - 所有tab切换', async ({ page }) => {
  // 用 API 找一个有标题的 BOOK
  const assets: any[] = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/assets/summaries');
    return res.json();
  });
  const book = assets.find((a: any) => a.mediaType === 'BOOK' && a.title && a.title !== '测试小说');
  if (!book) { console.log('No suitable book found'); return; }
  
  console.log(`Testing: ${book.title}`);
  await page.goto(`${BASE}/asset/${book.id}`);
  await page.waitForTimeout(3000);
  
  // 点击各个 tab
  const tabs = ['作品概述', '章节', '书评', '资产元数据'];
  for (const tab of tabs) {
    const tabBtn = page.locator(`button:has-text("${tab}"), [role="tab"]:has-text("${tab}")`);
    if (await tabBtn.count() > 0) {
      await tabBtn.first().click();
      await page.waitForTimeout(1000);
      
      const bodyText = await page.locator('body').innerText();
      console.log(`[Tab: ${tab}] Page errors: ${pageErrors.length}`);
      if (pageErrors.length > 0) {
        console.log(`[Tab: ${tab}] ERRORS: ${pageErrors.join('\n')}`);
      }
    } else {
      console.log(`[Tab: ${tab}] Not found`);
    }
  }
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

test('资产详情 - AI分析按钮', async ({ page }) => {
  const assets: any[] = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/assets/summaries');
    return res.json();
  });
  const book = assets.find((a: any) => a.mediaType === 'BOOK' && a.title && a.title !== '测试小说');
  if (!book) return;
  
  await page.goto(`${BASE}/asset/${book.id}`);
  await page.waitForTimeout(3000);
  
  const aiBtn = page.locator('button:has-text("AI 分析"), button:has-text("AI")');
  if (await aiBtn.count() > 0) {
    await aiBtn.first().click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[AI Analyze] Body: ${bodyText.substring(0, 500)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[AI Analyze] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

test('资产详情 - 想看/标记已读按钮', async ({ page }) => {
  const assets: any[] = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/assets/summaries');
    return res.json();
  });
  const book = assets.find((a: any) => a.mediaType === 'BOOK' && a.title && a.title !== '测试小说');
  if (!book) return;
  
  await page.goto(`${BASE}/asset/${book.id}`);
  await page.waitForTimeout(3000);
  
  // 点击"想看"
  const wantBtn = page.locator('button:has-text("想看")');
  if (await wantBtn.count() > 0) {
    await wantBtn.first().click();
    await page.waitForTimeout(1000);
    console.log(`[Want] Clicked. Errors: ${pageErrors.length}`);
  }
  
  // 点击"标记已读"
  const readBtn = page.locator('button:has-text("标记已读")');
  if (await readBtn.count() > 0) {
    await readBtn.first().click();
    await page.waitForTimeout(1000);
    console.log(`[Read] Clicked. Errors: ${pageErrors.length}`);
  }
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

test('资产详情 - 物料管理tab', async ({ page }) => {
  const assets: any[] = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/assets/summaries');
    return res.json();
  });
  const book = assets.find((a: any) => a.mediaType === 'BOOK' && a.title && a.title !== '测试小说');
  if (!book) return;
  
  await page.goto(`${BASE}/asset/${book.id}`);
  await page.waitForTimeout(3000);
  
  // 点击物料管理
  const materialBtn = page.locator('button:has-text("物料管理")');
  if (await materialBtn.count() > 0) {
    await materialBtn.first().click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Material] Body: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Material] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});
