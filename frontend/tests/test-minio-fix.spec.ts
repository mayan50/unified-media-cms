import { test } from '@playwright/test';
test('MinIO 容量不再显示 undefined', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  const bodyText = await page.locator('body').innerText();
  const hasUndefined = bodyText.includes('undefined');
  console.log(`Has undefined: ${hasUndefined}`);
  // 找 MinIO 相关行
  const lines = bodyText.split('\n');
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].includes('MinIO') || lines[i].includes('∞') || (i > 0 && lines[i-1].includes('MinIO'))) {
      console.log(`  Line ${i}: ${lines[i]}`);
    }
  }
  if (hasUndefined) throw new Error('Still showing undefined!');
});
test('运维页面 MinIO 容量不再显示 undefined', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/ops');
  await page.waitForTimeout(3000);
  const bodyText = await page.locator('body').innerText();
  const hasUndefined = bodyText.includes('undefined');
  console.log(`Has undefined: ${hasUndefined}`);
  if (hasUndefined) throw new Error('Still showing undefined!');
});
