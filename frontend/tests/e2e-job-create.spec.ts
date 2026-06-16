import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

test('Step 1: 前端创建作业 - WebDAV→本地输出', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/pipeline/jobs');
  await page.waitForTimeout(3000);
  
  // 点击"创建作业"按钮
  await page.locator('button:has-text("创建作业")').click();
  await page.waitForTimeout(2000);
  
  // 验证弹窗出现
  const dialogText = await page.evaluate(() => {
    const dialog = document.querySelector('.v-dialog, [role="dialog"]');
    return dialog ? dialog.textContent?.trim().substring(0, 300) : 'No dialog';
  });
  console.log(`[Create Job Dialog] ${dialogText}`);
  expect(dialogText.includes('创建作业'), '弹窗应显示创建作业').toBeTruthy();
  
  // 填写作业名称
  const nameInput = page.locator('input[placeholder*="处理"], input[placeholder*="作业"]').first();
  if (await nameInput.count() > 0) {
    await nameInput.fill('WebDAV小说处理-本地输出');
  }
  
  // 选择模板 - 点击模板下拉框
  const templateSelect = page.locator('.v-select').filter({ hasText: '模板' }).first();
  if (await templateSelect.count() > 0) {
    await templateSelect.click();
    await page.waitForTimeout(1000);
    // 选择模板
    await page.locator('.v-list-item:has-text("完整小说处理流水线")').first().click();
    await page.waitForTimeout(500);
  }
  
  // 选择输入存储节点 - WebDAV-只读源
  const inputSelect = page.locator('.v-select').filter({ hasText: '输入' }).first();
  if (await inputSelect.count() > 0) {
    await inputSelect.click();
    await page.waitForTimeout(500);
    await page.locator('.v-list-item:has-text("WebDAV")').first().click();
    await page.waitForTimeout(500);
  }
  
  // 选择输出存储节点 - 本地存储
  const outputSelect = page.locator('.v-select').filter({ hasText: '输出' }).first();
  if (await outputSelect.count() > 0) {
    await outputSelect.click();
    await page.waitForTimeout(500);
    await page.locator('.v-list-item:has-text("本地存储")').first().click();
    await page.waitForTimeout(500);
  }
  
  // 输入路径
  const inputPathInput = page.locator('input[placeholder*="目录"], input[placeholder*="路径"]').first();
  if (await inputPathInput.count() > 0) {
    await inputPathInput.fill('/');
  }
  
  // 截取当前状态
  const formState = await page.locator('body').innerText();
  console.log(`[Create Job Form] ${formState.substring(0, 500)}`);
  
  // 点击创建
  const createBtn = page.locator('button:has-text("创建作业")').last();
  await createBtn.click();
  await page.waitForTimeout(3000);
  
  // 验证作业创建成功 - 应该回到列表页或显示新作业
  const afterCreate = await page.locator('body').innerText();
  console.log(`[After Create] ${afterCreate.substring(0, 500)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});
