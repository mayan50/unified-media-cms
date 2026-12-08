/**
 * DEV-04 — Pipeline Run 运行历史与可观测性
 * DEV-06D.2 — Run 取消交互（场景 22-46）
 *
 * 全部使用 page.route() 模拟后端 API，不依赖真实 WebDAV/Ollama/数据库/已有数据。
 * 覆盖：历史顺序、默认选中最新 Run 与 URL 同步、旧 Run 切换、直连合法 runId、
 * 非法/跨 Job runId 回退、FAILED 错误展示、QUEUED 无 startedAt、快照脱敏、
 * 开始新运行自动选中新 Run、FAILED Task 重试刷新、空状态、慢响应竞态、
 * 取消按钮状态矩阵、取消确认对话框（原因/trim/空原因/防连点）、
 * 取消响应 A-F（QUEUED→CANCELLED / RUNNING→CANCELLING / 幂等 / 400 / 404|409 / 网络错误）、
 * CANCELLING 不填 finishedAt 且保持轮询、终态停轮询、非选中 Run 隔离、
 * 面板取消细节、任务表 CANCELLED 筛选与活跃禁用、头部互斥规则。
 */
import { test, expect, type Page, type Route } from '@playwright/test';

/**
 * 本组测试完全使用 page.route() 模拟后端 API，不需要后端；
 * 前端页面由 Playwright webServer（vite preview）自动启动和停止。
 * 运行方式：npm run test:e2e:run-history（先 build 再用专用 config 执行）。
 */
const API = '**/api/**';
function warningTask(overrides:Record<string,unknown>={}){return makeTask({status:'WARN',warning:{fingerprint:'a'.repeat(32),acknowledgedAt:null},organizationOutcome:{information:{fields:[],format:'TXT',bytes:500,chapters:3,assistance:'CONFLICT'},metadata:{sources:[],supplements:[],searches:[]},images:{}},...overrides})}
for(const width of [1440,390])test(`警告闭环：警告单列、不同颜色、单个消除与刷新 ${width}`,async({page})=>{
 const state={runs:[makeRun({status:'PENDING_ARBITRATION',taskCount:3,taskCounts:{WARN:1,SUCCESS:1,PENDING_ARBITRATION:1}})],tasks:[warningTask(),makeTask({id:TASK_B,status:'PENDING_ARBITRATION'}),makeTask({id:TASK_C,status:'SUCCESS'})]}
 installMocks(page,state);await page.setViewportSize({width,height:1000});await page.goto(`/workshop/pipeline/jobs/${JOB_ID}`)
 const summary=page.locator('.outcome-summary'),table=page.locator('.rt-panel')
 await expect(summary.getByRole('button',{name:'成功 1',exact:true})).toBeVisible()
 await expect(summary.getByRole('button',{name:'警告 1',exact:true})).toBeVisible()
 await expect(page.getByTestId('completed-file-count')).toHaveText('已完成 2 / 3')
 const badges=await table.locator('.rt-status').evaluateAll(elements=>elements.map(el=>({text:el.textContent?.trim(),color:getComputedStyle(el).backgroundColor})))
 expect(badges.find(b=>b.text==='警告')?.color).not.toBe(badges.find(b=>b.text==='待裁决')?.color)
 await expect(table.getByRole('button',{name:'消除本次警告（1）',exact:true})).toBeVisible()
 await expect(table.getByRole('button',{name:'消除警告',exact:true}).locator('svg')).toBeVisible()
 await page.screenshot({path:`/tmp/cms-warning-run-${width}.png`,fullPage:true})
 await table.getByRole('button',{name:'消除警告',exact:true}).click()
 await expect(table.locator('.rt-status').filter({hasText:'警告'})).toHaveCount(0)
 await expect(table.locator('.rt-status').filter({hasText:'成功'})).toHaveCount(2)
 await expect(table.locator('.rt-reminder')).toHaveCount(0)
 await page.reload();await expect(table.locator('.rt-status').filter({hasText:'成功'})).toHaveCount(2)
 expect(await table.evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
 await table.locator('.rt-detail-action').first().click()
 await expect(page.getByText(/警告已消除 ·/)).toBeVisible()
 await expect(page.locator('.book-results')).toContainText('AI 判断与现有身份不同')
 await page.screenshot({path:`/tmp/cms-warning-acknowledged-${width}.png`,fullPage:true})
})
test('警告闭环：跨页批次消除、冲突后刷新、其他运行不受影响',async({page})=>{
 const tasks=Array.from({length:52},(_,i)=>warningTask({id:`warning-${i}`,filePath:`/books/批次${i}.txt`}))
 tasks.push(warningTask({id:'other-warning',runId:RUN_OLD}))
 const state={runs:runsDefault(),tasks};installMocks(page,state)
 let conflict=true,requests=0
 await page.route('**/api/pipeline/runs/*/warnings/acknowledge',async route=>{requests++;if(conflict){conflict=false;return route.fulfill({status:409,contentType:'application/json',body:JSON.stringify({message:'警告列表已变化，请刷新后重试'})})}return route.fallback()})
 await page.goto(`/workshop/pipeline/jobs/${JOB_ID}`);const table=page.locator('.rt-panel')
 await expect(table.locator('.rt-tr')).toHaveCount(50)
 await table.getByRole('button',{name:'消除本次警告（52）',exact:true}).click()
 await expect(page.getByText('警告列表已变化，请刷新后重试',{exact:true})).toBeVisible()
 await expect(table.locator('.rt-status').filter({hasText:'警告'})).toHaveCount(50)
 await table.getByRole('button',{name:'消除本次警告（52）',exact:true}).click()
 await expect(table.locator('.rt-status').filter({hasText:'成功'})).toHaveCount(50)
 await table.locator('.rt-pagination button').filter({hasText:/^2$/}).click()
 await expect(table.locator('.rt-status').filter({hasText:'成功'})).toHaveCount(2)
 expect(requests).toBe(2);expect((state.tasks.find(item=>item.id==='other-warning')?.warning as {acknowledgedAt:null}).acknowledgedAt).toBeNull()
})
test('警告闭环：请求失败保留警告且可重试',async({page})=>{
 installMocks(page,{runs:runsDefault(),tasks:[warningTask()]});let fail=true
 await page.route('**/api/pipeline/warnings/acknowledge',route=>{if(fail){fail=false;return route.fulfill({status:503,contentType:'application/json',body:JSON.stringify({message:'暂时无法保存确认'})})}return route.fallback()})
 await page.goto(`/workshop/pipeline/jobs/${JOB_ID}`);const table=page.locator('.rt-panel')
 await table.getByRole('button',{name:'消除警告',exact:true}).click()
 await expect(page.getByText('未能消除警告，请重试',{exact:true})).toBeVisible();await expect(table.locator('.rt-status')).toHaveText('警告')
 await table.getByRole('button',{name:'消除警告',exact:true}).click();await expect(table.locator('.rt-status')).toHaveText('成功')
})
test('警告闭环：确认响应丢失时只读查证，不误报失败或重复写入',async({page})=>{
 const state={runs:runsDefault(),tasks:[warningTask()]};installMocks(page,state);let writes=0
 await page.route('**/api/pipeline/warnings/acknowledge',async route=>{writes++;state.tasks[0]!.warning={fingerprint:'a'.repeat(32),acknowledgedAt:iso(10)};await route.abort('failed')})
 await page.goto(`/workshop/pipeline/jobs/${JOB_ID}`);await page.locator('.rt-panel').getByRole('button',{name:'消除警告',exact:true}).click()
 await expect(page.getByText('警告已消除',{exact:true})).toBeVisible();await expect(page.locator('.rt-status')).toHaveText('成功');expect(writes).toBe(1)
})
for(const view of ['card','table'])test(`警告闭环：任务总列表勾选批量 ${view}`,async({page})=>{
 const state={runs:runsDefault(),tasks:[warningTask(),warningTask({id:TASK_B}),makeTask({id:TASK_C,status:'PENDING_ARBITRATION'})]};installMocks(page,state)
 await page.goto(`/workshop/pipeline/tasks?view=${view}`)
 const select=page.getByRole('checkbox');
 if(view==='card'){await expect(select).toHaveCount(3);await page.locator('.task-card').first().hover();await select.first().check()}
 await expect(select).toHaveCount(4);await select.first().check()
 await page.getByRole('button',{name:'消除所选警告（2）',exact:true}).click()
 await expect(page.getByRole('button',{name:'消除所选警告（2）',exact:true})).toHaveCount(0)
 expect((state.tasks[0]?.warning as {acknowledgedAt:string}).acknowledgedAt).toBeTruthy();expect(state.tasks[2]?.status).toBe('PENDING_ARBITRATION')
})
for(const width of [1440,390])test(`完成含提醒计数明确，动作列固定对齐 ${width}`,async({page})=>{
 const tasks=[makeTask({status:'PENDING_ARBITRATION',filePath:'/books/候选待确认.txt'}),
  makeTask({id:TASK_B,status:'WARN',filePath:'/books/已保存但有提醒.txt',organizationOutcome:{information:{assistance:'CONFLICT'}}}),
  makeTask({id:TASK_C,status:'SUCCESS',filePath:'/books/已完成.txt'})]
 await installMocks(page,{runs:[makeRun({status:'PENDING_ARBITRATION',taskCount:3,taskCounts:{PENDING_ARBITRATION:1,WARN:1,SUCCESS:1}})],tasks})
 await page.setViewportSize({width,height:950});await page.goto(`/workshop/pipeline/jobs/${JOB_ID}`)
 await expect(page.getByTestId('completed-file-count')).toHaveText('已完成 2 / 3')
 await expect(page.locator('.rt-reminder')).toContainText('AI 判断与现有身份不同')
 const details=page.locator('.rt-detail-action');await expect(details).toHaveCount(3)
 const boxes=await details.evaluateAll(elements=>elements.map(el=>({x:el.getBoundingClientRect().x,width:el.getBoundingClientRect().width})))
 expect(Math.max(...boxes.map(b=>b.x))-Math.min(...boxes.map(b=>b.x))).toBeLessThan(1)
 expect(new Set(boxes.map(b=>b.width)).size).toBe(1)
 await expect(page.locator('.rt-panel .mdi-dots-vertical')).toHaveCount(0)
 expect(await page.locator('.rt-panel').evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
 await page.screenshot({path:`/tmp/cms-clarity-outcome-${width}.png`,animations:'disabled'})
 await details.nth(1).click();await expect(page).toHaveURL(new RegExp('/tasks/'+TASK_B))
})
test('文件优先布局：桌面摘要左置，窄屏文件先显示', async ({page}, testInfo) => {
  installMocks(page, {runs:runsDefault(), tasks:tasksDefault()});
  for (const width of [1440,390]) {
    await page.setViewportSize({width,height:1000});
    await page.goto(`/workshop/pipeline/jobs/${JOB_ID}`);
    await expect(page.locator('.ro-status')).toBeVisible();
    const summary=await page.locator('.jd-overview-card').boundingBox();
    const files=await page.locator('.jd-task-card').boundingBox();
    expect(summary).not.toBeNull();expect(files).not.toBeNull();
    if(width===1440){
      expect(summary!.x+summary!.width).toBeLessThan(files!.x);
      expect(Math.abs(summary!.y-files!.y)).toBeLessThan(3);
    }else{
      expect(files!.y).toBeLessThan(summary!.y);
      expect(await page.locator('.jd-page').evaluate(el=>el.scrollWidth<=el.clientWidth+2)).toBe(true);
    }
    await page.screenshot({path:testInfo.outputPath(`files-first-${width}.png`),fullPage:true});
  }
});
const BASE = '';
test.beforeEach(async({page})=>{
  await page.routeWebSocket('**/ws',socket=>socket.close())
  await page.route('https://fonts.googleapis.com/**',route=>route.abort());await page.route('https://fonts.gstatic.com/**',route=>route.abort())
})
test.afterEach(async({page})=>{await page.unrouteAll({behavior:'ignoreErrors'});await page.close()})


// ==================== 测试常量 ====================
const JOB_ID = '11111111-1111-1111-1111-111111111111';
const RUN_LATEST = '22222222-2222-2222-2222-222222222222';
const RUN_OLD = '33333333-3333-3333-3333-333333333333';
const RUN_CROSS = '44444444-4444-4444-4444-444444444444';  // 属于其他 Job
const TASK_A = '55555555-5555-5555-5555-555555555555';
const TASK_B = '66666666-6666-6666-6666-666666666666';
const TASK_C = '77777777-7777-7777-7777-777777777777';     // 旧 Run Task（竞态/重试用）

function iso(offsetMinutes: number): string {
  return new Date(Date.UTC(2026, 8, 6, 8, 0, 0) + offsetMinutes * 60000).toISOString();
}

function makeRun(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id: RUN_LATEST, jobId: JOB_ID, status: 'FAILED', triggerType: 'MANUAL',
    inputPathSnapshot: '/library/', sourceFileActionSnapshot: 'NONE',
    startedAt: iso(0), finishedAt: iso(10), errorMessage: '节点执行失败: Ollama 不可达',
    statusMessage: null, taskCount: 2, createdAt: iso(0), updatedAt: iso(10),
    ...overrides,
  };
}

function makeRunDetail(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    ...makeRun(overrides),
    executionGraphSnapshot: {
      nodes: [
        { id: 'n1', name: 'FileSourceNode', config: { sourcePath: { path: '/library/' } } },
        { id: 'n2', name: 'BookTextAnalyzerNode', config: { apiKey: 'x', password: 'x', token: 'x' } },
      ],
      edges: [{ source: 'n1', target: 'n2' }],
    },
    inputStorageNodeIdSnapshot: '88888888-8888-8888-8888-888888888888',
    jobConfigsSnapshot: {
      metadataProviders: { catalog: { enabled: true } },
      llmCredential: 'cred-999', API_KEY: 'sk-leak-me',
    },
  };
}

