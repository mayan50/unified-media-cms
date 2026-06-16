import { test, expect, Page } from '@playwright/test';

let pageErrors: string[] = [];
let consoleErrors: string[] = [];

test.beforeEach(async ({ page }) => {
  consoleErrors = [];
  pageErrors = [];
  page.on('console', msg => { if (msg.type() === 'error') consoleErrors.push(msg.text()); });
  page.on('pageerror', err => pageErrors.push(err.message));
});

// ====== 1. 资产详情页 - 完整交互 ======
test('资产详情页 - 完整交互', async ({ page }) => {
  // 先获取资产列表
  const assets: any[] = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/assets/summaries');
    return res.json();
  });
  
  // 找一个有标题的 BOOK 资产
  const book = assets.find((a: any) => a.mediaType === 'BOOK' && a.title);
  if (!book) { console.log('No book asset found'); return; }
  
  console.log(`Testing asset: ${book.title} (id=${book.id})`);
  await page.goto(`http://localhost:5173/asset/${book.id}`);
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Asset Detail] Body: ${bodyText.substring(0, 1000)}`);
  
  // 检查页面错误
  if (pageErrors.length > 0) {
    console.log(`[Asset Detail] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
  expect(pageErrors.length, `Asset detail page errors: ${pageErrors.join('; ')}`).toBe(0);
  
  // 查找页面上的按钮
  const buttons = await page.locator('button').all();
  const btnTexts: string[] = [];
  for (const btn of buttons) {
    const text = await btn.innerText().catch(() => '');
    if (text.trim()) btnTexts.push(text.trim());
  }
  console.log(`[Asset Detail] Buttons: ${JSON.stringify(btnTexts)}`);
  
  // 测试"物料管理"按钮
  const materialBtn = page.locator('button:has-text("物料管理"), [class*="material"], button:has-text("Materials")');
  if (await materialBtn.count() > 0) {
    await materialBtn.first().click();
    await page.waitForTimeout(2000);
    console.log(`[Asset Detail] After click material: ${(await page.locator('body').innerText()).substring(0, 500)}`);
  }
});

// ====== 2. 创建作业弹窗 ======
test('创建作业弹窗 - 交互测试', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/pipeline/jobs');
  await page.waitForTimeout(3000);
  
  // 点击创建作业
  const createBtn = page.locator('button:has-text("创建作业")');
  await createBtn.click();
  await page.waitForTimeout(2000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Create Job Dialog] Body: ${bodyText.substring(0, 800)}`);
  
  // 看看弹窗的HTML
  const dialogHtml = await page.evaluate(() => {
    const dialog = document.querySelector('.v-dialog, .v-overlay, [role="dialog"]');
    return dialog ? dialog.textContent?.trim().substring(0, 500) : 'No dialog found';
  });
  console.log(`[Create Job Dialog] Dialog content: ${dialogHtml}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Create Job Dialog] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
});

// ====== 3. 存储节点 - 创建新节点弹窗 ======
test('存储节点 - 创建新节点弹窗', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  // 点击创建按钮
  const createBtn = page.locator('button:has-text("创建")');
  if (await createBtn.count() > 0) {
    await createBtn.first().click();
    await page.waitForTimeout(2000);
    
    const dialogHtml = await page.evaluate(() => {
      const dialog = document.querySelector('.v-dialog, .v-overlay, [role="dialog"]');
      return dialog ? dialog.textContent?.trim().substring(0, 800) : 'No dialog found';
    });
    console.log(`[Create Storage Node] Dialog: ${dialogHtml}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Create Storage Node] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 4. 模板编辑器 - 节点交互 ======
test('模板编辑器 - 添加节点', async ({ page }) => {
  // 新建模板
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  const newBtn = page.locator('button:has-text("新建模板")');
  await newBtn.click();
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[New Template] Body: ${bodyText.substring(0, 800)}`);
  
  // 看看有没有节点组件列表
  const nodeItems = await page.locator('[class*="node-item"], [class*="component"], [class*="palette"]').all();
  console.log(`[New Template] Node palette items: ${nodeItems.length}`);
  
  // 看看"保存并部署"按钮
  const saveBtn = page.locator('button:has-text("保存"), button:has-text("部署")');
  const saveCount = await saveBtn.count();
  console.log(`[New Template] Save buttons: ${saveCount}`);
  
  if (pageErrors.length > 0) {
    console.log(`[New Template] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
});

// ====== 5. 作业详情 - 完整测试 ======
test('作业详情 - 完整交互', async ({ page }) => {
  // 找一个成功的作业
  const jobs: any = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/pipeline/jobs');
    return res.json();
  });
  
  const items = jobs.items || [];
  const successJob = items.find((j: any) => j.status === 'SUCCESS');
  const failedJob = items.find((j: any) => j.status === 'FAILED');
  const targetJob = successJob || failedJob || items[0];
  
  if (!targetJob) { console.log('No jobs found'); return; }
  
  console.log(`Testing job: ${targetJob.name} (status=${targetJob.status})`);
  await page.goto(`http://localhost:5173/workshop/pipeline/jobs/${targetJob.id}`);
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Job Detail Full] Body: ${bodyText.substring(0, 1000)}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Job Detail Full] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
  expect(pageErrors.length, `Job detail page errors: ${pageErrors.join('; ')}`).toBe(0);
  
  // 检查任务列表是否加载
  const taskRows = await page.locator('table tr, [class*="task"]').all();
  console.log(`[Job Detail Full] Task rows: ${taskRows.length}`);
  
  // 尝试点击任务链接
  const taskLinks = page.locator('.jd-task-link, a[href*="pipeline/tasks"]');
  const taskLinkCount = await taskLinks.count();
  console.log(`[Job Detail Full] Task links: ${taskLinkCount}`);
  
  if (taskLinkCount > 0) {
    await taskLinks.first().click();
    await page.waitForTimeout(3000);
    
    const taskDetailText = await page.locator('body').innerText();
    console.log(`[Task Detail] URL: ${page.url()}`);
    console.log(`[Task Detail] Body: ${taskDetailText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Task Detail] PAGE ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 6. 任务详情页 ======
test('任务详情页 - 直接导航', async ({ page }) => {
  const tasks: any = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/pipeline/tasks?page=1&size=5');
    return res.json();
  });
  
  const taskItems = tasks.items || [];
  if (taskItems.length === 0) { console.log('No tasks found'); return; }
  
  const task = taskItems[0];
  console.log(`Testing task: ${task.filePath} (status=${task.status})`);
  
  await page.goto(`http://localhost:5173/workshop/pipeline/tasks/${task.id}`);
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Task Detail] Body: ${bodyText.substring(0, 1000)}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Task Detail] PAGE ERRORS: ${pageErrors.join('\n')}`);
  }
  expect(pageErrors.length, `Task detail page errors: ${pageErrors.join('; ')}`).toBe(0);
});

// ====== 7. MinIO 容量显示 "8 undefined" bug ======
test('MinIO 容量显示检查', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  const hasUndefined = bodyText.includes('undefined');
  console.log(`[MinIO Display] Has 'undefined': ${hasUndefined}`);
  
  if (hasUndefined) {
    // 找出哪些行有 undefined
    const lines = bodyText.split('\n').filter(l => l.includes('undefined'));
    console.log(`[MinIO Display] Lines with undefined: ${JSON.stringify(lines)}`);
  }
});
