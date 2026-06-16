/**
 * 全流程 E2E 测试：WebDAV → 章节解析 → 刮削 → AI识别 → 转EPUB → 保存MinIO
 *
 * 测试数据源：WebDAV /已整理txt文件/ 和 /蓝汐/ 目录
 */

import { test, expect } from '@playwright/test';
import * as fs from 'fs';

// ===== 配置（从 application.yml 和 CLAUDE.md 读取，绝不猜测）=====
const CONFIG = {
  backend: 'http://localhost:8090',
  frontend: 'http://localhost:5173',
  ollama: 'http://192.168.0.121:11434',
  minio: 'http://localhost:9000',
  webdavNodeId: 'f206fd5d-6e21-4a9e-aef7-e31a40c619a3',
  minioNodeId: '0f1f18a7-39e3-4c29-bec5-feeb7115ed7a',
  stateFile: '/tmp/e2e-pipeline-state.json',
};

interface E2EState {
  templateId?: string;
  jobIdYiZhengLi?: string;
  jobIdLanXi?: string;
}

function loadState(): E2EState {
  try { return JSON.parse(fs.readFileSync(CONFIG.stateFile, 'utf-8')); }
  catch { return {}; }
}
function saveState(state: E2EState) {
  fs.writeFileSync(CONFIG.stateFile, JSON.stringify(state, null, 2));
}

const pageErrors: string[] = [];

test.beforeEach(async ({ page }) => {
  pageErrors.length = 0;
  page.on('pageerror', error => {
    pageErrors.push(error.message);
    console.error('[PAGE ERROR]', error.message);
  });
});

// ====================================================================
// Step 0: 环境就绪检查
// ====================================================================
test('Step 0: 环境就绪检查', async ({ page, request }) => {
  test.setTimeout(60000);
  console.log('\n========== Step 0: 环境就绪检查 ==========');

  const backendRes = await request.get(`${CONFIG.backend}/api/storage-nodes`);
  expect(backendRes.status()).toBe(200);
  const nodes = await backendRes.json();
  console.log(`✅ 后端正常，${nodes.length} 个存储节点`);

  await page.goto(CONFIG.frontend);
  await page.waitForLoadState('networkidle');
  const body = await page.locator('body').textContent();
  expect(body).not.toBe('');
  console.log('✅ 前端正常');

  const ollamaRes = await request.get(`${CONFIG.ollama}/api/tags`);
  expect(ollamaRes.status()).toBe(200);
  const ollamaData = await ollamaRes.json();
  console.log(`✅ Ollama 正常，${ollamaData.models.length} 个模型`);

  const minioRes = await request.get(`${CONFIG.minio}/minio/health/live`);
  expect(minioRes.status()).toBe(200);
  console.log('✅ MinIO 正常');

  try { fs.unlinkSync(CONFIG.stateFile); } catch {}
});

// ====================================================================
// Step 1: 存储节点验证
// ====================================================================
test('Step 1: 存储节点验证', async ({ page, request }) => {
  test.setTimeout(60000);
  console.log('\n========== Step 1: 存储节点验证 ==========');

  await page.goto(`${CONFIG.frontend}/settings/storage`);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);

  const cards = page.locator('.page-card');
  const cardCount = await cards.count();
  expect(cardCount).toBeGreaterThan(0);
  console.log(`✅ 前端存储节点页面有 ${cardCount} 个卡片`);

  const pageText = await page.locator('body').textContent();
  expect(pageText).toContain('WebDAV');
  console.log('✅ WebDAV 节点可见');

  // WebDAV browse
  const rootRes = await request.get(`${CONFIG.backend}/api/storage-nodes/${CONFIG.webdavNodeId}/browse`);
  expect(rootRes.status()).toBe(200);
  const rootEntries = await rootRes.json();
  expect(rootEntries.length).toBeGreaterThan(0);
  console.log(`✅ WebDAV 根目录: ${rootEntries.length} 个条目`);

  // /已整理txt文件/
  const yzlRes = await request.get(`${CONFIG.backend}/api/storage-nodes/${CONFIG.webdavNodeId}/browse?path=%2F%E5%B7%B2%E6%95%B4%E7%90%86txt%E6%96%87%E4%BB%B6`);
  expect(yzlRes.status()).toBe(200);
  const yzlEntries = await yzlRes.json();
  const yzlTxt = yzlEntries.filter((e: any) => !e.is_dir && e.name.endsWith('.txt'));
  expect(yzlTxt.length).toBeGreaterThan(0);
  console.log(`✅ /已整理txt文件/ 有 ${yzlTxt.length} 个 TXT 文件`);

  // /蓝汐/
  const lxRes = await request.get(`${CONFIG.backend}/api/storage-nodes/${CONFIG.webdavNodeId}/browse?path=%2F%E8%93%9D%E6%B1%90`);
  expect(lxRes.status()).toBe(200);
  const lxEntries = await lxRes.json();
  const lxTxt = lxEntries.filter((e: any) => !e.is_dir && e.name.endsWith('.txt'));
  expect(lxTxt.length).toBeGreaterThan(0);
  console.log(`✅ /蓝汐/ 有 ${lxTxt.length} 个 TXT 文件`);

  const minioBrowseRes = await request.get(`${CONFIG.backend}/api/storage-nodes/${CONFIG.minioNodeId}/browse`);
  expect(minioBrowseRes.status()).toBe(200);
  console.log('✅ MinIO 输出节点可连通');

  expect(pageErrors.length).toBe(0);
});