function makeTask(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id: TASK_A, jobId: JOB_ID, runId: RUN_LATEST, filePath: '/library/book-a.txt',
    assetId: null, status: 'SUCCESS', scrapeStatus: null, lastCompletedNode: 'ArchiveNode',
    errorMessage: null, createdAt: iso(1), updatedAt: iso(5),
    ...overrides,
  };
}

function runsDefault(): Record<string, unknown>[] {
  return [
    makeRun(),
    makeRun({ id: RUN_OLD, status: 'SUCCESS', errorMessage: null, triggerType: 'CRON', startedAt: iso(-30), finishedAt: iso(-20), taskCount: 1, createdAt: iso(-30) }),
  ];
}

function tasksDefault(): Record<string, unknown>[] {
  return [
    makeTask({ status: 'FAILED', errorMessage: '节点执行失败: Ollama 不可达', lastCompletedNode: null, updatedAt: iso(9) }),
    makeTask({ id: TASK_B, status: 'SUCCESS', filePath: '/library/book-b.txt' }),
  ];
}

function installMocks(pg: Page, st: { runs: Record<string, unknown>[]; tasks: Record<string, unknown>[] }) {
  async function replyJson(route: Route, body: unknown, status = 200) {
    await route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
  }
  pg.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    const path = url.pathname;
    const method = route.request().method();
    const outstanding=(runId:string)=>st.tasks.filter(task=>task.runId===runId&&task.status==='WARN'&&!(task.warning as {acknowledgedAt?:string}|undefined)?.acknowledgedAt)
    const runWarnings=path.match(/^\/api\/pipeline\/runs\/([^/]+)\/warnings$/)
    if(runWarnings&&method==='GET')return replyJson(route,{token:'b'.repeat(64),count:outstanding(runWarnings[1]!).length})
    const clearRun=path.match(/^\/api\/pipeline\/runs\/([^/]+)\/warnings\/acknowledge$/)
    if(clearRun&&method==='POST'){
      const affected=outstanding(clearRun[1]!);affected.forEach(task=>{task.warning={...(task.warning as object),acknowledgedAt:iso(10)}})
      return replyJson(route,{acknowledged:affected.length})
    }
    if(path==='/api/pipeline/warnings/acknowledge'&&method==='POST'){
      const {items}=route.request().postDataJSON() as {items:{taskId:string;fingerprint:string}[]}
      for(const selected of items){const task=st.tasks.find(task=>task.id===selected.taskId);if(task)task.warning={...(task.warning as object),acknowledgedAt:iso(10)}}
      return replyJson(route,{acknowledged:items.length})
    }
    if(path==='/api/pipeline/tasks'&&method==='GET')return replyJson(route,{items:st.tasks,total:st.tasks.length,page:1,size:20})
    const rawTask=path.match(/^\/api\/pipeline\/tasks\/([^/]+)$/)
    if(rawTask&&method==='GET')return replyJson(route,st.tasks.find(task=>task.id===rawTask[1])||{},st.tasks.some(task=>task.id===rawTask[1])?200:404)
    if (path === `/api/pipeline/jobs/${JOB_ID}` && method === 'GET') {
      return replyJson(route, { id: JOB_ID, name: 'E2E 运行历史作业', status: 'FAILED', errorMessage: null,
        executionGraph: { nodes: [] }, inputStorageNodeId: null, inputPathText: '/library/',
        sourceFileAction: 'NONE', triggerMode: 'MANUAL', createdAt: iso(0), updatedAt: iso(10) });
    }
    if (path === `/api/pipeline/jobs/${JOB_ID}/runs` && method === 'GET') {
      const page = Number(url.searchParams.get('page') || 1)
      const size = Number(url.searchParams.get('size') || 20)
      return replyJson(route, { items: st.runs.slice((page-1)*size,page*size), total: st.runs.length, page, size });
    }
    const runDetail = path.match(/^\/api\/pipeline\/runs\/([^/]+)$/);
    if (runDetail && method === 'GET') {
      const run = st.runs.find(r => r.id === runDetail[1]);
      if (!run || (run.jobId as string) !== JOB_ID) return replyJson(route, { error: 'Not Found' }, 404);
      return replyJson(route, makeRunDetail({ ...run }));
    }
    const runTasks = path.match(/^\/api\/pipeline\/runs\/([^/]+)\/tasks$/);
    if (runTasks && method === 'GET') {
      const run = st.runs.find(r => r.id === runTasks[1]);
      if (!run || (run.jobId as string) !== JOB_ID) return replyJson(route, { error: 'Not Found' }, 404);
      const search = (url.searchParams.get('search') || '').toLowerCase(), status = url.searchParams.get('status') || '';
      const items = st.tasks.filter(t => t.runId === runTasks[1] && (!search || String(t.filePath || '').toLowerCase().includes(search)) && (!status || (status==='SUCCESS'?t.status==='SUCCESS'||(t.status==='WARN'&&Boolean((t.warning as {acknowledgedAt?:string}|undefined)?.acknowledgedAt)):status==='WARN'?t.status==='WARN'&&!(t.warning as {acknowledgedAt?:string}|undefined)?.acknowledgedAt:t.status===status)));
      const page = Number(url.searchParams.get('page') || 1), size = Number(url.searchParams.get('size') || 50);
      return replyJson(route, { items: items.slice((page-1)*size,page*size), total: items.length, page, size,
        nodeLabels: { ArchiveNode: '归档写入', BookTextAnalyzerNode: '小说文本分析' } });
    }
    if (path === `/api/pipeline/jobs/${JOB_ID}/start` && method === 'POST') {
      const newRun = makeRun({ id: '99999999-9999-9999-9999-999999999999', status: 'QUEUED', errorMessage: null, startedAt: null, finishedAt: null, taskCount: 0, createdAt: iso(60) });
      st.runs.unshift(newRun);
      return replyJson(route, { jobId: JOB_ID, runId: newRun.id as string, status: 'QUEUED' });
    }
    if (path === `/api/pipeline/jobs/${JOB_ID}/continue` && method === 'POST') {
      const cr = st.runs.find(r => r.id === RUN_LATEST);
      if (cr) { cr.status = 'RUNNING'; cr.finishedAt = null; cr.errorMessage = null; }
      return replyJson(route, { jobId: JOB_ID, runId: RUN_LATEST, status: 'RUNNING' });
    }
    const retry = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/retry$/);
    if (retry && method === 'POST') {
      const task = st.tasks.find(t => t.id === retry[1]);
      if (task) { task.status = 'PENDING'; task.errorMessage = null; }
      return replyJson(route, { taskId: retry[1], status: 'RETRYING' });
    }
    const neighbors = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/neighbors$/);
    if (neighbors && method === 'GET') {
      const current = st.tasks.find(t => t.id === neighbors[1]);
      const siblings = st.tasks.filter(t => t.runId === current?.runId);
      const index = siblings.findIndex(t => t.id === neighbors[1]);
      return replyJson(route, {previous: index > 0 ? siblings[index-1] : null, next: index >= 0 ? siblings[index+1] ?? null : null});
    }
    const taskDetail = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/detail$/);
    if (taskDetail && method === 'GET') {
      const tid = taskDetail[1];
      const task = st.tasks.find(t => t.id === tid);
      // ★ DEV-04.2A：Task 存在时完整保留其字段（runId/jobId 等），
      //   makeTask() 仅负责补齐缺失的默认值；否则 T1 会被错误返回成 RUN_LATEST，
      //   生产代码按 Task 实际归属加载错误 Run，"下一项"正确禁用导致场景 18 失败。
      const detailTask: Record<string, unknown> = task
        ? { ...makeTask(task) }
        : makeTask({ id: tid, filePath: '/default.txt' });
      return replyJson(route, { task: detailTask,
        asset: { id: 'a1', title: '文件', mediaType: 'BOOK', publishYear: null, coverUrl: null,
                 originalTitle: null, tagline: null, summary: null, lockedFields: [], createdAt: iso(0), updatedAt: iso(1) },
        bookDetail: null, creators: [], tags: [], categories: [], externalIds: [], nodeLogs: [] });
    }
    if (path.match(/^\/api\/pipeline\/tasks\/[^/]+\/logs$/) && method === 'GET') {
      return replyJson(route, []);
    }
    if (path.match(/^\/api\/pipeline\/tasks\/[^/]+\/asset-decisions$/) && method === 'GET') {
      return replyJson(route, []);
    }
    return replyJson(route, {});
  });
}



