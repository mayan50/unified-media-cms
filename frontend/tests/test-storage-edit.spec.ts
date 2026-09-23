import { test, expect } from '@playwright/test';
test('存储节点 - 点击编辑按钮', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  // 用 aria-label 或 icon 来找编辑按钮
  const editBtns = page.locator('button[title="编辑"], button[aria-label="编辑"], button[title="Edit"]');
  const count = await editBtns.count();
  console.log(`[Edit buttons] Count: ${count}`);
  
  // 用 Vuetify 的 v-btn icon 方式
  const iconBtns = page.locator('.v-btn--icon');
  const iconCount = await iconBtns.count();
  console.log(`[Icon buttons] Count: ${iconCount}`);
  
  // 看看所有小按钮
  const allSmallBtns = await page.evaluate(() => {
    const btns = document.querySelectorAll('button.v-btn--size-x-small, button[size="x-small"]');
    return Array.from(btns).map(b => ({
      icon: b.querySelector('.v-icon')?.textContent || '',
      title: b.getAttribute('title') || '',
      text: b.textContent?.trim() || '',
    }));
  });
  console.log(`[Small buttons] ${JSON.stringify(allSmallBtns)}`);
  
  if (iconCount > 0) {
    await iconBtns.first().click();
    await page.waitForTimeout(2000);
    const bodyText = await page.locator('body').innerText();
    console.log(`[After edit click] Has dialog: ${bodyText.includes('新建') || bodyText.includes('编辑')}`);
  }
});