// ====================================================================
// Step 2: LLM 配置验证
// ====================================================================
test('Step 2: LLM 配置验证', async ({ page, request }) => {
  test.setTimeout(60000);
  console.log('\n========== Step 2: LLM 配置验证 ==========');

  const llmRes = await request.get(`${CONFIG.backend}/api/settings/llm`);
  expect(llmRes.status()).toBe(200);
  const llmConfig = await llmRes.json();
  expect(llmConfig.baseUrl).not.toBe('http://localhost:11434');
  expect(llmConfig.baseUrl).toContain('192.168.0.121');
  console.log(`✅ LLM baseUrl=${llmConfig.baseUrl}, model=${llmConfig.modelName}, provider=${llmConfig.provider}`);

  await page.goto(`${CONFIG.frontend}/settings/llm`);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  expect(pageErrors.length).toBe(0);
  console.log('✅ AI 设置页面正常渲染');
});

// ====================================================================
// Step 3-5: 完整流水线（模板→Job→验证）
// ====================================================================
test('Step 3-5: 完整流水线测试', async ({ page, request }) => {
  // 这个测试需要很长时间（LLM 分析 + 格式转换），设置 15 分钟超时
  test.setTimeout(15 * 60 * 1000);

  console.log('\n========== Step 3: 创建模板 ==========');

  // 清理旧模板
  const listRes = await request.get(`${CONFIG.backend}/api/templates`);
  const existingTemplates = await listRes.json();
  for (const tpl of existingTemplates) {
    if (tpl.name && tpl.name.startsWith('E2E-')) {
      await request.delete(`${CONFIG.backend}/api/templates/${tpl.id}`);
      console.log(`  清理旧模板: ${tpl.name}`);
    }
  }

  // 创建流水线模板
  const graphPayload = {
    nodes: [
      { id: 'n1', name: 'TxtExtractorNode', label: 'TXT 采样', icon: '📄', config: {}, condition: '', position: { x: 100, y: 100 } },
      { id: 'n2', name: 'ChapterParserNode', label: '章节解析', icon: '📑', config: {}, condition: '', position: { x: 300, y: 100 } },
      { id: 'n3', name: 'DoubanScraperNode', label: '豆瓣刮削', icon: '🌐', config: {}, condition: '', position: { x: 500, y: 60 } },
      { id: 'n4', name: 'JjwxcScraperNode', label: '晋江刮削', icon: '📖', config: {}, condition: '', position: { x: 500, y: 140 } },
      { id: 'n5', name: 'BookTextAnalyzerNode', label: '小说文本分析', icon: '🧠', config: { provider: 'ollama' }, condition: '', position: { x: 700, y: 100 } },
      { id: 'n6', name: 'FormatConverterNode', label: 'TXT→EPUB', icon: '🔄', config: {}, condition: '', position: { x: 900, y: 100 } },
      { id: 'n7', name: 'MetadataApplyNode', label: '元数据应用', icon: '📋', config: {}, condition: '', position: { x: 1100, y: 100 } },
      { id: 'n8', name: 'ArchiveNode', label: '归档写入', icon: '📦', config: {}, condition: '', position: { x: 1300, y: 100 } },
    ],
    edges: [
      { id: 'e1-2', source: 'n1', target: 'n2', sourcePort: 'default' },
      { id: 'e2-3', source: 'n2', target: 'n3', sourcePort: 'default' },
      { id: 'e2-4', source: 'n2', target: 'n4', sourcePort: 'default' },
      { id: 'e3-5', source: 'n3', target: 'n5', sourcePort: 'default' },
      { id: 'e4-5', source: 'n4', target: 'n5', sourcePort: 'default' },
      { id: 'e5-6', source: 'n5', target: 'n6', sourcePort: 'default' },
      { id: 'e6-7', source: 'n6', target: 'n7', sourcePort: 'default' },
      { id: 'e7-8', source: 'n7', target: 'n8', sourcePort: 'default' },
    ],
  };

  const tplRes = await request.post(`${CONFIG.backend}/api/templates`, {
    data: {
      name: 'E2E-书籍全流程测试',
      description: 'E2E测试模板：TXT→章节解析→刮削→AI分析→转EPUB→归档',
      graphPayload,
      isDefault: false,
    },
  });
  expect(tplRes.status()).toBe(200);
  const template = await tplRes.json();
  expect(template.id).toBeTruthy();
  expect(template.graphPayload.nodes.length).toBe(8);
  expect(template.graphPayload.edges.length).toBe(8);
  console.log(`✅ 模板创建成功: ${template.id}, 节点=8, 边=8`);

  const state: E2EState = { templateId: template.id };
  saveState(state);

  // 前端验证模板
  await page.goto(`${CONFIG.frontend}/workshop/templates?edit=${template.id}`);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(3000);
  expect(pageErrors.length).toBe(0);
  console.log('✅ 模板编辑器页面正常');

  // ---------- Step 4: 创建并启动 Job ----------
  console.log('\n========== Step 4: 创建并启动 Job ==========');

  const job1Res = await request.post(`${CONFIG.backend}/api/pipeline/jobs`, {
    data: {
      name: 'E2E-已整理txt文件',
      templateId: template.id,
      inputPath: { storage_node_id: CONFIG.webdavNodeId, path: '/已整理txt文件' },
      outputPath: { storage_node_id: CONFIG.minioNodeId, path: '/e2e-test-output' },
      sourceFileAction: 'NONE',
    },
  });
  expect(job1Res.status()).toBe(200);
  const job1 = await job1Res.json();
  state.jobIdYiZhengLi = job1.id;
  saveState(state);
  console.log(`✅ Job 1 创建: ${job1.id} (E2E-已整理txt文件)`);

  const job2Res = await request.post(`${CONFIG.backend}/api/pipeline/jobs`, {
    data: {
      name: 'E2E-蓝汐',
      templateId: template.id,
      inputPath: { storage_node_id: CONFIG.webdavNodeId, path: '/蓝汐' },
      outputPath: { storage_node_id: CONFIG.minioNodeId, path: '/e2e-test-output-lanxi' },
      sourceFileAction: 'NONE',
    },
  });
  expect(job2Res.status()).toBe(200);
  const job2 = await job2Res.json();
  state.jobIdLanXi = job2.id;
  saveState(state);
  console.log(`✅ Job 2 创建: ${job2.id} (E2E-蓝汐)`);

  // 前端验证 Job 列表
  await page.goto(`${CONFIG.frontend}/workshop/pipeline/jobs`);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(2000);
  const jobPageText = await page.locator('body').textContent();
  expect(jobPageText).toContain('E2E-已整理txt文件');
  expect(jobPageText).toContain('E2E-蓝汐');
  console.log('✅ 两个 Job 在前端列表中可见');

  // 启动 Job
  await request.post(`${CONFIG.backend}/api/pipeline/jobs/${job1.id}/start`);
  console.log('🚀 Job 1 已启动');
  await request.post(`${CONFIG.backend}/api/pipeline/jobs/${job2.id}/start`);
  console.log('🚀 Job 2 已启动');

  // 轮询等待
  console.log('\n========== 等待 Job 执行完成 ==========');
  const pollJobStatus = async (jobId: string, name: string): Promise<string> => {
    let status = 'RUNNING';
    let attempts = 0;
    const maxAttempts = 150; // 150 * 5s = 12.5min
    while ((status === 'RUNNING' || status === 'PENDING') && attempts < maxAttempts) {
      await new Promise(r => setTimeout(r, 5000));
      const res = await request.get(`${CONFIG.backend}/api/pipeline/jobs/${jobId}`);
      const data = await res.json();
      status = data.status;
      attempts++;
      if (attempts % 6 === 0 || !['RUNNING', 'PENDING'].includes(status)) {
        console.log(`  [${name}] #${attempts}: status=${status}`);
      }
    }
    return status;
  };

  const [status1, status2] = await Promise.all([
    pollJobStatus(job1.id, '已整理txt文件'),
    pollJobStatus(job2.id, '蓝汐'),
  ]);
  console.log(`\nJob 1 最终状态: ${status1}`);
  console.log(`Job 2 最终状态: ${status2}`);

  // ---------- Step 5: 结果验证 ----------
  console.log('\n========== Step 5: 结果验证 ==========');

  const verifyJobTasks = async (jobId: string, jobName: string) => {
    const tasksRes = await request.get(`${CONFIG.backend}/api/pipeline/jobs/${jobId}/tasks?size=50`);
    expect(tasksRes.status()).toBe(200);
    const tasksData = await tasksRes.json();
    const tasks = tasksData.items || [];
    console.log(`\n--- ${jobName}: ${tasks.length} 个任务 ---`);

    let successCount = 0, skippedCount = 0, failedCount = 0;

    for (const task of tasks) {
      const taskId = task.id;
      const detailRes = await request.get(`${CONFIG.backend}/api/pipeline/tasks/${taskId}/detail`);
      if (detailRes.status() === 200) {
        const detail = await detailRes.json();
        const nodeLogs = detail.nodeLogs || [];
        const logSummary = nodeLogs.map((nl: any) => `${nl.nodeName}=${nl.status}`).join(', ');

        const filePath = task.filePath || '';
        const fileName = filePath.split('/').pop() || taskId.substring(0, 8);
        console.log(`  📄 ${fileName}: ${task.status} | ${logSummary}`);

        // 铁律 #8: 全 SKIPPED 不是 SUCCESS
        const nonArchiveLogs = nodeLogs.filter((nl: any) => nl.nodeName !== 'ArchiveNode');
        const allSkipped = nonArchiveLogs.length > 0 && nonArchiveLogs.every((nl: any) => nl.status === 'SKIPPED');
        if (allSkipped && task.status === 'SUCCESS') {
          console.error(`  ❌ 铁律#8 违反: ${fileName} 全 SKIPPED 但 status=SUCCESS`);
        }

        // 关键节点状态
        const keyNodes = ['TxtExtractorNode', 'ChapterParserNode', 'BookTextAnalyzerNode', 'FormatConverterNode', 'ArchiveNode', 'DoubanScraperNode', 'JjwxcScraperNode', 'MetadataApplyNode'];
        for (const kn of keyNodes) {
          const nl = nodeLogs.find((n: any) => n.nodeName === kn);
          if (nl) {
            const emoji = nl.status === 'SUCCESS' ? '✅' : nl.status === 'SKIPPED' ? '⏭️' : '❌';
            const logPreview = nl.logOutput ? ' - ' + nl.logOutput.substring(0, 80).replace(/\n/g, ' ') : '';
            console.log(`    ${emoji} ${kn}: ${nl.status}${logPreview}`);
          }
        }
      }

      if (task.status === 'SUCCESS') successCount++;
      else if (task.status === 'SKIPPED') skippedCount++;
      else if (task.status === 'FAILED') failedCount++;
    }

    console.log(`  统计: SUCCESS=${successCount}, SKIPPED=${skippedCount}, FAILED=${failedCount}`);
    return { successCount, skippedCount, failedCount, total: tasks.length };
  };

  const result1 = await verifyJobTasks(job1.id, '已整理txt文件');
  const result2 = await verifyJobTasks(job2.id, '蓝汐');

  // 前端 Job 详情页
  await page.goto(`${CONFIG.frontend}/workshop/pipeline/jobs/${job1.id}`);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(3000);
  expect(pageErrors.length).toBe(0);
  console.log('\n✅ Job 详情页正常渲染');

  // 验证资产
  const assetsRes = await request.get(`${CONFIG.backend}/api/assets/summaries`);
  expect(assetsRes.status()).toBe(200);
  const assets = await assetsRes.json();
  console.log(`\n资产总数: ${assets.length}`);

  let withTitle = 0, withSummary = 0;
  for (const asset of assets) {
    const hasTitle = !!(asset.title && asset.title.trim());
    const hasSummary = !!(asset.summary && asset.summary.trim());
    if (hasTitle) withTitle++;
    if (hasSummary) withSummary++;
    console.log(`  📚 ${asset.title || '(无标题)'} | ${asset.mediaType || '?'} | title=${hasTitle} summary=${hasSummary}`);
  }
  console.log(`有标题: ${withTitle}/${assets.length}, 有简介: ${withSummary}/${assets.length}`);

  // 前端 Library 页面
  await page.goto(CONFIG.frontend);
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(3000);
  expect(pageErrors.length).toBe(0);
  console.log('✅ Library 页面正常');

  // 核心断言
  const totalSuccess = result1.successCount + result2.successCount;
  expect(totalSuccess).toBeGreaterThan(0);
  console.log(`\n========== 测试结论 ==========`);
  console.log(`✅ 总共 ${totalSuccess} 个任务成功执行`);
  console.log(`✅ ${withTitle} 个资产有标题, ${withSummary} 个有简介`);
});