test.describe('Run 运行历史与可观测性', () => {
  test('翻到只剩一笔的历史末页，仍可返回首页', async ({page}) => {
    const runs = Array.from({length:21},(_,i)=>makeRun({id:i===0?RUN_LATEST:`run-history-${i}`}))
    await installMocks(page, {runs, tasks:[]})
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}`)
    const pagination = page.locator('.rh-pagination')
    await pagination.getByRole('button').filter({hasText:/^2$/}).click()
    await expect(page.locator('.rh-item')).toHaveCount(1)
    await pagination.getByRole('button').filter({hasText:/^1$/}).click()
    await expect(page.locator('.rh-item')).toHaveCount(20)
  })
  test('返回运行保留搜索，待裁决显示挂起节点与中文状态',async({page})=>{
    const tasks=[makeTask({status:'PENDING_ARBITRATION',scrapeStatus:'MULTI_RESULT',lastCompletedNode:'豆瓣元数据',pendingNodeLabel:'晋江元数据'})]
    await installMocks(page,{runs:runsDefault(),tasks})
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}?runId=${RUN_LATEST}`)
    const table=page.locator('.rt-panel')
    await expect(table).toContainText('晋江元数据');await expect(table).not.toContainText('豆瓣元数据')
    await expect(table).toContainText('需要确认资料');await expect(table).not.toContainText('MULTI_RESULT')
    await table.getByRole('textbox').fill('book-a')
    await expect(table.locator('.rt-tr')).toHaveCount(1)
    await table.getByRole('button',{name:'book-a.txt',exact:true}).click()
    await page.getByRole('dialog').getByRole('button',{name:'关闭',exact:true}).click()
    await page.getByRole('button',{name:'返回运行',exact:true}).click()
    await expect(table.getByRole('textbox')).toHaveValue('book-a')
    await page.reload();await expect(table.getByRole('textbox')).toHaveValue('book-a')
  })
  test('任务返回和刷新保留运行第二页，不重置到第一页',async({page})=>{
    const tasks=Array.from({length:125},(_,i)=>makeTask({id:`task-${i}`,filePath:`/library/book-${i}.txt`,status:'SUCCESS',errorMessage:null}))
    await installMocks(page,{runs:runsDefault(),tasks})
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}?runId=${RUN_LATEST}`)
    const table=page.locator('.rt-panel')
    await table.getByLabel('每页显示条数').selectOption('100')
    await table.locator('.rt-pagination button').filter({hasText:/^2$/}).click()
    await table.getByRole('button',{name:'book-100.txt',exact:true}).click()
    await page.getByRole('button',{name:'返回运行',exact:true}).click()
    await expect(table.getByLabel('每页显示条数')).toHaveValue('100')
    await expect(table.getByRole('button',{name:'book-100.txt',exact:true})).toBeVisible()
    await expect(table.getByRole('button',{name:'book-0.txt',exact:true})).toHaveCount(0)
    await page.reload()
    await expect(table.getByRole('button',{name:'book-100.txt',exact:true})).toBeVisible()
  })
  test('运行搜索覆盖分页外文件，状态筛选由后端返回且不跨运行',async({page})=>{
    const tasks=Array.from({length:125},(_,i)=>makeTask({id:`task-${i}`,filePath:`/library/book-${i}.txt`,status:i===110?'FAILED':'SUCCESS'}))
    await installMocks(page,{runs:runsDefault(),tasks})
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}?runId=${RUN_LATEST}`)
    const table=page.locator('.rt-panel')
    await expect(table.locator('.rt-tr')).toHaveCount(50)
    await table.getByRole('textbox').fill('book-110')
    await expect(table.locator('.rt-tr')).toHaveCount(1)
    await expect(table).toContainText('book-110.txt')
    await expect(table.getByText('总计：1 条任务',{exact:true})).toBeVisible()
    await table.getByRole('textbox').fill('不存在')
    await expect(table.locator('.rt-tr')).toHaveCount(0)
  })
  test('整次结果统计不随分页或搜索改变，点击统计筛选对应文件',async({page})=>{
    const tasks=Array.from({length:53},(_,i)=>makeTask({id:`task-${i}`,filePath:`/library/book-${i}.txt`,status:i<51?'SUCCESS':'WARN'}))
    await installMocks(page,{runs:[makeRun({status:'WARN',taskCount:53,taskCounts:{SUCCESS:51,WARN:2}})],tasks})
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}?runId=${RUN_LATEST}`)
    const summary=page.locator('.outcome-summary'),table=page.locator('.rt-panel')
    await expect(summary).toContainText('53 个文件');await expect(table.locator('.rt-tr')).toHaveCount(50)
    await expect(page.getByTestId('completed-file-count')).toHaveText('已完成 53 / 53')
    await summary.getByRole('button',{name:'警告 2',exact:true}).click()
    await expect(table.locator('.rt-tr')).toHaveCount(2);await expect(summary).toContainText('53 个文件')
    await summary.getByRole('button',{name:'成功 51',exact:true}).click()
    await expect(table.locator('.rt-tr')).toHaveCount(50);await expect(table.locator('.rt-status').filter({hasText:'警告'})).toHaveCount(0)
    await expect(summary).toContainText('53 个文件')
    await table.getByRole('textbox').fill('不存在');await expect(table.locator('.rt-tr')).toHaveCount(0)
    await expect(summary).toContainText('53 个文件')
    await page.screenshot({path:'../data/acceptance-20261023/experience/run-whole-summary.png',animations:'disabled'})
  })
  test('成果页以业务进度为主，诊断按需打开，工作台不再跳旧模板', async ({ page }) => {
    const fixture = { runs: runsDefault(), tasks: [makeTask({status:'SUCCESS',errorMessage:null})] }
    await installMocks(page, fixture)
    await page.goto(`${BASE}/workshop/pipeline/tasks/${TASK_A}?jobId=${JOB_ID}&runId=${RUN_LATEST}`, {waitUntil:'domcontentloaded'})
    await expect(page.getByRole('heading', {name:'文件',exact:true})).toBeVisible()
    const history=page.getByTestId('node-attempt-timeline')
    await expect(history).toBeVisible()
    await expect(page.locator('.rd-process h2')).toBeVisible()
    await expect(page.locator('.rd-meta')).not.toContainText('BOOK')
    await expect(page.getByTestId('asset-decision-panel')).toHaveCount(0)
    await expect(history.locator('summary')).toHaveCount(0)
    await page.getByRole('button',{name:'工作台',exact:true}).last().click()
    await expect(page).toHaveURL(/\/workshop\/files(?:\?|$)/)
    await expect(page.getByRole('heading',{name:'模板编排'})).toHaveCount(0)
  })
  test('失败成果保留错误信息并可查看诊断', async ({ page }) => {
    await installMocks(page, {runs:runsDefault(),tasks:tasksDefault()})
    await page.goto(`${BASE}/workshop/pipeline/tasks/${TASK_A}?jobId=${JOB_ID}&runId=${RUN_LATEST}`, {waitUntil:'domcontentloaded'})
    await expect(page.getByRole('heading',{name:'文件',exact:true})).toBeVisible()
    await expect(page.locator('.rd-detail-value.err')).toBeVisible()
    await expect(page.locator('.rd-detail-value.err')).toContainText('Ollama 不可达')
    await expect(page.getByTestId('node-attempt-timeline')).toBeVisible()
    await expect(page.locator('.rd-process h2')).toBeVisible()
  })
  let state: { runs: Record<string, unknown>[]; tasks: Record<string, unknown>[] };

  test.beforeEach(async ({ page }) => {
    await page.unrouteAll(); // 清除上一个测试遗留的 route handler
    // unrouteAll also removes the file-level font guards. Keep screenshots local and deterministic.
    await page.route('https://fonts.googleapis.com/**',route=>route.abort());await page.route('https://fonts.gstatic.com/**',route=>route.abort())
    state = { runs: runsDefault(), tasks: tasksDefault() };
    await installMocks(page, state);
  });

  async function gotoJob(pg: Page, extraQuery = '') {
    // 先落在一个空白历史页，使 Job 页成为第二条历史记录，
    // 这样 goBack() 一定有明确的上一条（空白页），断言历史栈语义更可靠
    await pg.goto('about:blank');
    await pg.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}${extraQuery}`,{waitUntil:'domcontentloaded'});
    // 等待任一关键区块渲染（历史项/空态/右侧面板），不依赖 networkidle（WS 会干扰）
    await pg.waitForSelector('.rh-item, .rh-empty, .ro-panel', { timeout: 15000 });
  }

  for(const [width,theme] of [[1440,'dark'],[390,'light']] as const){
    test('处理详情按问题定位文件、精简摘要与宽窄布局 '+width,async({page})=>{
      await page.addInitScript(mode=>localStorage.setItem('theme',mode),theme)
      await page.setViewportSize({width,height:950});let writes=0
      page.on('request',r=>{if(new URL(r.url()).pathname.startsWith('/api/')&&r.method()!=='GET')writes++})
      state.runs[0]=makeRun({status:'PENDING_ARBITRATION',errorMessage:null})
      state.tasks=[makeTask({status:'PENDING_ARBITRATION',pendingNodeLabel:'晋江元数据'}),makeTask({id:TASK_B,status:'SUCCESS',filePath:'/library/book-b.txt'})]
      await gotoJob(page)
      await expect(page.locator('.ro-config-header')).toHaveCount(0)
      await expect(page.locator('.ro-config-body')).toHaveCount(0)
      await expect(page.locator('.jd-header')).not.toContainText(JOB_ID.substring(0,8))
      await page.getByRole('button',{name:'查看待裁决文件',exact:true}).click()
      await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(1)
      await expect(page.locator('.rt-panel')).toContainText('book-a.txt')
      await expect(page.locator('.rt-panel')).not.toContainText('book-b.txt')
      await expect(page.locator('.jd-task-card')).toBeFocused()
      const positions=await Promise.all(['.jd-overview-card','.jd-task-card','.jd-left'].map(s=>page.locator(s).boundingBox()))
      if(width>=1000){expect(positions[2]!.x+positions[2]!.width).toBeLessThanOrEqual(positions[1]!.x);expect(Math.abs(positions[0]!.y-positions[1]!.y)).toBeLessThan(2)}
      else expect(positions[1]!.y).toBeLessThan(positions[2]!.y)
      await expect(page.locator('.ro-panel')).toContainText('保留原件（不移动、不删除）')
      await expect(page.locator('.ro-panel')).not.toContainText(RUN_LATEST)
      await expect(page.locator('.ro-panel')).not.toContainText(JOB_ID)
      await page.screenshot({path:'../data/acceptance-20261018/run-detail-'+width+'.png',animations:'disabled'})
      expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
      await page.locator('.rh-item').nth(1).focus();await page.locator('.rh-item').nth(1).press('Enter')
      await expect(page.locator('.ro-status')).toContainText('成功')
      await expect(page.getByRole('button',{name:'查看待裁决文件',exact:true})).toHaveCount(0)
      expect(writes).toBe(0)
    })
  }

  test('1. Run 历史按返回顺序展示（最新在前）', async ({ page }) => {
    await gotoJob(page, );
    const items = page.locator('.rh-item');
    await expect(items).toHaveCount(2);
    await expect(items.first()).toContainText('失败');
    await expect(items.nth(1)).toContainText('成功');
  });
  test('恢复左侧运行历史、右侧任务详情，状态不竖向断行',async({page})=>{
    await page.setViewportSize({width:1440,height:900})
    await gotoJob(page)
    await expect(page.locator('.jd-task-card')).toBeVisible()
    await expect.poll(async()=>{
      const right=(await page.locator('.jd-right').boundingBox())!,table=(await page.locator('.jd-task-card').boundingBox())!
      return table.width/right.width
    }).toBeGreaterThan(.95)
    await expect.poll(async()=>{
      const left=(await page.locator('.jd-left').boundingBox())!,table=(await page.locator('.jd-task-card').boundingBox())!
      return left.x+left.width-table.x
    }).toBeLessThan(2)
    expect(await page.locator('.rt-status').first().evaluate(el=>getComputedStyle(el).whiteSpace)).toBe('nowrap')
  })
  test('终态通知先于数据库提交，详情短暂仍活动时恢复轮询并最终一致',async({page})=>{
    state.runs[0]=makeRun({status:'RUNNING',finishedAt:null,errorMessage:null})
    let sendTerminal:(()=>void)|undefined,notified=false,afterNoticeReads=0
    await page.routeWebSocket('**/ws',socket=>{
      socket.onMessage(frame=>{
        const text=String(frame)
        if(text.startsWith('CONNECT'))socket.send('CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\0')
        if(text.startsWith('SUBSCRIBE')&&text.includes(`destination:/topic/job/${JOB_ID}`)){
          const subscription=/\nid:([^\n]+)/.exec(text)?.[1]
          sendTerminal=()=>{
            notified=true
            socket.send(`MESSAGE\nsubscription:${subscription}\nmessage-id:finish-test\ndestination:/topic/job/${JOB_ID}\n\n${JSON.stringify({type:'runStatusChanged',runId:RUN_LATEST,jobId:JOB_ID,status:'SUCCESS'})}\0`)
          }
        }
      })
    })
    await page.route(`**/api/pipeline/runs/${RUN_LATEST}`,route=>{
      const stale=notified&&++afterNoticeReads===1
      const data=makeRunDetail({...state.runs[0],...(stale?{status:'RUNNING',finishedAt:null}:{})})
      return route.fulfill({json:data})
    })
    await gotoJob(page,`?runId=${RUN_LATEST}`)
    await expect(page.locator('.ro-status')).toHaveText('执行中')
    await expect.poll(()=>!!sendTerminal).toBe(true)
    state.runs[0]=makeRun({status:'SUCCESS',finishedAt:iso(10),errorMessage:null})
    sendTerminal!()
    await expect.poll(()=>afterNoticeReads).toBeGreaterThanOrEqual(1)
    await expect(page.locator('.ro-status')).toHaveText('成功',{timeout:10000})
    expect(afterNoticeReads).toBeGreaterThanOrEqual(2)
    await expect(page.getByRole('button',{name:'取消本次运行',exact:true})).toHaveCount(0)
  })

  test('2. 无 runId 时默认选中最新 Run 并写入 URL', async ({ page }) => {
    await gotoJob(page, );
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    // 最新 Run 是 FAILED → 概览显示其错误信息
    await expect(page.locator('.ro-panel')).toContainText('Ollama 不可达');
  });

  test('3. 点击旧 Run：URL/概览/任务列表同步切换', async ({ page }) => {
    await gotoJob(page, );
    await page.locator('.rh-item').nth(1).click();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    // 旧 Run 是 SUCCESS：概览无 FAILED 错误信息
    await expect(page.locator('.ro-error')).toHaveCount(0);
    // 任务列表切换为旧 Run 的 Task（RUN_OLD 只有 TASK_C? 未定义 → 空）
    await expect(page.locator('.rt-tr')).toHaveCount(0);
  });

  test('4. 直接访问带合法 runId 的 URL', async ({ page }) => {
    await gotoJob(page, `?runId=${RUN_OLD}`);
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    await expect(page.locator('.rh-item.selected')).toContainText('成功');
  });

  test('5. 无效/跨 Job runId 回退到最新 Run 并移除参数', async ({ page }) => {
    state.runs.push(makeRun({ id: RUN_CROSS, status: 'RUNNING', jobId: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa' }));
    await gotoJob(page, `?runId=${RUN_CROSS}`);
    // 404 → 回退最新
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    await expect(page.locator('.ro-error')).toContainText('Ollama 不可达');
  });

  test('6. FAILED Run 显示错误信息', async ({ page }) => {
    await gotoJob(page, );
    await expect(page.locator('.ro-panel')).toContainText('节点执行失败: Ollama 不可达');
    await expect(page.locator('.rh-item').first()).toContainText('Ollama 不可达');
  });

  test('7. QUEUED Run 不伪造 startedAt（显示等待执行）', async ({ page }) => {
    state.runs.unshift(makeRun({
      id: '88888888-7777-7777-7777-777777777777', status: 'QUEUED',
      startedAt: null, finishedAt: null, errorMessage: null, taskCount: 0,
    }));
    await gotoJob(page, `?runId=88888888-7777-7777-7777-777777777777`);
    await expect(page.locator('.ro-panel')).toContainText('等待执行');
  });

  test('8. 主页面不展示内部配置及凭据', async ({ page }) => {
    await gotoJob(page, );
    await expect(page.locator('.ro-config-header')).toHaveCount(0);
    await expect(page.getByRole('button', { name: '查看 JSON' })).toHaveCount(0);
    const json = await page.locator('.ro-panel').textContent();
    expect(json).toBeTruthy();
    expect(json).not.toContain('sk-secret-123');
    expect(json).not.toContain('hunter2');
    expect(json).not.toContain('tok-1');
    expect(json).not.toContain('cred-999');
    expect(json).not.toContain('sk-leak-me');
    expect(json).not.toContain('apiKey');
    expect(json).not.toContain('password');
  });

  test('9. 开始新运行后自动选中响应中的新 Run', async ({ page }) => {
    await gotoJob(page, );
    await page.getByRole('button', { name: '开始新运行' }).click();
    await expect(page).toHaveURL(new RegExp('runId=99999999'));
    // 新 Run 状态 QUEUED 且 taskCount=0
    await expect(page.locator('.ro-panel')).toContainText('排队中');
    // 历史列表第一项为新 Run
    await expect(page.locator('.rh-item').first()).toContainText('排队中');
  });

  test('列表来源筛选在自动选择、切换和新建 Run 后不丢失', async ({ page }) => {
    const returnTo = '/workshop/pipeline/jobs?status=ATTENTION'
    await gotoJob(page, `?returnTo=${encodeURIComponent(returnTo)}`)
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`))
    expect(new URL(page.url()).searchParams.get('returnTo')).toBe(returnTo)
    await page.locator('.rh-item').nth(1).click()
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`))
    expect(new URL(page.url()).searchParams.get('returnTo')).toBe(returnTo)
    await page.getByRole('button', { name: '开始新运行' }).click()
    await expect(page).toHaveURL(/runId=99999999/)
    expect(new URL(page.url()).searchParams.get('returnTo')).toBe(returnTo)
  });

  test('10. FAILED Task 点击重试后刷新当前 Run Task', async ({ page }) => {
    await gotoJob(page, );
    const failedRow = page.locator('.rt-tr', { hasText: '失败' });
    await expect(failedRow).toBeVisible();
    // FAILED Task 行内的重试按钮（title=重试作业；Vuetify 图标渲染为 SVG，不能用 mdi 类定位）
    await failedRow.locator('button[title="重试作业"]').first().click();
    // retry 端点把 Task 置为 PENDING，随后组件重新拉取当前 Run 的任务列表
    //（测试环境字典接口返回空，状态标签回退为英文状态名）
    await expect(page.locator('.rt-tr').first()).toContainText('PENDING');
  });

  test('11. 空 Run 与无 Run Job 的空状态', async ({ page }) => {
    // 空 Run：0 Task
    state.runs = [makeRun({ status: 'SUCCESS', errorMessage: null, taskCount: 0 })];
    state.tasks = [];
    await gotoJob(page, `?runId=${RUN_LATEST}`);
    await expect(page.locator('.jd-right')).toContainText('暂无'); // noTasks 文案
    // 无 Run Job
    state.runs = [];
    await gotoJob(page, );
    await expect(page.locator('.jd-right')).toContainText('还没有任何运行记录');
  });

  test('12. 快速切换两个 Run：慢返回的旧请求不覆盖当前选择', async ({ page }) => {
    // 让旧 Run 的任务响应延迟返回
    await page.route('**/api/pipeline/runs/*/tasks*', async (route) => {
      const url = new URL(route.request().url());
      const isOld = url.pathname.includes(RUN_OLD);
      if (isOld) {
        await new Promise(r => setTimeout(r, 1500));
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({
            items: [makeTask({ id: TASK_C, runId: RUN_OLD, filePath: '/OLD-SHOULD-NOT-SHOW.txt', status: 'SUCCESS' })],
            total: 1, page: 1, size: 50, nodeLabels: {},
          }),
        });
      } else {
        await route.fallback();
      }
    });
    await gotoJob(page, );
    // 快速切到旧 Run，再切回最新 Run
    await page.locator('.rh-item').nth(1).click();
    await page.locator('.rh-item').first().click();
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000); // 等待旧响应晚返回
    // 当前显示的是最新 Run 的任务，旧响应未覆盖
    await expect(page.locator('.ro-panel')).not.toContainText('OLD-SHOULD-NOT-SHOW');
    // URL/选中态仍是最新 Run
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
  });

  // ==================== DEV-04.1 新增场景 ====================

  test('13. 点击旧 Run → back/forward 正确恢复 Run 上下文', async ({ page }) => {
    await gotoJob(page);
    // 初始状态：最新 Run（FAILED），无 runId 参数已被 replace 为 runId=RUN_LATEST
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    await expect(page.locator('.ro-error')).toContainText('Ollama 不可达');

    // 用户点击旧 Run（SUCCESS）→ URL 切换 + 概览/任务切换
    await page.locator('.rh-item').nth(1).click();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    await expect(page.locator('.rh-item.selected')).toContainText('成功');
    await expect(page.locator('.ro-error')).toHaveCount(0);
    await expect(page.locator('.rt-tr')).toHaveCount(0); // 旧 Run 无 Task

    // 浏览器后退 → 回到最新 Run
    await page.goBack();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    await expect(page.locator('.rh-item.selected')).toContainText('失败');
    await expect(page.locator('.ro-error')).toContainText('Ollama 不可达');
    await expect(page.locator('.rt-tr').first()).toContainText('Ollama 不可达');

    // 浏览器前进 → 回到旧 Run
    await page.goForward();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    await expect(page.locator('.rh-item.selected')).toContainText('成功');
    await expect(page.locator('.ro-error')).toHaveCount(0);

    // 历史栈深度：初始 URL 是 replace 写入（无参数→RUN_LATEST，不新增条目），
    // 点击旧 Run 是唯一一次 push → 历史栈 = [about:blank, 无参数入口, RUN_OLD]。
    // 从 RUN_OLD 两次 Back 应依次到达 RUN_LATEST → 无参数入口（不得出现重复条目）
    await page.goBack();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    await page.goBack();
    await expect(page).not.toHaveURL(new RegExp('runId='));
    await page.goForward();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
  });

  test('14. URL 指向不在历史当前分页的合法 Run（getRun 校验后直接选择）', async ({ page }) => {
    // 历史列表不含 PAGED_RUN（只在第 2 页），但 getRun 能单独返回它
    const PAGED_RUN = '99988888-7777-7777-7777-777777777777';
    // state.runs 不包含 PAGED_RUN → /runs?page=1 不会返回它
    // getRun /pipeline/runs/{PAGED_RUN} 由 route handler 的 state.runs.find 查找 → 也找不到
    // 所以需要在 getRun handler 中单独处理
    await page.route('**/api/pipeline/runs/*/tasks*', async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.includes(PAGED_RUN)) {
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({
          items: [makeTask({ id: TASK_A, runId: PAGED_RUN, filePath: '/paged/task.txt' })],
          total: 1, page: 1, size: 50, nodeLabels: {},
        }) });
      }
      await route.fallback();
    });
    await page.route('**/api/pipeline/runs/*', async (route) => {
      const url = new URL(route.request().url());
      const pathParts = url.pathname.split('/');
      const runId = pathParts[pathParts.indexOf('runs') + 1];
      if (runId === PAGED_RUN && route.request().method() === 'GET' && !url.pathname.includes('tasks')) {
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(
          makeRunDetail({ id: PAGED_RUN, status: 'SUCCESS', errorMessage: null, triggerType: 'INTERVAL' })
        ) });
      }
      await route.fallback();
    });
    await gotoJob(page, `?runId=${PAGED_RUN}`);
    await expect(page).toHaveURL(new RegExp(`runId=${PAGED_RUN}`));
    await expect(page.locator('.ro-panel')).toContainText('间隔');
  });

  test('15. continue 当前 Run 后保持原 Run ID 且历史状态刷新', async ({ page }) => {
    await gotoJob(page);
    await page.waitForSelector('.ro-panel', { timeout: 10000 });
    await page.getByRole('button', { name: '继续失败运行' }).click();
    await page.waitForTimeout(2000); // 等 continue API + selectRun forceReload + loadRuns 完成
    // URL 保持原 Run ID（不新建 Run）
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    // 历史列表中该 Run 状态已刷新为 RUNNING（continue mock 更新了 state）
    await expect(page.locator('.rh-item').first()).toContainText('执行中');
  });

  test('16. retry 后当前 Run 刷新（Task 离开 FAILED 态）', async ({ page }) => {
    await gotoJob(page);
    await page.waitForSelector('.rt-tr', { timeout: 10000 });
    const failedRow = page.locator('.rt-tr', { hasText: 'Ollama 不可达' });
    await expect(failedRow).toBeVisible();
    await failedRow.locator('button[title="重试作业"]').first().click();
    await expect(page.locator('.rt-tr').first()).toContainText('PENDING');
  });

  test('17. start 503 携带 runId 时选中失败记录', async ({ page }) => {
    const FAILED_NEW = '99900000-0000-0000-0000-000000000000';
    await page.route('**/api/pipeline/jobs/*/start', async (route) => {
      if (route.request().method() === 'POST') {
        await route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({
          error: 'Service Unavailable', message: 'start 异步任务提交被拒绝', runId: FAILED_NEW,
        }) });
      } else { await route.fallback(); }
    });
    state.runs = [makeRun({ id: FAILED_NEW, status: 'FAILED', errorMessage: 'start 异步任务提交被拒绝', taskCount: 0 })];
    await gotoJob(page);
    await page.getByRole('button', { name: '开始新运行' }).click();
    await expect(page).toHaveURL(new RegExp(`runId=${FAILED_NEW}`));
    await expect(page.locator('.ro-panel')).toContainText('提交被拒绝');
  });

  // ==================== DEV-04.2A 新增场景：历史栈语义 ====================

  test('19. 直接访问合法 ?runId=RUN_OLD：不重复压入相同 URL，第一次 Back 离开该 URL', async ({ page }) => {
    await gotoJob(page, `?runId=${RUN_OLD}`);
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    await expect(page.locator('.rh-item.selected')).toContainText('成功');

    // URL 已代表目标 Run（urlMode:'none'）→ 未重复 push 相同 URL：
    // 第一次 Back 应直接离开 ?runId=RUN_OLD（回到 about:blank 的初始历史），而不是停在相同 URL
    await page.goBack();
    await expect(page).not.toHaveURL(new RegExp(`runId=${RUN_OLD}`));
  });

  test('20. 非法 runId 回退最新 Run 用 replace：Back 不会重新进入非法 runId', async ({ page }) => {
    const BAD_RUN = '77777777-4444-4444-4444-444444444444'; // 不属于任何 Run
    await gotoJob(page, `?runId=${BAD_RUN}`);
    // 回退最新 Run（replace 清除非法参数）
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    await expect(page.locator('.rh-item.selected')).toContainText('失败');

    // replace 语义：Back 不应回到非法 runId（若是 push 则会）
    await page.goBack();
    await expect(page).not.toHaveURL(new RegExp(`runId=${BAD_RUN}`));
  });

  test('21. 跨 Job runId 回退最新 Run：replace 且 Back 不回非法参数', async ({ page }) => {
    state.runs.push(makeRun({ id: RUN_CROSS, status: 'RUNNING', jobId: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa' }));
    await gotoJob(page, `?runId=${RUN_CROSS}`);
    // 404 → 回退最新 Run
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    await expect(page.locator('.ro-error')).toContainText('Ollama 不可达');

    // Back 不会重新进入跨 Job 的非法 runId
    await page.goBack();
    await expect(page).not.toHaveURL(new RegExp(`runId=${RUN_CROSS}`));
  });

  test('18. 旧 Run TaskDetail：请求旧 Run 的 tasks、不出现最新 Run 的 Task、参数保持', async ({ page }) => {
    test.setTimeout(30_000);
    const T1 = 'aaaa1111-0000-0000-0000-000000000001';
    const T2 = 'aaaa1111-0000-0000-0000-000000000002';
    // 最新 Run 的 Task（不应该出现在旧 Run 的 TaskDetail 中）
    state.tasks = [
      makeTask({ id: TASK_A, runId: RUN_LATEST, filePath: '/latest/should-not-show.txt' }),
      makeTask({ id: TASK_B, runId: RUN_LATEST, filePath: '/latest/also-not.txt' }),
      // 旧 Run 的 Task（通过 runId=RUN_OLD 筛选）
      makeTask({ id: T1, runId: RUN_OLD, filePath: '/old/first.txt', status: 'SUCCESS' }),
      makeTask({ id: T2, runId: RUN_OLD, filePath: '/old/second.txt', status: 'SUCCESS' }),
    ];
    state.runs = [
      makeRun(),  // 最新 FAILED
      makeRun({ id: RUN_OLD, status: 'SUCCESS', errorMessage: null }),
    ];

    // 捕获 TaskDetail 页面发出的 runs/{id}/tasks 请求（走 route.fallback 交给 installMocks）
    const runTasksRequests: string[] = [];
    await page.route('**/api/pipeline/runs/*/tasks*', async (route) => {
      const url = new URL(route.request().url());
      const parts = url.pathname.split('/');
      runTasksRequests.push(parts[parts.indexOf('runs') + 1] || '');
      await route.fallback(); // 传递给之前注册的 installMocks handler
    });

    // 1. Job 页面加载的是 RUN_OLD 的 Task
    await gotoJob(page, `?runId=${RUN_OLD}`);
    await expect(page.locator('.rt-link', { hasText: 'first.txt' })).toBeVisible({ timeout: 15000 });
    await expect(page.locator('.rt-link', { hasText: 'second.txt' })).toBeVisible();
    await expect(page.locator('.rt-link', { hasText: 'should-not-show' })).toHaveCount(0);
    // 3. Job 页发出的 run tasks 请求全部指向 RUN_OLD
    expect(runTasksRequests.length).toBeGreaterThan(0);
    expect(runTasksRequests.every(id => id === RUN_OLD)).toBe(true);

    // 2. 进入 T1 详情；详情响应 task.runId === RUN_OLD（mock 已修复，页面据此加载相关任务）
    await page.locator('.rt-link', { hasText: 'first.txt' }).click();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    await expect(page).toHaveURL(new RegExp(`jobId=${JOB_ID}`));
    await expect(page.locator('.breadcrumb-current')).toContainText('first.txt', { timeout: 15000 });

    // 4. 不出现最新 Run 的 Task
    await expect(page.locator('.rd-page')).not.toContainText('should-not-show');
    await expect(page.locator('.rd-page')).not.toContainText('also-not');

    // 5. 第一项：上一项禁用，下一项启用（相关列表来自 RUN_OLD 的 2 条 Task）
    const navButtons = page.locator('.rd-nav-row button');
    await expect(navButtons.nth(0)).toBeDisabled({ timeout: 15000 });
    await expect(navButtons.nth(1)).toBeEnabled();
    await expect(navButtons.nth(1)).toContainText('second.txt'); // 下一项来自旧 Run

    // 3. TaskDetail 请求的是 /pipeline/runs/{RUN_OLD}/tasks（页面加载相关任务时发出）
    expect(runTasksRequests.every(id => id === RUN_OLD)).toBe(true);

    // 6+7. 点击下一项进入 T2，URL 保留 jobId 和 runId=RUN_OLD
    await navButtons.nth(1).click();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    await expect(page).toHaveURL(new RegExp(`jobId=${JOB_ID}`));
    await expect(page.locator('.breadcrumb-current')).toContainText('second.txt', { timeout: 15000 });
    // T2 是最后一项：下一项禁用，上一项启用且指向 first.txt
    await expect(navButtons.nth(1)).toBeDisabled({ timeout: 15000 });
    await expect(navButtons.nth(0)).toBeEnabled();
    await expect(navButtons.nth(0)).toContainText('first.txt');

    // 8. 唯一返回入口（箭头与「返回运行」已合并）回到原 Job 的 RUN_OLD
    const backEntry = page.getByTestId('task-back');
    await expect(backEntry).toHaveCount(1);
    await expect(backEntry).toContainText('返回运行');
    await backEntry.click();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`), { timeout: 15000 });
    await expect(page).toHaveURL(new RegExp(`/jobs/${JOB_ID}`));
    // 回到 Job 页：RUN_OLD 仍选中，任务列表仍为旧 Run 的 Task
    await expect(page.locator('.rh-item.selected')).toContainText('成功', { timeout: 15000 });
    await expect(page.locator('.rt-link', { hasText: 'first.txt' })).toBeVisible({ timeout: 15000 });
  });

  // ==================== DEV-06D.2 新增场景：Run 取消交互（22-46） ====================

  /** 活跃 Run 工厂（RUNNING/QUEUED/CANCELLING：无 finishedAt、无错误、无取消痕迹） */
  function activeRun(overrides: Record<string, unknown> = {}): Record<string, unknown> {
    return makeRun({
      status: 'RUNNING', finishedAt: null, errorMessage: null,
      statusMessage: null, cancelRequestedAt: null, ...overrides,
    });
  }

  type CancelRespondKind =
    | 'cancelled' | 'cancelling' | 'idempotent'
    | 'bad400' | 'notfound404' | 'conflict409' | 'server500' | 'abort';

  interface CancelCapture { urls: string[]; bodies: string[] }

  /**
   * 安装 POST /api/pipeline/runs/{id}/cancel 模拟（后注册优先于 installMocks 的 **\/api/**）。
   * respond 用对象包装，测试可中途切换错误分支；成功分支同步更新 state.runs，
   * 使后续 getRun / getJobRuns 返回取消后的服务器真实状态。
   */
  function installCancelMock(pg: Page, respond: { kind: CancelRespondKind; delayMs?: number }, capture?: CancelCapture) {
    pg.route('**/api/pipeline/runs/*/cancel', async (route) => {
      const url = new URL(route.request().url());
      const runId = url.pathname.split('/')[4];
      capture?.urls.push(url.pathname);
      capture?.bodies.push(route.request().postData() ?? '');
      if (respond.delayMs) await new Promise(r => setTimeout(r, respond.delayMs));
      if (respond.kind === 'abort') return route.abort('failed');
      if (respond.kind === 'bad400') {
        return route.fulfill({ status: 400, contentType: 'application/json',
          body: JSON.stringify({ code: 'INVALID_CANCEL_REQUEST', message: '取消原因超长（最多 500 字符）' }) });
      }
      if (respond.kind === 'notfound404') {
        return route.fulfill({ status: 404, contentType: 'application/json',
          body: JSON.stringify({ code: 'RUN_NOT_FOUND', message: '运行不存在（E2E 404）' }) });
      }
      if (respond.kind === 'conflict409') {
        return route.fulfill({ status: 409, contentType: 'application/json',
          body: JSON.stringify({ code: 'RUN_NOT_CANCELLABLE', message: '该运行不可取消（E2E 409）' }) });
      }
      if (respond.kind === 'server500') {
        return route.fulfill({ status: 500, contentType: 'application/json',
          body: JSON.stringify({ message: '服务器内部错误（E2E 500）' }) });
      }
      const status = respond.kind === 'cancelling' ? 'CANCELLING' : 'CANCELLED';
      const finishedAt = status === 'CANCELLED' ? iso(20) : null;
      const run = state.runs.find(r => r.id === runId);
      if (run) {
        run.status = status;
        run.cancelRequestedAt = iso(15);
        run.finishedAt = finishedAt;
        run.statusMessage = status === 'CANCELLED' ? '用户取消（E2E）' : '取消请求已提交（E2E）';
      }
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({
        runId, jobId: JOB_ID, status, cancelRequestedAt: iso(15), finishedAt,
        message: status === 'CANCELLED' ? '运行已取消（E2E）' : '取消请求已提交（E2E）',
        transitioned: respond.kind !== 'idempotent',
        cancelledTaskCount: status === 'CANCELLED' ? 1 : 0,
        cancelledAttemptCount: 0,
      }) });
    });
  }

  /** 打开取消确认对话框并确认（可选输入原因，原样传递以覆盖 trim 场景） */
  async function cancelViaDialog(pg: Page, reason?: string) {
    await pg.getByTestId('run-cancel-button').click();
    const dialog = pg.getByTestId('run-cancel-dialog');
    await expect(dialog).toBeVisible();
    if (reason !== undefined) await dialog.locator('textarea').fill(reason);
    await pg.getByTestId('run-cancel-confirm').click();
  }

  /** 计数所有 /api/pipeline/ 请求（计数后 fallback 交给先前注册的 handler） */
  async function countPipelineRequests(pg: Page, counter: string[]) {
    await pg.route('**/api/pipeline/**', async (route) => {
      counter.push(`${route.request().method()} ${new URL(route.request().url()).pathname}`);
      await route.fallback();
    });
  }

  /** 断言当前可见 tooltip 文案（新旧 overlay 短暂并存时取第一个匹配） */
  async function expectTooltip(pg: Page, text: string) {
    await expect(pg.locator('.v-overlay__content:visible').filter({ hasText: text }).first()).toBeVisible();
  }

  /** 概览时间行取值（按 key 文案定位） */
  function overviewCell(pg: Page, key: string) {
    return pg.locator('.ro-item', { has: pg.locator('.ro-k', { hasText: key }) }).locator('.ro-v');
  }

  test('22. 活跃 Run（RUNNING/QUEUED）显示可用取消按钮', async ({ page }) => {
    state.runs = [
      activeRun(),
      activeRun({ id: RUN_OLD, status: 'QUEUED', startedAt: null, taskCount: 0 }),
    ];
    await gotoJob(page);
    const btn = page.getByTestId('run-cancel-button');
    await expect(btn).toBeVisible();
    await expect(btn).toBeEnabled();
    await expect(btn).toContainText('取消本次运行');
    // QUEUED Run 同样可取消
    await page.locator('.rh-item').nth(1).click();
    await expect(page.locator('.ro-panel')).toContainText('排队中');
    await expect(btn).toBeVisible();
    await expect(btn).toBeEnabled();
  });

  test('23. 终态 Run（FAILED/SUCCESS/CANCELLED）不显示取消按钮', async ({ page }) => {
    await gotoJob(page);
    await expect(page.getByTestId('run-cancel-button')).toHaveCount(0);
    await page.locator('.rh-item').nth(1).click(); // SUCCESS 旧 Run
    await expect(page.getByTestId('run-cancel-button')).toHaveCount(0);
    // CANCELLED 终态同样不显示
    state.runs = [makeRun({
      status: 'CANCELLED', errorMessage: null, statusMessage: '用户取消（E2E）',
      cancelRequestedAt: iso(15), finishedAt: iso(20),
    })];
    await gotoJob(page);
    await expect(page.getByTestId('run-cancel-button')).toHaveCount(0);
  });

  test('24. CANCELLING Run 按钮禁用为"正在取消"并带等待提示', async ({ page }) => {
    state.runs = [activeRun({ status: 'CANCELLING', cancelRequestedAt: iso(15), statusMessage: '取消请求已提交（E2E）' })];
    await gotoJob(page);
    const btn = page.getByTestId('run-cancel-button');
    await expect(btn).toBeVisible();
    await expect(btn).toBeDisabled();
    await expect(btn).toContainText('正在取消');
    await page.locator('span', { has: btn }).hover();
    await expectTooltip(page, '正在停止，请稍候。');
  });

  test('25. 只对当前选中的 Run 发起取消（请求指向选中 Run）', async ({ page }) => {
    state.runs = [
      activeRun(),
      activeRun({ id: RUN_OLD, status: 'QUEUED', startedAt: null, taskCount: 0 }),
    ];
    const capture: CancelCapture = { urls: [], bodies: [] };
    installCancelMock(page, { kind: 'cancelled' }, capture);
    await gotoJob(page);
    await page.locator('.rh-item').nth(1).click();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    expect(capture.urls.length).toBe(1);
    expect(capture.urls[0]).toBe(`/api/pipeline/runs/${RUN_OLD}/cancel`);
    // 未选中的最新 Run 不受影响
    await expect(page.locator('.rh-item').nth(0)).toContainText('执行中');
  });

  test('26. 对话框内容：Run ID 前 8 位、当前状态、取消语义说明与按钮', async ({ page }) => {
    state.runs = [activeRun()];
    await gotoJob(page);
    await page.getByTestId('run-cancel-button').click();
    const dialog = page.getByTestId('run-cancel-dialog');
    await expect(dialog).toBeVisible();
    await expect(page.getByTestId('run-cancel-run-id')).toHaveText(RUN_LATEST.substring(0, 8));
    await expect(page.getByTestId('run-cancel-status')).toContainText('执行中');
    await expect(page.getByTestId('run-cancel-intro')).toContainText('停止后续处理');
    await expect(page.getByTestId('run-cancel-intro')).toContainText('等待当前步骤结束');
    await expect(page.getByTestId('run-cancel-intro')).toContainText('已经完成的操作和生成的文件不会撤销');
    await expect(page.getByTestId('run-cancel-confirm')).toContainText('确认取消');
    await expect(page.getByTestId('run-cancel-keep-waiting')).toContainText('继续等待');
    // 原因计数可见（0 / 500）
    await expect(dialog.locator('.v-counter')).toHaveText(/\d+ \/ 500/);
  });

  test('27. 原因 trim 后发送 + 计数显示（10 / 500）', async ({ page }) => {
    state.runs = [activeRun()];
    const capture: CancelCapture = { urls: [], bodies: [] };
    installCancelMock(page, { kind: 'cancelled' }, capture);
    await gotoJob(page);
    await page.getByTestId('run-cancel-button').click();
    const dialog = page.getByTestId('run-cancel-dialog');
    await dialog.locator('textarea').fill('  测试取消原因  ');
    await expect(dialog.locator('.v-counter')).toHaveText(/10 \/ 500/);
    await page.getByTestId('run-cancel-confirm').click();
    await expect(dialog).toBeHidden();
    // 前后空白被 trim，body 只携带去空格后的原因
    expect(capture.bodies[0]).toBe(JSON.stringify({ reason: '测试取消原因' }));
  });

  test('28. 空白原因不发送 reason 字段（body 为空对象）', async ({ page }) => {
    state.runs = [activeRun()];
    const capture: CancelCapture = { urls: [], bodies: [] };
    installCancelMock(page, { kind: 'cancelled' }, capture);
    await gotoJob(page);
    await cancelViaDialog(page, '   ');
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    expect(capture.bodies[0]).toBe('{}');
  });

  test('29. 超长原因禁确认（maxlength=500 + 内部守卫）', async ({ page }) => {
    state.runs = [activeRun()];
    const capture: CancelCapture = { urls: [], bodies: [] };
    installCancelMock(page, { kind: 'cancelled' }, capture);
    await gotoJob(page);
    await page.getByTestId('run-cancel-button').click();
    const dialog = page.getByTestId('run-cancel-dialog');
    const textarea = dialog.locator('textarea');
    await expect(textarea).toHaveAttribute('maxlength', '500');
    // 正常输入路径：maxlength 截断为 500，确认仍可用
    await textarea.fill('x'.repeat(600));
    expect((await textarea.inputValue()).length).toBe(500);
    await expect(page.getByTestId('run-cancel-confirm')).toBeEnabled();
    // 绕过 maxlength（模拟不受限粘贴路径）：内部守卫禁用确认
    await page.evaluate(() => {
      const el = document.querySelector('[data-testid="run-cancel-dialog"] textarea') as HTMLTextAreaElement | null;
      if (el) {
        el.value = 'y'.repeat(600);
        el.dispatchEvent(new Event('input', { bubbles: true }));
      }
    });
    await expect(page.getByTestId('run-cancel-confirm')).toBeDisabled();
    // 未发送任何请求
    expect(capture.urls.length).toBe(0);
    await page.getByTestId('run-cancel-keep-waiting').click();
    await expect(dialog).toBeHidden();
  });

  test('30. "继续等待"关闭对话框且不发送请求', async ({ page }) => {
    state.runs = [activeRun()];
    const capture: CancelCapture = { urls: [], bodies: [] };
    installCancelMock(page, { kind: 'cancelled' }, capture);
    await gotoJob(page);
    await page.getByTestId('run-cancel-button').click();
    await expect(page.getByTestId('run-cancel-dialog')).toBeVisible();
    await page.getByTestId('run-cancel-keep-waiting').click();
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    expect(capture.urls.length).toBe(0);
    // 关闭后可再次打开
    await page.getByTestId('run-cancel-button').click();
    await expect(page.getByTestId('run-cancel-dialog')).toBeVisible();
  });

  test('31. ESC 关闭对话框且不发送请求', async ({ page }) => {
    state.runs = [activeRun()];
    const capture: CancelCapture = { urls: [], bodies: [] };
    installCancelMock(page, { kind: 'cancelled' }, capture);
    await gotoJob(page);
    await page.getByTestId('run-cancel-button').click();
    await expect(page.getByTestId('run-cancel-dialog')).toBeVisible();
    // Vuetify 打开对话框后才会把焦点移入 overlay 并挂 ESC 处理；高负载下 toBeVisible()
    // 先于焦点就绪返回，直接按 ESC 会落空（假失败）。等待焦点进入 overlay 再按键。
    await page.waitForFunction(
      () => document.activeElement?.closest('.v-overlay') != null,
      undefined,
      { timeout: 5000 },
    );
    await page.keyboard.press('Escape');
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    expect(capture.urls.length).toBe(0);
  });

  test('32. 连点确认只发送一次取消请求', async ({ page }) => {
    state.runs = [activeRun()];
    const capture: CancelCapture = { urls: [], bodies: [] };
    installCancelMock(page, { kind: 'cancelling' }, capture);
    await gotoJob(page);
    await page.getByTestId('run-cancel-button').click();
    await expect(page.getByTestId('run-cancel-dialog')).toBeVisible();
    const confirmBtn = page.getByTestId('run-cancel-confirm');
    // 先挂请求等待再连点：dispatchEvent 触发的请求可能早于 waitForRequest 就绪
    const cancelReq = page.waitForRequest(r => r.url().includes('/cancel') && r.method() === 'POST', { timeout: 5000 });
    await confirmBtn.dispatchEvent('click');
    await confirmBtn.dispatchEvent('click');
    await cancelReq;
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    expect(capture.urls.length).toBe(1);
    await expect(page.locator('.v-snackbar', { hasText: '取消请求已提交（E2E）' })).toBeVisible();
  });

  test('33. A：QUEUED→CANCELLED 立即上屏（toast/时间行/URL 不变/头部恢复）', async ({ page }) => {
    state.runs = [makeRun({ status: 'QUEUED', startedAt: null, finishedAt: null, errorMessage: null, taskCount: 0 })];
    installCancelMock(page, { kind: 'cancelled' });
    await gotoJob(page, `?runId=${RUN_LATEST}`);
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    // 成功 toast 展示后端消息
    await expect(page.locator('.v-snackbar', { hasText: '运行已取消（E2E）' })).toBeVisible();
    // 立即显示终态：状态 + 取消请求时间 + 完成时间已写入
    await expect(page.locator('.ro-panel')).toContainText('已取消');
    await expect(page.locator('.ro-panel')).toContainText('取消请求时间');
    await expect(page.locator('.ro-panel')).toContainText('2026');
    await expect(page.locator('.ro-statusmsg').first()).toContainText('用户取消（E2E）');
    await expect(page.locator('.ro-error')).toHaveCount(0);
    // URL 不变（不新增历史条目）
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_LATEST}`));
    // 历史首项同步
    await expect(page.locator('.rh-item').first()).toContainText('已取消');
    // 终态后 开始新运行 / 删除 恢复可用（图标渲染为 SVG，开始按钮用文本定位、删除按钮用头部操作区位置定位）
    await expect(page.getByRole('button', { name: '开始新运行' })).toBeEnabled();
    await expect(page.getByRole('button',{name:'删除',exact:true})).toBeEnabled();
  });

  test('34. B：RUNNING→CANCELLING 立即上屏并保持轮询', async ({ page }) => {
    test.setTimeout(45_000);
    state.runs = [activeRun()];
    installCancelMock(page, { kind: 'cancelling' });
    const pipelineReqs: string[] = [];
    await countPipelineRequests(page, pipelineReqs);
    await gotoJob(page);
    await page.waitForSelector('.ro-panel', { timeout: 10000 });
    const beforeCancel = pipelineReqs.length;
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    // 立即上屏：按钮禁用为正在取消 + 取消请求时间 + finishedAt 保持未填
    const btn = page.getByTestId('run-cancel-button');
    await expect(btn).toBeDisabled();
    await expect(btn).toContainText('正在取消');
    await expect(page.locator('.ro-panel')).toContainText('取消请求时间');
    await expect(overviewCell(page, '完成时间')).toHaveText('-');
    await expect(page.locator('.v-snackbar', { hasText: '取消请求已提交（E2E）' })).toBeVisible();
    // 保持轮询：响应后继续出现新的选中 Run 请求（间隔 5s 的兜底轮询）
    const pollPredicate = (r: { url(): string }) =>
      r.url().includes('/api/pipeline/') && r.url().includes(RUN_LATEST) && !r.url().includes('/cancel');
    await page.waitForRequest(pollPredicate, { timeout: 9000 });
    await page.waitForRequest(pollPredicate, { timeout: 9000 });
    expect(pipelineReqs.length).toBeGreaterThan(beforeCancel);
  });

  test('35. C：transitioned=false 幂等响应按真实状态刷新不报错', async ({ page }) => {
    state.runs = [activeRun()];
    installCancelMock(page, { kind: 'idempotent' });
    await gotoJob(page);
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    // 200 + 已是终态：按真实状态刷新、成功提示、无错误弹层
    await expect(page.locator('.v-snackbar', { hasText: '运行已取消（E2E）' })).toBeVisible();
    await expect(page.locator('.ro-panel')).toContainText('已取消');
    await expect(page.getByTestId('run-cancel-error')).toHaveCount(0);
    await expect(page.getByTestId('run-cancel-dialog')).toHaveCount(0);
  });

  test('36. D：400 错误对话框保持打开并展示后端消息', async ({ page }) => {
    state.runs = [activeRun()];
    const capture: CancelCapture = { urls: [], bodies: [] };
    installCancelMock(page, { kind: 'bad400' }, capture);
    await gotoJob(page);
    await cancelViaDialog(page, '原因');
    // 对话框保持打开 + 错误展示在对话框内
    await expect(page.getByTestId('run-cancel-dialog')).toBeVisible();
    await expect(page.getByTestId('run-cancel-error')).toContainText('取消原因超长（最多 500 字符）');
    expect(capture.urls.length).toBe(1);
    await page.getByTestId('run-cancel-keep-waiting').click();
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
  });

  test('37. E：409/404 关闭对话框、警告提示并以服务器状态刷新', async ({ page }) => {
    state.runs = [activeRun()];
    const respond: { kind: CancelRespondKind } = { kind: 'conflict409' };
    installCancelMock(page, respond);
    const pipelineReqs: string[] = [];
    await countPipelineRequests(page, pipelineReqs);
    await gotoJob(page);
    await page.waitForSelector('.ro-panel', { timeout: 10000 });
    const beforeErr = pipelineReqs.length;
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    await expect(page.locator('.v-snackbar', { hasText: '该运行不可取消（E2E 409）' })).toBeVisible();
    // 服务器未取消 → 重读后仍为执行中（未被本地伪改）
    await expect(page.locator('.ro-panel')).toContainText('执行中');
    expect(pipelineReqs.length).toBeGreaterThan(beforeErr);
    // 再次取消：404
    respond.kind = 'notfound404';
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    await expect(page.locator('.v-snackbar', { hasText: '运行不存在（E2E 404）' })).toBeVisible();
    await expect(page.locator('.ro-panel')).toContainText('执行中');
  });

  test('38. F：网络中断/5xx 提示失败并重读真实状态（不盲目回滚）', async ({ page }) => {
    state.runs = [activeRun()];
    const respond: { kind: CancelRespondKind } = { kind: 'abort' };
    installCancelMock(page, respond);
    await gotoJob(page);
    // 网络中断：对话框关闭 + 状态未被本地伪改
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    await expect(page.locator('.ro-panel')).toContainText('执行中');
    // 5xx：错误消息提示 + 重读真实状态
    respond.kind = 'server500';
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    await expect(page.locator('.v-snackbar', { hasText: '取消未完成，请稍后重试。' })).toBeVisible();
    await expect(page.locator('body')).not.toContainText('服务器内部错误（E2E 500）');
    await expect(page.locator('.ro-panel')).toContainText('执行中');
  });

  test('39. CANCELLING 跨轮询不伪造 finishedAt（持续时间持续增长）', async ({ page }) => {
    test.setTimeout(45_000);
    state.runs = [activeRun()];
    installCancelMock(page, { kind: 'cancelling' });
    await gotoJob(page);
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-button')).toBeDisabled();
    // 等一次轮询 tick（轮询间隔 5s）后再验证持久性
    await page.waitForRequest(
      r => r.url().includes(`/api/pipeline/runs/${RUN_LATEST}/tasks`), { timeout: 9000 });
    await expect(overviewCell(page, '完成时间')).toHaveText('-');
    await expect(page.locator('.ro-item', { has: page.locator('.ro-k', { hasText: '取消请求时间' }) })).toBeVisible();
    await expect(overviewCell(page, '持续时间')).not.toHaveText('-');
    await expect(page.locator('.rh-item').first()).toContainText('取消中');
  });

  test('40. CANCELLED 终态停轮询（6s 内无新轮询请求）', async ({ page }) => {
    test.setTimeout(45_000);
    state.runs = [activeRun()];
    installCancelMock(page, { kind: 'cancelled' });
    const pipelineReqs: string[] = [];
    await countPipelineRequests(page, pipelineReqs);
    await gotoJob(page);
    await page.waitForSelector('.ro-panel', { timeout: 10000 });
    // 取消前轮询活跃（等一次 tick 作为基线）
    await page.waitForRequest(
      r => r.url().includes(`/api/pipeline/runs/${RUN_LATEST}/tasks`), { timeout: 9000 });
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    // applyCancelSuccess 在关闭对话框前已并行发出重载请求，此刻均已计入。
    // 仅统计 Run 轮询请求：App 外壳另有 15s 一次的 /jobs/count 全局角标轮询，与本页 Run 轮询无关
    const isRunPollUrl = (u: string) =>
      u.includes('/api/pipeline/runs/') || /\/api\/pipeline\/jobs\/[^/?]+\/runs/.test(u);
    const baseline = pipelineReqs.filter(isRunPollUrl).length;
    // 有界否定断言：终态后 6s 内不得再有 Run 轮询请求（轮询间隔 5s，若未停必然出现）
    const leaked = await page.waitForRequest(r => isRunPollUrl(r.url()), { timeout: 6000 })
      .then(() => true, () => false);
    expect(leaked).toBe(false);
    expect(pipelineReqs.filter(isRunPollUrl).length).toBe(baseline);
    await expect(page.locator('.ro-panel')).toContainText('已取消');
  });

  test('41. 迟到响应只更新被取消 Run 的历史项，不覆盖新选中 Run', async ({ page }) => {
    test.setTimeout(45_000);
    state.runs = [activeRun(), activeRun({ id: RUN_OLD, status: 'RUNNING' })];
    installCancelMock(page, { kind: 'cancelled', delayMs: 800 });
    await gotoJob(page);
    await page.getByTestId('run-cancel-button').click();
    await expect(page.getByTestId('run-cancel-dialog')).toBeVisible();
    // 先挂请求等待再确认：延迟 800ms 的响应前，请求本身可能先于 waitForRequest 就绪发出
    const cancelReq = page.waitForRequest(r => r.url().includes('/cancel') && r.method() === 'POST', { timeout: 5000 });
    await page.getByTestId('run-cancel-confirm').click();
    await cancelReq;
    // 请求在途时切换到另一 Run（ESC 关闭对话框，请求继续）
    await page.keyboard.press('Escape');
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    await page.locator('.rh-item').nth(1).click();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    // 历史项不再暴露 title：选中态以 aria-pressed 标记，且只能是 RUN_OLD 这一项。
    await expect(page.locator('.rh-item').nth(1)).toHaveAttribute('aria-pressed','true');
    await expect(page.locator('.rh-item[aria-pressed="true"]')).toHaveCount(1);
    // 迟到响应落地：历史首项更新为已取消，但选中上下文保持 RUN_OLD
    await expect(page.locator('.rh-item').nth(0)).toContainText('已取消');
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_OLD}`));
    await expect(page.locator('.ro-panel')).not.toContainText('用户取消（E2E）');
    await expect(page.locator('.ro-panel')).toContainText('执行中');
  });

  test('42. 概览 CANCELLED 细节：中性 statusMessage + startedAt→finishedAt 时长', async ({ page }) => {
    state.runs = [activeRun()];
    installCancelMock(page, { kind: 'cancelled' });
    await gotoJob(page);
    await cancelViaDialog(page);
    await expect(page.getByTestId('run-cancel-dialog')).toBeHidden();
    await expect(page.locator('.ro-statusmsg').first()).toBeVisible();
    await expect(page.locator('.ro-statusmsg').first()).toContainText('用户取消（E2E）');
    await expect(page.locator('.ro-error')).toHaveCount(0);
    await expect(page.locator('.ro-warn')).toHaveCount(0);
    // 持续时间改为 startedAt → finishedAt（20 分钟）
    await expect(overviewCell(page, '持续时间')).toHaveText('20m 0s');
  });

  test('43. 历史 CANCELLED 取消摘要 / CANCELLING 进度条与取消中…', async ({ page }) => {
    // CANCELLED：取消摘要（中性样式），不出现 取消中…/进度条
    state.runs = [makeRun({
      status: 'CANCELLED', errorMessage: null, statusMessage: '用户取消（E2E）',
      cancelRequestedAt: iso(15), finishedAt: iso(20),
    })];
    await gotoJob(page);
    const doneItem = page.locator('.rh-item').first();
    await expect(doneItem).toContainText('已取消');
    await expect(doneItem).toContainText('用户取消（E2E）');
    await expect(doneItem).not.toContainText('取消中…');
    await expect(doneItem.locator('.v-progress-linear')).toHaveCount(0);
    // CANCELLING：进度条保持 + 时长显示 取消中…
    state.runs = [activeRun({ status: 'CANCELLING', cancelRequestedAt: iso(15), statusMessage: '取消请求已提交（E2E）' })];
    await gotoJob(page);
    const cancelItem = page.locator('.rh-item').first();
    await expect(cancelItem).toContainText('取消中');
    await expect(cancelItem.locator('.v-progress-linear')).toBeVisible();
  });

  test('44. 任务表：CANCELLED 纳入状态筛选 + 活跃 Run 禁 FAILED 重试', async ({ page }) => {
    test.setTimeout(45_000);
    // 终态 Run：FAILED + CANCELLED Task 可通过筛选独立查看
    state.runs = [makeRun({ status: 'FAILED' })];
    state.tasks = [
      makeTask({ status: 'FAILED', errorMessage: '节点执行失败: Ollama 不可达', lastCompletedNode: null }),
      makeTask({ id: TASK_C, runId: RUN_LATEST, filePath: '/library/cancelled-book.txt', status: 'CANCELLED' }),
    ];
    await gotoJob(page);
    await page.locator('.rt-filter .v-select').click();
    await page.locator('.v-overlay__content:visible .v-list-item', { hasText: '已取消' }).click();
    await expect(page.locator('.rt-tr')).toHaveCount(1);
    await expect(page.locator('.rt-tr').first()).toContainText('cancelled-book.txt');
    // Returning to this same Run now correctly retains the filter; clear it
    // explicitly before testing actions on a FAILED row.
    await page.locator('.rt-filter .v-select').click();
    await page.getByRole('option',{name:'全部',exact:true}).click();
    await expect(page.locator('.rt-tr')).toHaveCount(2);
    // 活跃 Run（RUNNING）：FAILED Task 普通重试禁用并说明原因；同时核对裁决已保存等待续跑（resumeQueued）呈现「待续跑」且不重复展示裁决按钮
    // （Vuetify 图标渲染为 SVG，行内按钮按操作列首个按钮定位：FAILED 行为 [重试, 更多]）
    state.runs = [activeRun()];
    state.tasks = [
      makeTask({ status: 'FAILED', errorMessage: '节点执行失败: Ollama 不可达', lastCompletedNode: null }),
      makeTask({ id: TASK_B, runId: RUN_LATEST, filePath: '/library/queued-resume.txt', status: 'PENDING_ARBITRATION', resumeQueued: true } as any),
    ];
    await gotoJob(page);
    const failedRow = page.locator('.rt-tr', { hasText: 'book-a.txt' });
    const retryBtn = failedRow.locator('td').last().locator('button').first();
    await expect(retryBtn).toBeDisabled();
    await retryBtn.locator('..').hover(); // 父元素即 tooltip 激活 span（disabled 按钮本身不接收指针事件）
    await expectTooltip(page, '运行进行中，暂不能执行此操作');
    const queuedRow = page.locator('.rt-tr', { hasText: 'queued-resume.txt' });
    // B04 契约：已确认并排队的续跑显示「已排队」，与普通排队区分靠裁决按钮是否还在。
    await expect(queuedRow).toContainText('已排队');
    await expect(queuedRow.locator('button[aria-label="前往裁决"]')).toHaveCount(0);
  });

  test('45. 任务表：CANCELLING 禁裁决/重试（tooltip 说明）+ 终态恢复可用', async ({ page }) => {
    test.setTimeout(45_000);
    state.runs = [activeRun({ status: 'CANCELLING', cancelRequestedAt: iso(15), statusMessage: '取消请求已提交（E2E）' })];
    state.tasks = [
      makeTask({ status: 'FAILED', errorMessage: '节点执行失败: Ollama 不可达', lastCompletedNode: null }),
      makeTask({ id: TASK_B, filePath: '/library/book-b.txt', status: 'PENDING_ARBITRATION' }),
    ];
    await gotoJob(page);
    // PENDING_ARBITRATION 行操作列首个按钮为裁决；FAILED 行首个按钮为重试（图标为 SVG，按位置定位）
    const failedRow = page.locator('.rt-tr', { hasText: 'book-a.txt' });
    const retryBtn = failedRow.locator('td').last().locator('button').first();
    await expect(retryBtn).toBeDisabled();
    await retryBtn.locator('..').hover();
    await expectTooltip(page, '取消进行中，暂不能执行此操作');
    const arbRow = page.locator('.rt-tr', { hasText: 'book-b.txt' });
    const gavelBtn = arbRow.locator('td').last().locator('button').first();
    await expect(gavelBtn).toBeDisabled();
    await gavelBtn.locator('..').hover();
    await expectTooltip(page, '取消进行中，暂不能执行此操作');
    // 终态 Run：裁决/重试恢复可用
    state.runs = [makeRun({ status: 'FAILED' })];
    await gotoJob(page);
    await expect(page.locator('.rt-tr', { hasText: 'book-a.txt' }).locator('td').last().locator('button').first()).toBeEnabled();
    await expect(page.locator('.rt-tr', { hasText: 'book-b.txt' }).locator('td').last().locator('button').first()).toBeEnabled();
  });

  test('46. 头部互斥：活跃 Run 禁开始/删除（tooltip 原因）、stop 为作业调度语义', async ({ page }) => {
    state.runs = [activeRun()];
    await gotoJob(page);
    // 手动作业不展示停止调度；开始、继续和删除分别保留。
    const headerActions = page.locator('.jd-header-actions > span');
    await expect(headerActions).toHaveCount(3);
    // 活跃 Run：开始禁用 + 原因 tooltip
    const startBtn = page.getByRole('button', { name: '开始新运行' });
    await expect(startBtn).toBeDisabled();
    await page.locator('.jd-header-actions span', { has: startBtn }).hover();
    await expectTooltip(page, '已有正在排队/执行的运行，不能重复启动');
    // 活跃 Run：删除禁用 + 原因 tooltip
    const deleteWrap = page.locator('.jd-header-actions > span').filter({has:page.getByRole('button',{name:'删除',exact:true})});
    await expect(deleteWrap.locator('button')).toBeDisabled();
    await deleteWrap.hover();
    await expectTooltip(page, '有正在排队/执行的运行，不能删除作业');
    // stop 按钮：作业调度语义（不取消单次运行），tooltip 始终可读
    await expect(page.locator('.jd-header-actions button .mdi-stop-circle')).toHaveCount(0);
    // 终态 Run：开始/删除恢复可用
    state.runs = [makeRun({
      status: 'CANCELLED', errorMessage: null, statusMessage: '用户取消（E2E）',
      cancelRequestedAt: iso(15), finishedAt: iso(20),
    })];
    await gotoJob(page);
    await expect(page.getByRole('button', { name: '开始新运行' })).toBeEnabled();
    await expect(page.getByRole('button',{name:'删除',exact:true})).toBeEnabled();
  });
});

/**
 * FIX-01 复核六轮：批次总量与未派发数（运行页只读计数展示）。
 * plannedTotal 只读自冻结清单（服务端 DTO）；未派发＝计划−已建任务行。
 * 样本：计划 8 本、目前只派发 2 本 → 补位推进 → 取消定格；历史无快照＝未知。
 */
test.describe('批次总量与未派发数', () => {
  const TASKS_EIGHT = Array.from({ length: 8 }, (_, i) =>
    makeTask({ id: `e2e-batch-${i}`, runId: RUN_LATEST, filePath: `/library/book-${i + 1}.txt` }));

  test('运行中：计划 8／已派发 2／未派发 6，补位推进随刷新更新', async ({ page }) => {
    const running = makeRun({
      status: 'RUNNING', errorMessage: null, statusMessage: null,
      startedAt: iso(0), finishedAt: null, taskCount: 2, plannedTotal: 8,
      taskCounts: { RUNNING: 2 },
    });
    const state = { runs: [running], tasks: TASKS_EIGHT.slice(0, 2) };
    installMocks(page, state);
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}`, { waitUntil: 'domcontentloaded' });
    const progress = page.locator('[data-testid="run-batch-progress"]');
    await expect(progress).toBeVisible();
    await expect(progress).toHaveText(/计划 8\s*·\s*已派发 2\s*·\s*未派发 6/);
    // 补位：窗口腾出后第三本建行——重复查询（刷新）读到新口径 8／3／5。
    running.taskCount = 3;
    running.taskCounts = { RUNNING: 3 };
    state.tasks.push(TASKS_EIGHT[2]!);
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="run-batch-progress"]', { timeout: 15000 });
    await expect(page.locator('[data-testid="run-batch-progress"]')).toHaveText(/已派发 3\s*·\s*未派发 5/);
  });

  test('取消定格：收敛后仍如实显示 8／2／6，重复刷新不漂移', async ({ page }) => {
    const cancelled = makeRun({
      status: 'CANCELLED', errorMessage: null, statusMessage: '用户取消（E2E）',
      cancelRequestedAt: iso(15), startedAt: iso(0), finishedAt: iso(20),
      taskCount: 2, plannedTotal: 8, taskCounts: { CANCELLED: 2 },
    });
    installMocks(page, { runs: [cancelled], tasks: TASKS_EIGHT.slice(0, 2) });
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}`, { waitUntil: 'domcontentloaded' });
    const progress = page.locator('[data-testid="run-batch-progress"]');
    await expect(progress).toBeVisible();
    await expect(progress).toHaveText(/计划 8\s*·\s*已派发 2\s*·\s*未派发 6/);
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="run-batch-progress"]', { timeout: 15000 });
    await expect(page.locator('[data-testid="run-batch-progress"]')).toHaveText(/计划 8\s*·\s*已派发 2\s*·\s*未派发 6/);
  });

  test('历史无计划快照：显示任务数与计划未知，不猜数', async ({ page }) => {
    const legacy = makeRun({ status: 'SUCCESS', errorMessage: null, taskCount: 5, taskCounts: { SUCCESS: 5 } });
    const state = { runs: [legacy], tasks: TASKS_EIGHT.slice(0, 5) };
    installMocks(page, state);
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}`, { waitUntil: 'domcontentloaded' });
    const unknown = page.locator('[data-testid="run-batch-unknown"]');
    await expect(unknown).toBeVisible();
    await expect(unknown).toHaveText(/任务数:\s*5\s*·\s*计划 未知/);
    // 零任务历史（空批次）维持原口径，不出现未知误导。
    state.runs = [makeRun({ status: 'SUCCESS', errorMessage: null, taskCount: 0, taskCounts: {} })];
    state.tasks = [];
    await page.goto(`${BASE}/workshop/pipeline/jobs/${JOB_ID}`, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('.ro-panel', { timeout: 15000 });
    await expect(page.locator('[data-testid="run-batch-unknown"]')).toHaveCount(0);
    await expect(page.locator('.ro-tasks')).toHaveText(/任务数:\s*0/);
  });
});
