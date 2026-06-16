import { test, expect, Page } from '@playwright/test';

let consoleErrors: string[] = [];
let pageErrors: string[] = [];

test.beforeEach(async ({ page }) => {
  consoleErrors = [];
  pageErrors = [];
  page.on('console', msg => {
    if (msg.type() === 'error') consoleErrors.push(msg.text());
  });
  page.on('pageerror', err => pageErrors.push(err.message));
});

// ====== 1. 算力配置页面 - 详细DOM检查 ======
test('算力配置 - 详细检查', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/compute');
  await page.waitForTimeout(3000);
  
  // 抓取完整DOM
  const html = await page.evaluate(() => {
    const main = document.querySelector('main') || document.querySelector('.main-content') || document.querySelector('#app');
    return main ? main.innerHTML : document.body.innerHTML;
  });
  
  console.log(`[Compute] HTML length: ${html.length}`);
  console.log(`[Compute] HTML preview: ${html.substring(0, 1000)}`);
  console.log(`[Compute] Console errors: ${consoleErrors.length}`);
  console.log(`[Compute] Page errors: ${pageErrors.length}`);
  
  // 看看有没有 router-view 或内容区域
  const routerView = await page.locator('.router-view, [class*="content"], main, .page-content').count();
  console.log(`[Compute] Content containers: ${routerView}`);
});

// ====== 2. 作业看板 - 详细检查 ======
test('作业看板 - 详细检查', async ({ page }) => {
  await page.goto('http://localhost:5173/jobs');
  await page.waitForTimeout(3000);
  
  const html = await page.evaluate(() => {
    const main = document.querySelector('main') || document.querySelector('.main-content') || document.querySelector('#app');
    return main ? main.innerHTML : document.body.innerHTML;
  });
  
  console.log(`[Jobs] HTML length: ${html.length}`);
  console.log(`[Jobs] HTML preview: ${html.substring(0, 1000)}`);
});

// ====== 3. 作业看板 - 通过侧边栏导航 ======
test('作业看板 - 通过侧边栏点击进入', async ({ page }) => {
  await page.goto('http://localhost:5173/');
  await page.waitForTimeout(2000);
  
  // 找侧边栏菜单
  const allLinks = await page.evaluate(() => {
    const links = document.querySelectorAll('a');
    return Array.from(links).map(a => ({
      text: a.textContent?.trim() || '',
      href: a.getAttribute('href') || ''
    }));
  });
  
  console.log('[Sidebar] All links:');
  allLinks.forEach(l => {
    if (l.text || l.href) console.log(`  "${l.text}" -> ${l.href}`);
  });
  
  // 点击"作业看板"
  const jobLink = allLinks.find(l => l.text.includes('作业看板') || l.href.includes('job'));
  if (jobLink) {
    await page.click(`a[href="${jobLink.href}"]`).catch(() => {});
    await page.waitForTimeout(3000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Jobs via nav] Body: ${bodyText.substring(0, 500)}`);
    expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  }
});

// ====== 4. 点击作业详情 - 直接导航 ======
test('作业详情 - 直接导航', async ({ page }) => {
  // 先获取作业列表
  const jobs = await page.evaluate(async () => {
    const res = await fetch('/api/pipeline/jobs');
    return res.json();
  });
  
  const items = jobs.items || jobs;
  console.log(`[Job Detail] Total jobs: ${items?.length || 0}`);
  
  if (items && items.length > 0) {
    const jobId = items[0].id;
    const jobName = items[0].name;
    const jobStatus = items[0].status;
    console.log(`[Job Detail] Testing job: ${jobName} (status=${jobStatus}, id=${jobId})`);
    
    await page.goto(`http://localhost:5173/jobs/${jobId}`);
    await page.waitForTimeout(3000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Job Detail] Body: ${bodyText.substring(0, 800)}`);
    console.log(`[Job Detail] Page errors: ${pageErrors.length}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Job Detail] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 5. 资产详情 - 直接导航 ======
test('资产详情 - 直接导航', async ({ page }) => {
  const assets = await page.evaluate(async () => {
    const res = await fetch('/api/assets/summaries');
    return res.json();
  });
  
  const items = Array.isArray(assets) ? assets : (assets.items || []);
  console.log(`[Asset Detail] Total assets: ${items.length}`);
  
  if (items.length > 0) {
    // 找一个有标题的资产
    const asset = items.find((a: any) => a.title && a.title.trim()) || items[0];
    console.log(`[Asset Detail] Testing: ${asset.title} (id=${asset.id})`);
    
    await page.goto(`http://localhost:5173/library/${asset.id}`);
    await page.waitForTimeout(3000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Asset Detail] Body: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Asset Detail] ERRORS: ${pageErrors.join('\n')}`);
    }
    
    expect(pageErrors.length, `Asset detail page errors: ${pageErrors.join('; ')}`).toBe(0);
  }
});

// ====== 6. 模板编辑器 - 直接导航 ======
test('模板编辑器 - 直接导航', async ({ page }) => {
  const templates = await page.evaluate(async () => {
    const res = await fetch('/api/templates');
    return res.json();
  });
  
  const items = Array.isArray(templates) ? templates : [];
  console.log(`[Template Editor] Total templates: ${items.length}`);
  
  if (items.length > 0) {
    const tpl = items[0];
    console.log(`[Template Editor] Testing: ${tpl.name} (id=${tpl.id})`);
    
    await page.goto(`http://localhost:5173/workshop/${tpl.id}`);
    await page.waitForTimeout(5000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Template Editor] Body: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Template Editor] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 7. 存储节点 - 点击browse按钮 ======
test('存储节点 - 浏览按钮', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  // 找浏览/详情按钮
  const buttons = await page.locator('button').all();
  const btnTexts = [];
  for (const btn of buttons) {
    const text = await btn.innerText().catch(() => '');
    btnTexts.push(text.trim());
  }
  console.log(`[Storage Browse] All buttons: ${JSON.stringify(btnTexts)}`);
  
  // 找浏览按钮
  const browseBtn = buttons.find(async b => {
    const t = await b.innerText().catch(() => '');
    return t.includes('浏览') || t.includes('Browse') || t.includes('查看');
  });
  
  // 换一种方式：通过文本定位
  const browseBtns = page.locator('button:has-text("浏览"), button:has-text("Browse"), button:has-text("查看"), button:has-text("详情")');
  const browseCount = await browseBtns.count();
  console.log(`[Storage Browse] Browse buttons count: ${browseCount}`);
  
  if (browseCount > 0) {
    await browseBtns.first().click();
    await page.waitForTimeout(2000);
    
    const bodyText = await page.locator('body').innerText();
    console.log(`[Storage Browse] After click: ${bodyText.substring(0, 800)}`);
    
    if (pageErrors.length > 0) {
      console.log(`[Storage Browse] ERRORS: ${pageErrors.join('\n')}`);
    }
  }
});

// ====== 8. 存储路由页面 ======
test('存储路由 - 页面检查', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/routing');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Routing] Body: ${bodyText.substring(0, 800)}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Routing] ERRORS: ${pageErrors.join('\n')}`);
  }
});

// ====== 9. 分类与标签页面 ======
test('分类与标签 - 页面检查', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/categories');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Categories] Body: ${bodyText.substring(0, 800)}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Categories] ERRORS: ${pageErrors.join('\n')}`);
  }
});

// ====== 10. 运维任务页面 ======
test('运维任务 - 页面检查', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/ops');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Ops] Body: ${bodyText.substring(0, 800)}`);
  
  if (pageErrors.length > 0) {
    console.log(`[Ops] ERRORS: ${pageErrors.join('\n')}`);
  }
});