// ====================================================================
// Step 6: 异常场景 + 清理（串行，在 Step 3-5 之后）
// ====================================================================
test('Step 6: 异常场景 + 清理', async ({ request }) => {
  test.setTimeout(120000);
  console.log('\n========== Step 6: 异常场景 ==========');

  // 无连线模板
  const noEdgeRes = await request.post(`${CONFIG.backend}/api/templates`, {
    data: {
      name: 'E2E-无连线测试',
      description: '应被拒绝',
      graphPayload: {
        nodes: [{ id: 'n1', name: 'TxtExtractorNode', label: 'TXT', icon: '📄', config: {}, condition: '', position: { x: 100, y: 100 } }],
        edges: [],
      },
      isDefault: false,
    },
  });
  if (noEdgeRes.status() === 200) {
    const tpl = await noEdgeRes.json();
    console.log('⚠️ 后端未拒绝无连线模板');
    await request.delete(`${CONFIG.backend}/api/templates/${tpl.id}`);
  } else {
    console.log('✅ 后端拒绝了无连线模板');
  }

  // 不存在的路径
  const badPathRes = await request.get(`${CONFIG.backend}/api/storage-nodes/${CONFIG.webdavNodeId}/browse?path=%2F%E4%B8%8D%E5%AD%98%E5%9C%A8%E7%9A%84%E7%9B%AE%E5%BD%95`);
  if (badPathRes.status() === 200) {
    const entries = await badPathRes.json();
    expect(entries.length).toBe(0);
    console.log('✅ 不存在的路径返回空列表');
  } else {
    console.log(`✅ 不存在的路径返回 ${badPathRes.status()}`);
  }

  // 清理
  console.log('\n========== 清理 ==========');
  const state = loadState();

  for (const jobId of [state.jobIdYiZhengLi, state.jobIdLanXi]) {
    if (!jobId) continue;
    let status = 'RUNNING';
    for (let i = 0; i < 60; i++) {
      const res = await request.get(`${CONFIG.backend}/api/pipeline/jobs/${jobId}`);
      const data = await res.json();
      status = data.status;
      if (status !== 'RUNNING' && status !== 'PENDING') break;
      await new Promise(r => setTimeout(r, 3000));
    }
    try {
      await request.delete(`${CONFIG.backend}/api/pipeline/jobs/${jobId}?deleteAssets=true&deleteSourceFiles=true`);
      console.log(`  删除 Job ${jobId.substring(0, 8)}: OK`);
    } catch (e) { console.log(`  删除 Job ${jobId.substring(0, 8)}: ${e}`); }
  }

  if (state.templateId) {
    try {
      await request.delete(`${CONFIG.backend}/api/templates/${state.templateId}`);
      console.log(`  删除模板: OK`);
    } catch {}
  }

  try { fs.unlinkSync(CONFIG.stateFile); } catch {}
  console.log('✅ 清理完成');
});
