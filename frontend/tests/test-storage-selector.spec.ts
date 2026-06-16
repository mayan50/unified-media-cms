import { test } from '@playwright/test';
test('检查 StoragePathSelector DOM', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/pipeline/jobs');
  await page.waitForTimeout(3000);
  
  // 点击创建作业
  await page.locator('button:has-text("创建作业")').click();
  await page.waitForTimeout(2000);
  
  // 先选模板
  const templateSelect = page.locator('.v-select').first();
  await templateSelect.click();
  await page.waitForTimeout(1000);
  
  // 选择模板
  const tplItem = page.locator('.v-list-item').filter({ hasText: '完整小说处理流水线' });
  if (await tplItem.count() > 0) {
    await tplItem.click();
    await page.waitForTimeout(500);
  }
  
  // 查看弹窗中所有 select 组件
  const selects = await page.evaluate(() => {
    const allSelects = document.querySelectorAll('.v-select, select');
    return Array.from(allSelects).map(s => ({
      text: s.textContent?.trim()?.substring(0, 50) || '',
      tag: s.tagName,
      class: s.className?.toString?.()?.substring(0, 50) || ''
    }));
  });
  console.log(`[Selects] ${JSON.stringify(selects)}`);
  
  // 查看所有 input
  const inputs = await page.evaluate(() => {
    const allInputs = document.querySelectorAll('input');
    return Array.from(allInputs).map(i => ({
      placeholder: i.getAttribute('placeholder') || '',
      value: i.value,
      type: i.type,
      id: i.id
    }));
  });
  console.log(`[Inputs] ${JSON.stringify(inputs)}`);
  
  // 查找 StoragePathSelector - 它应该有存储节点下拉和路径输入
  const spsElements = await page.evaluate(() => {
    const dialog = document.querySelector('.v-dialog, [role="dialog"]');
    if (!dialog) return 'No dialog';
    return dialog.innerHTML.substring(0, 3000);
  });
  console.log(`[Dialog HTML] ${spsElements.substring(0, 1500)}`);
});
