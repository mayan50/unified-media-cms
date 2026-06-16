import { test, expect, Page } from '@playwright/test';

let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => {
  pageErrors = [];
  page.on('pageerror', err => pageErrors.push(err.message));
});

const BASE = 'http://localhost:5173';

test('存储节点 - 本地存储详情和浏览', async ({ page }) => {
  await page.goto(`${BASE}/settings/storage`);
  await page.waitForTimeout(3000);
  
  // 找到本地存储卡片
  const localCard = page.locator('text=本地存储').first();
  if (await localCard.count() > 0) {
    await localCard.click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Local Storage] After click: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Local Storage] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

test('存储节点 - 创建新节点弹窗交互', async ({ page }) => {
  await page.goto(`${BASE}/settings/storage`);
  await page.waitForTimeout(3000);
  
  // 点击创建
  const createBtn = page.locator('button:has-text("创建")');
  await createBtn.first().click();
  await page.waitForTimeout(2000);
  
  // 填写表单
  const nameInput = page.locator('input').first();
  await nameInput.fill('测试-Playwright创建');
  
  // 看看类型选择
  const typeSelect = page.locator('.v-select').first();
  await typeSelect.click();
  await page.waitForTimeout(1000);
  
  const options = await page.evaluate(() => {
    const items = document.querySelectorAll('.v-list-item');
    return Array.from(items).map(i => i.textContent?.trim() || '');
  });
  console.log(`[Create Node] Type options: ${JSON.stringify(options)}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Create Node] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
  
  // 取消
  const cancelBtn = page.locator('button:has-text("取消")');
  if (await cancelBtn.count() > 0) {
    await cancelBtn.first().click();
  }
});

test('存储节点 - WebDAV 节点详情', async ({ page }) => {
  await page.goto(`${BASE}/settings/storage`);
  await page.waitForTimeout(3000);
  
  // 找 WebDAV 节点
  const webdavCard = page.locator('text=WebDAV-只读源').first();
  if (await webdavCard.count() > 0) {
    await webdavCard.click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[WebDAV] After click: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[WebDAV] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

test('存储节点 - MinIO 节点容量显示', async ({ page }) => {
  await page.goto(`${BASE}/settings/storage`);
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  // 找 MinIO 相关行
  const lines = bodyText.split('\n');
  let inMinio = false;
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].includes('MinIO')) {
      inMinio = true;
    }
    if (inMinio) {
      console.log(`  ${lines[i]}`);
      if (lines[i].includes('自动切换阈值')) break;
    }
  }
});
