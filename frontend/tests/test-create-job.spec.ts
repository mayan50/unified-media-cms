import { test } from '@playwright/test';

test('创建作业弹窗 - 完整交互', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/pipeline/jobs');
  await page.waitForTimeout(3000);
  
  // 点击创建作业
  await page.locator('button:has-text("创建作业")').click();
  await page.waitForTimeout(2000);
  
  // 获取弹窗完整内容
  const dialogContent = await page.evaluate(() => {
    const dialog = document.querySelector('.v-dialog, [role="dialog"]');
    if (!dialog) return 'No dialog';
    
    // 获取所有表单字段
    const fields = dialog.querySelectorAll('input, select, textarea, .v-field, .v-select');
    const result: string[] = [];
    fields.forEach(f => {
      const label = f.getAttribute('label') || f.getAttribute('aria-label') || '';
      const value = (f as HTMLInputElement).value || '';
      const type = f.tagName;
      const placeholder = f.getAttribute('placeholder') || '';
      result.push(`${type}: label="${label}" value="${value}" placeholder="${placeholder}"`);
    });
    return result.join('\n');
  });
  
  console.log(`[Create Job] Fields:\n${dialogContent}`);
  
  // 看看模板选择下拉框
  const templateSelect = page.locator('.v-select').filter({ hasText: '模板' });
  if (await templateSelect.count() > 0) {
    await templateSelect.first().click();
    await page.waitForTimeout(1000);
    
    // 获取下拉选项
    const options = await page.evaluate(() => {
      const items = document.querySelectorAll('.v-list-item');
      return Array.from(items).map(i => i.textContent?.trim() || '').slice(0, 10);
    });
    console.log(`[Create Job] Template options: ${JSON.stringify(options)}`);
  }
  
  // 试试填写表单
  const nameInput = page.locator('input').first();
  await nameInput.fill('测试作业');
  await page.waitForTimeout(500);
  
  // 截取当前状态
  const bodyText = await page.locator('body').innerText();
  console.log(`[Create Job] After fill: ${bodyText.substring(0, 500)}`);
  
  // 看看"取消"和"创建作业"按钮
  const cancelBtn = page.locator('button:has-text("取消")');
  const createBtn = page.locator('button:has-text("创建作业")');
  console.log(`Cancel btn: ${await cancelBtn.count()}, Create btn: ${await createBtn.count()}`);
});
