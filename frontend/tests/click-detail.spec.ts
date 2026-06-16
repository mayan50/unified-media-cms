import { test, expect, Page } from '@playwright/test';

let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => {
  pageErrors = [];
  page.on('pageerror', err => pageErrors.push(err.message));
});

// ====== 点击作业详情 ======
test('点击作业进入详情页', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/pipeline/jobs');
  await page.waitForTimeout(3000);
  
  // 看看作业卡片的HTML结构
  const jobCardInfo = await page.evaluate(() => {
    // 找所有看起来像作业卡片的元素
    const allElements = document.querySelectorAll('[class*="job"], [class*="card"], [class*="item"]');
    const results: string[] = [];
    allElements.forEach(el => {
      if (el.textContent && el.textContent.trim().length > 5) {
        const tag = el.tagName;
        const classes = el.className;
        const text = el.textContent.trim().substring(0, 100);
        const clickable = el.getAttribute('role') === 'button' || el.tagName === 'A' || el.tagName === 'BUTTON' || el.onclick !== null;
        results.push(`<${tag} class="${classes}" clickable=${clickable}>${text}</${tag}>`);
      }
    });
    return results.slice(0, 20);
  });
  
  console.log('[Job Cards] Structure:');
  jobCardInfo.forEach(i => console.log(`  ${i}`));
  
  // 试试直接点击第一个有作业名的元素
  const firstJob = page.locator('text=WebDAV-蓝汐-最终验证').first();
  if (await firstJob.count() > 0) {
    await firstJob.click();
    await page.waitForTimeout(3000);
    
    const url = page.url();
    const bodyText = await page.locator('body').innerText();
    console.log(`[Job Detail] URL: ${url}`);
    console.log(`[Job Detail] Body: ${bodyText.substring(0, 800)}`);
    console.log(`[Job Detail] Page errors: ${pageErrors.length}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Job Detail] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 点击资产详情 ======
test('点击资产卡片进入详情页', async ({ page }) => {
  await page.goto('http://localhost:5173/');
  await page.waitForTimeout(3000);
  
  // 查看资产卡片结构
  const assetCardInfo = await page.evaluate(() => {
    const allElements = document.querySelectorAll('[class*="asset"], [class*="card"], [class*="item"], [class*="book"]');
    const results: string[] = [];
    allElements.forEach(el => {
      if (el.textContent && el.textContent.trim().length > 3) {
        const tag = el.tagName;
        const classes = el.className?.toString?.() || '';
        const text = el.textContent.trim().substring(0, 80);
        const parent = el.parentElement;
        const parentTag = parent?.tagName || '';
        const parentClasses = parent?.className?.toString?.() || '';
        const href = el.getAttribute('href') || parent?.getAttribute('href') || '';
        results.push(`<${tag} class="${classes}" href="${href}" parent=<${parentTag} class="${parentClasses}">>${text}</${tag}>`);
      }
    });
    return results.slice(0, 25);
  });
  
  console.log('[Asset Cards] Structure:');
  assetCardInfo.forEach(i => console.log(`  ${i}`));
  
  // 试试点击"天之下"（应该是一个存在的资产）
  const assetCard = page.locator('text=天之下').first();
  if (await assetCard.count() > 0) {
    await assetCard.click();
    await page.waitForTimeout(3000);
    
    const url = page.url();
    const bodyText = await page.locator('body').innerText();
    console.log(`[Asset Detail] URL: ${url}`);
    console.log(`[Asset Detail] Body: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Asset Detail] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 模板编辑器 - 点击模板 ======
test('点击模板进入编辑器', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  // 看看模板结构
  const templateInfo = await page.evaluate(() => {
    const items = document.querySelectorAll('[class*="template"], [class*="card"], [class*="item"]');
    const results: string[] = [];
    items.forEach(el => {
      const text = el.textContent?.trim().substring(0, 100) || '';
      if (text.length > 3) {
        results.push(`<${el.tagName} class="${el.className}">${text}</${el.tagName}>`);
      }
    });
    return results.slice(0, 15);
  });
  
  console.log('[Templates] Structure:');
  templateInfo.forEach(i => console.log(`  ${i}`));
  
  // 点击第一个模板
  const templateCard = page.locator('text=E2E测试模板').first();
  if (await templateCard.count() > 0) {
    await templateCard.click();
    await page.waitForTimeout(3000);
    
    const url = page.url();
    const bodyText = await page.locator('body').innerText();
    console.log(`[Template Editor] URL: ${url}`);
    console.log(`[Template Editor] Body: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Template Editor] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 点击"新建模板"按钮 ======
test('点击新建模板按钮', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  const newBtn = page.locator('button:has-text("新建模板"), button:has-text("新建")');
  const count = await newBtn.count();
  console.log(`[New Template] Button count: ${count}`);
  
  if (count > 0) {
    await newBtn.first().click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[New Template] After click: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[New Template] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 点击"创建作业"按钮 ======
test('点击创建作业按钮', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/pipeline/jobs');
  await page.waitForTimeout(3000);
  
  const createBtn = page.locator('button:has-text("创建作业")');
  const count = await createBtn.count();
  console.log(`[Create Job] Button count: ${count}`);
  
  if (count > 0) {
    await createBtn.first().click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Create Job] After click: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Create Job] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});
