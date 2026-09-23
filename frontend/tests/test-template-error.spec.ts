import { test } from '@playwright/test';
test('模板编辑器 - 精确定位报错', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', err => {
    errors.push(err.message);
    console.log(`PAGE ERROR: ${err.message}`);
    console.log(`  Stack: ${err.stack?.substring(0, 500)}`);
  });
  
  page.on('console', msg => {
    if (msg.type() === 'error') {
      console.log(`CONSOLE ERROR: ${msg.text()}`);
    }
  });
  
  await page.goto('http://localhost:5173/workshop/templates?edit=8d86aa73-47ba-4382-865c-a9d31649bc3a');
  await page.waitForTimeout(5000);
  
  console.log(`\nTotal page errors: ${errors.length}`);
});
