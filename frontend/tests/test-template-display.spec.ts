import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

test('模板编辑器 - 显示已有模板', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  // 应该看到模板卡片
  const bodyText = await page.locator('body').innerText();
  console.log(`[Template List] ${bodyText.substring(0, 500)}`);
  expect(bodyText.includes('小说处理流水线'), 'Should show template name').toBeTruthy();
  
  // 点击模板进入编辑
  const templateCard = page.locator('text=小说处理流水线').first();
  await templateCard.click();
  await page.waitForTimeout(3000);
  
  const editText = await page.locator('body').innerText();
  console.log(`[Template Edit] URL: ${page.url()}`);
  console.log(`[Template Edit] Has nodes: ${editText.includes('TxtExtractor') || editText.includes('TXT')}`);
  console.log(`[Template Edit] Has edges: ${editText.includes('ChapterParser') || editText.includes('章节')}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});
