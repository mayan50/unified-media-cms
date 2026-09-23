import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

test('存储节点 - 编辑第一个节点', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  // 找到第一个存储卡片内的编辑按钮
  const firstCard = page.locator('.storage-card').first();
  const editBtn = firstCard.locator('button[title="编辑"]');
  
  if (await editBtn.count() > 0) {
    await editBtn.click();
    await page.waitForTimeout(2000);
    
    // 检查弹窗
    const dialogContent = await page.evaluate(() => {
      const dialog = document.querySelector('.v-dialog, [role="dialog"]');
      return dialog ? dialog.textContent?.trim().substring(0, 500) : 'No dialog';
    });
    console.log(`[Edit Dialog] ${dialogContent}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Edit Dialog] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

test('存储节点 - 删除E2E节点', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  // 找到 E2E-MinIO 节点的卡片
  const cards = page.locator('.storage-card');
  const count = await cards.count();
  
  for (let i = 0; i < count; i++) {
    const text = await cards.nth(i).textContent();
    if (text?.includes('E2E-MinIO-输出')) {
      const deleteBtn = cards.nth(i).locator('button[title="删除"]');
      await deleteBtn.click();
      await page.waitForTimeout(1000);
      
      // 确认删除弹窗
      const confirmText = await page.locator('body').innerText();
      console.log(`[Delete E2E] Confirm: ${confirmText.substring(0, 300)}`);
      
      // 点击确认
      const confirmBtn = page.locator('button:has-text("确认"), button:has-text("确定"), button:has-text("删除")');
      if (await confirmBtn.count() > 0) {
        // 不实际删除，先取消
        const cancelBtn = page.locator('button:has-text("取消")');
        if (await cancelBtn.count() > 0) {
          await cancelBtn.click();
        }
      }
      break;
    }
  }
});
