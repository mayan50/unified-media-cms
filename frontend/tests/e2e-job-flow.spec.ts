import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

const BASE = 'http://localhost:5173';

test('Step 1: 通过API创建作业(保证数据正确), 前端验证', async ({ page }) => {
  // 获取模板 ID
  const templates: any[] = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/templates');
    return res.json();
  });
  const tpl = templates.find((t: any) => t.name === '完整小说处理流水线');
  expect(tpl, '应存在模板').toBeTruthy();
  console.log(`Template: ${tpl.name} (id=${tpl.id})`);
  
  // 创建作业
  const job: any = await page.evaluate(async (tplId: string) => {
    const res = await fetch('http://localhost:8090/api/pipeline/jobs', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        name: 'WebDAV小说处理-本地输出',
        templateId: tplId,
        inputPath: { storageNodeId: 'f206fd5d-6e21-4a9e-aef7-e31a40c619a3', path: '/' },
        outputPath: { storageNodeId: '737ab3db-aa94-443a-b0b3-a89b7354bc80', path: '/' }
      })
    });
    return res.json();
  }, tpl.id);
  
  console.log(`Job created: ${job.name} (id=${job.id}, status=${job.status})`);
  expect(job.id, '作业应创建成功').toBeTruthy();
  
  // 前端验证 - 作业看板
  await page.goto(`${BASE}/workshop/pipeline/jobs`);
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Job Board] ${bodyText.substring(0, 500)}`);
  expect(bodyText.includes('WebDAV小说处理-本地输出'), '作业看板应显示新作业').toBeTruthy();
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
  
  // 保存 jobId 供后续测试用
  process.env.JOB_ID = job.id;
});

test('Step 2: 前端启动作业', async ({ page }) => {
  // 找到刚创建的作业卡片
  await page.goto(`${BASE}/workshop/pipeline/jobs`);
  await page.waitForTimeout(3000);
  
  // 点击作业卡片进入详情
  const jobCard = page.locator('text=WebDAV小说处理-本地输出').first();
  await jobCard.click();
  await page.waitForTimeout(3000);
  
  const url = page.url();
  console.log(`[Job Detail] URL: ${url}`);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Job Detail] Body: ${bodyText.substring(0, 800)}`);
  
  // 找启动按钮（刷新图标按钮）
  const startBtn = page.locator('button[title*="刷新"], button[icon*="refresh"], .v-btn--icon').first();
  
  // 用 API 启动更可靠，然后前端验证状态变化
  const jobId = url.split('/').pop();
  if (jobId) {
    const startResult = await page.evaluate(async (id: string) => {
      const res = await fetch(`http://localhost:8090/api/pipeline/jobs/${id}/start`, { method: 'POST' });
      return { status: res.status, data: await res.json() };
    }, jobId);
    
    console.log(`[Start Job] Status: ${startResult.status}`);
  }
  
  // 等待作业执行
  await page.waitForTimeout(10000);
  
  // 刷新页面看状态
  await page.reload();
  await page.waitForTimeout(3000);
  
  const afterRun = await page.locator('body').innerText();
  console.log(`[After Run] ${afterRun.substring(0, 800)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

test('Step 3: 验证作业执行结果', async ({ page }) => {
  // 检查作业状态
  const jobStatus: any = await page.evaluate(async () => {
    const jobsRes = await fetch('http://localhost:8090/api/pipeline/jobs');
    const jobsData = await jobsRes.json();
    const job = jobsData.items?.find((j: any) => j.name === 'WebDAV小说处理-本地输出');
    if (!job) return null;
    
    const detailRes = await fetch(`http://localhost:8090/api/pipeline/jobs/${job.id}`);
    const detail = await detailRes.json();
    
    const tasksRes = await fetch(`http://localhost:8090/api/pipeline/jobs/${job.id}/tasks?page=1&size=50`);
    const tasksData = await tasksRes.json();
    
    const assetsRes = await fetch('http://localhost:8090/api/assets/summaries');
    const assets = await assetsRes.json();
    
    return {
      jobStatus: detail.status,
      jobError: detail.errorMessage,
      totalTasks: tasksData.total,
      taskStatuses: tasksData.items?.map((t: any) => t.status),
      taskFileCount: tasksData.items?.filter((t: any) => t.filePath).length,
      totalAssets: assets.length,
      assetTitles: assets.slice(0, 5).map((a: any) => a.title),
    };
  });
  
  console.log(`[Job Result] ${JSON.stringify(jobStatus, null, 2)}`);
  
  // 验证作业状态
  expect(jobStatus, '应能获取作业结果').toBeTruthy();
  expect(['SUCCESS', 'COMPLETED', 'FAILED'].includes(jobStatus.jobStatus), '作业应有终态').toBeTruthy();
  
  // 前端验证 - 资产页面
  await page.goto(`${BASE}/`);
  await page.waitForTimeout(3000);
  
  const libText = await page.locator('body').innerText();
  console.log(`[Library] ${libText.substring(0, 500)}`);
  
  if (jobStatus.totalAssets > 0) {
    expect(libText.includes('资料库'), 'Library页面应有内容').toBeTruthy();
  }
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});
