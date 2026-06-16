import { test, expect } from '@playwright/test';

test('scrape search panel shows sources', async ({ page }) => {
  page.on('console', msg => {
    console.log(`[CONSOLE ${msg.type()}] ${msg.text()}`);
  });
  page.on('response', resp => {
    if (resp.status() >= 400) console.log(`[HTTP ${resp.status()}] ${resp.url()}`);
  });
  page.on('requestfailed', req => {
    console.log(`[REQUEST FAILED] ${req.url()} ${req.failure()?.errorText}`);
  });
  
  // Get a SUCCESS task
  const apiBase = 'http://localhost:8090/api';
  const jobsResp = await page.request.get(apiBase + '/pipeline/jobs?page=1&size=10');
  const jobsData = await jobsResp.json();
  const jobId = jobsData.items?.[0]?.id;
  
  const tasksResp = await page.request.get(apiBase + `/pipeline/jobs/${jobId}/tasks?page=1&size=20`);
  const tasksData = await tasksResp.json();
  const tasks = tasksData.items || tasksData;
  const successTask = tasks.find(t => t.status === 'SUCCESS');
  
  console.log('Task ID:', successTask.id);
  console.log('Task assetId:', successTask.assetId);
  
  // Navigate
  await page.goto(`http://localhost:5173/workshop/pipeline/tasks/${successTask.id}`, { waitUntil: 'networkidle' });
  
  // Check page content
  const pageText = await page.locator('body').innerText();
  console.log('Page text (first 500):', pageText.substring(0, 500));
  
  // Check if task data loaded
  const titleEl = page.locator('.rd-title');
  const title = await titleEl.innerText().catch(() => 'NOT_FOUND');
  console.log('Title element:', title);
  
  // Look for action buttons area
  const actionsArea = page.locator('.rd-actions');
  const actionsHtml = await actionsArea.innerHTML().catch(() => 'NOT_FOUND');
  console.log('Actions area HTML (first 300):', actionsHtml.substring(0, 300));
  
  // Find search button
  const allIconBtns = page.locator('button.v-btn--icon');
  const iconBtnCount = await allIconBtns.count();
  console.log('Icon buttons:', iconBtnCount);
  for (let i = 0; i < iconBtnCount; i++) {
    const icon = await allIconBtns.nth(i).locator('i, svg, .v-icon').innerHTML().catch(() => '?');
    const disabled = await allIconBtns.nth(i).isDisabled();
    console.log(`  Icon btn ${i}: icon="${icon.substring(0,50)}", disabled=${disabled}`);
  }
  
  // Click the search button (mdi-magnify)
  const searchBtn = page.locator('button.v-btn--icon').filter({ hasText: '' }).nth(2); // try different ones
  try {
    // Try clicking by evaluating what each icon button does
    for (let i = 0; i < iconBtnCount; i++) {
      const iconHtml = await allIconBtns.nth(i).innerHTML();
      if (iconHtml.includes('mdi-magnify')) {
        console.log('Found magnify button at index', i);
        await allIconBtns.nth(i).click();
        await page.waitForTimeout(3000);
        
        // Check dialog
        const dialog = page.locator('.v-dialog');
        const dialogVisible = await dialog.isVisible().catch(() => false);
        console.log('Dialog visible:', dialogVisible);
        
        if (dialogVisible) {
          const select = dialog.locator('.v-select');
          const selectText = await select.first().innerText().catch(() => 'EMPTY');
          console.log('Source select:', selectText);
          
          await page.screenshot({ path: '/tmp/search-panel-open.png' });
        }
        break;
      }
    }
  } catch(e) { console.log('Error:', e.message); }
});
