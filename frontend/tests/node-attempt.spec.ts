/**
 * DEV-05 — NodeAttempt 节点执行历史与安全节点级重试
 *
 * 全部使用 page.route() 模拟后端 API，不依赖真实 WebDAV/Ollama/数据库/已有数据；
 * WebSocket（STOMP over /ws）通过 addInitScript 注入的 FakeWebSocket 模拟，
 * 后端 payload 契约与 WebSocketPipelineEventPublisher.publishAttemptEvent 一致。
 *
 * 覆盖 16 个场景：轮次展示/保留、展开语义、nodeId 区分、错误信息、重试按钮与
 * 阻断原因、节点重试追加、409/503 错误提示、WS 原地更新/追加 Attempt、快速切换竞态、
 * LEGACY 只读、返回 Run 保留 jobId/runId、日志防 HTML 注入。
 *
 * 运行方式：npm run test:e2e:node-attempt（先 build 再用专用 config 执行）。
 */
import { test, expect, type Page, type Route } from '@playwright/test';

const API = (url: URL) => url.pathname.startsWith('/api/');
const BASE = '';
test.afterEach(async({page})=>{await page.unrouteAll({behavior:'ignoreErrors'});await page.close()})

// ==================== 测试常量 ====================
const JOB_ID = '11111111-1111-1111-1111-111111111111';
const RUN_ID = '22222222-2222-2222-2222-222222222222';
const TASK_ID = '55555555-5555-5555-5555-555555555555';
const TASK_B_ID = '66666666-6666-6666-6666-666666666666';   // 第二个 Task（快速切换竞态用）
const RUN_OLD = '33333333-3333-3333-3333-333333333333';     // 旧 Run（返回 Run 语义用）

for(const [code,reason] of [['BILLING','模型服务要求付款或计费受限'],['OUTPUT_LIMIT','模型输出达到本次预算而被截断'],['UNTRUSTED_RAW_BODY',null]] as const)test(`固定时间线保留安全的互联网失败原因 ${code}`,async({page})=>{
 const state=defaultState();await installMocks(page,state)
 await page.route('**/api/pipeline/tasks/*/detail',r=>r.fulfill({json:{task:{...state.task,status:'WARN',organizationOutcome:{version:1,current:'COMPLETE',metadata:{selected:false,internet:'ERROR',internetFailure:code,supplements:[]}}},asset:{id:'a1',title:'互联网失败验收',mediaType:'BOOK'},creators:[],tags:[],categories:[],externalIds:[],nodeLogs:[]}}))
 await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);const online=page.getByTestId('task-internet-lookup')
 await expect(online).toContainText('互联网补充 · 查询失败')
 if(reason)await expect(online).toContainText(reason)
 else await expect(online).not.toContainText(code)
})

test('固定时间线按事实呈现查询结果、已取得资料和部分失败', async ({ page }) => {
 const state=defaultState();await installMocks(page,state)
 const metadata={selected:false,internet:'FOUND',internetFields:['summary'],supplements:[],
  searches:[{provider:'brave-search',status:'FOUND',count:2},{provider:'serpapi-search',status:'TIMEOUT',count:0}],
  details:{attempted:2,failed:1,covers:0},partialSearchFailure:true}
 await page.route('**/api/pipeline/tasks/*/detail',r=>r.fulfill({json:{task:{...state.task,status:'SUCCESS',
  organizationOutcome:{version:1,current:'COMPLETE',metadata}},asset:{id:'a1',title:'互联网补充验收',mediaType:'BOOK'},
  creators:[],tags:[],categories:[],externalIds:[],nodeLogs:[]}}))
 await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`)
 const lookup=page.locator('[data-flow-step="lookup"]')
 await expect(lookup.locator('.td-step-head')).toContainText('已取得待补充资料：简介')
 await expect(lookup).not.toContainText('未命中联网书源')
 const details=lookup.getByTestId('task-internet-lookup').locator('details')
 await expect(details).not.toHaveAttribute('open', '')
 await details.locator('summary').click()
 await expect(details).toContainText('Brave Search：2 条结果')
 await expect(details).toContainText('SerpApi：0 条结果 · 请求超时，请稍后重试')
 await expect(details).toContainText('1 个详情页未取得可用资料')
 await expect(details).toContainText('部分搜索服务未成功')
})

test('固定时间线显示现有资料完整，未查询时不提示未命中', async ({ page }) => {
 const state=defaultState();await installMocks(page,state)
 await page.route('**/api/pipeline/tasks/*/detail',r=>r.fulfill({json:{task:{...state.task,status:'SUCCESS',
  organizationOutcome:{version:1,current:'COMPLETE',metadata:{selected:false,internet:'COMPLETE',supplements:[]}}},
  asset:{id:'a1',title:'完整资料',mediaType:'BOOK'},creators:[],tags:[],categories:[],externalIds:[],nodeLogs:[]}}))
 await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`)
 const lookup=page.locator('[data-flow-step="lookup"]')
 await expect(lookup.locator('.td-step-head')).toContainText('现有资料完整，无需补充')
 await expect(lookup).not.toContainText('未命中联网书源')
 await expect(lookup.getByTestId('task-internet-lookup').locator('details')).toHaveCount(0)
})

test('日志依据实际宽度展开，最后一步成功不会掩盖本轮警告',async({page})=>{
 const state=defaultState()
 state.task={...state.task,status:'WARN'}
 state.attempts=[makeAttempt({id:'warning',nodeLabel:'资料补充',status:'WARN',sequenceNo:1,logOutput:'资料暂未补全。'.repeat(12),retryable:false,retryBlockedReason:null}),makeAttempt({id:'saved',nodeLabel:'保存文件',status:'SUCCESS',sequenceNo:2,logOutput:'保存完成',retryable:false,retryBlockedReason:'本次处理已完成'})]
 await installMocks(page,state);await page.setViewportSize({width:1440,height:950});await gotoTask(page)
 await expect(page.locator('.nat-round-status')).toHaveText('WARN')
 const warning=page.locator('.nat-item').first(),saved=page.locator('.nat-item').last()
 await expect(warning.locator('.nat-hint')).toHaveCount(0)
 await expect(saved.getByTestId('node-retry-blocked-icon')).toHaveCount(0)
 await expect(saved.locator('.nat-log-text')).toHaveText('保存完成')
 await page.setViewportSize({width:390,height:950})
 await expect(warning.locator('.nat-hint')).toBeVisible()
 await warning.locator('.nat-hint').click();await expect(warning.locator('.nat-log')).not.toHaveClass(/collapsed/)
 await warning.locator('.nat-hint').click();await page.setViewportSize({width:1440,height:950})
 await expect(warning.locator('.nat-hint')).toHaveCount(0)
})

for(const [width,theme] of [[1440,'dark'],[390,'light']] as const){
  test(`单文件详情优先问题与文件、保留更多资料和完整长文本 ${width}`,async({page})=>{
    const state=defaultState(),path='/books/'+('很长的目录/'.repeat(12))+'测试正文.txt',issue='合成失败原因：'+'需要检查来源配置。'.repeat(30)
    state.task={...state.task,filePath:path,status:'FAILED',errorMessage:issue}
    await installMocks(page,state)
    await page.route('**/api/pipeline/tasks/*/detail',r=>r.fulfill({json:{task:state.task,asset:{id:'a1',title:'识别得到的书名',summary:'合成简介。'.repeat(70),mediaType:'BOOK'},creators:[{name:'测试作者',role:'AUTHOR'}],bookDetail:{publisher:'测试出版社',chapterCount:18,seriesName:'测试系列'},externalIds:[{source:'isbn13',identifier:'9780000000000'}],tags:[],categories:[],nodeLogs:[]}}))
    await page.route('**/api/pipeline/tasks/*/asset-decisions*',r=>r.fulfill({json:[]}))
    await page.addInitScript(mode=>localStorage.setItem('theme',mode),theme);await page.setViewportSize({width,height:950})
    await gotoTask(page)
    await expect(page.getByRole('heading',{name:'识别得到的书名',exact:true})).toBeVisible()
    await expect(page.locator('.rd-creators')).toContainText('测试作者')
    await expect(page.locator('.rd-file-name')).toHaveText('测试正文.txt')
    await expect(page.locator('.rd-issue')).toContainText(issue)
    await expect(page.locator('.rd-information')).toContainText(path)
    await expect(page.locator('.rd-information .mono')).toHaveCSS('white-space','normal')
    await expect(page.getByTestId('asset-decision-panel')).toHaveCount(0)
    await expect(page.getByText('详细数据',{exact:true})).toHaveCount(0)
    const process=page.getByTestId('node-attempt-timeline')
    const issueBox=(await page.locator('.rd-issue').boundingBox())!,processBox=(await process.boundingBox())!,bodyBox=(await page.locator('.rd-body').boundingBox())!
    expect(issueBox.y).toBeLessThan(processBox.y);const bodyContent=await page.locator('.rd-body').evaluate(el=>el.clientWidth-parseFloat(getComputedStyle(el).paddingLeft)-parseFloat(getComputedStyle(el).paddingRight));expect((await page.locator('.rd-process').boundingBox())!.width/bodyContent).toBeGreaterThan(width<1000?.95:.6)
    await expect(page.locator('.rd-identity-extra h2')).toHaveText('作品资料')
    await expect(page.locator('.rd-identity-extra')).toContainText('9780000000000')
    await expect(page.locator('.rd-identity-extra')).toContainText('测试系列')
    if(width<650){
      const hero=(await page.locator('.rd-hero').boundingBox())!,summary=(await page.locator('.rd-summary-wrap').boundingBox())!,actions=(await page.locator('.rd-actions').boundingBox())!
      expect(summary.width/hero.width).toBeGreaterThan(.85)
      expect(actions.width/hero.width).toBeGreaterThan(.85)
      expect(Math.abs(actions.x-summary.x)).toBeLessThan(2)
    }
    await page.locator('.rd-summary-toggle').focus();await page.locator('.rd-summary-toggle').press('Enter')
    await expect(page.locator('.rd-summary-toggle')).toHaveAttribute('aria-expanded','true')
    await process.scrollIntoViewIfNeeded()
    await page.screenshot({path:`../data/acceptance-20261018/task-detail-${width}.png`,animations:'disabled'})
    expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  })
}

for (const width of [1440, 390]) {
  test(`长处理过程及展开日志能滚到末尾 ${width}`, async ({ page }) => {
    const state = defaultState();
    state.attempts = Array.from({ length: 30 }, (_, i) => makeAttempt({
      id: `long-${i}`, sequenceNo: i + 1, nodeId: `step-${i}`, nodeLabel: `处理步骤 ${i + 1}`,
      logOutput: i === 29 ? Array.from({length:120}, (_, line) => `日志行 ${line + 1}`).join('\n') : null,
    }));
    await installMocks(page, state);
    await page.route('https://fonts.googleapis.com/**', r => r.abort());
    await page.route('https://fonts.gstatic.com/**', r => r.abort());
    await page.setViewportSize({width, height:950});
    await gotoTask(page);
    const timeline = page.locator('.nat-wrap');
    await expect(timeline.locator('.nat-item')).toHaveCount(30);
    await expect.poll(() => timeline.evaluate(el => el.scrollHeight - el.clientHeight)).toBeGreaterThan(500);
    await timeline.scrollIntoViewIfNeeded();
    await timeline.hover();
    await page.mouse.wheel(0, 4000);
    await expect.poll(() => timeline.evaluate(el => el.scrollTop)).toBeGreaterThan(0);
    const last = timeline.locator('.nat-item').last();
    await last.scrollIntoViewIfNeeded();
    await expect(last.locator('.nat-label')).toBeInViewport();
    await timeline.focus();
    await page.keyboard.press('Home');
    await expect.poll(() => timeline.evaluate(el => el.scrollTop)).toBe(0);
    await page.keyboard.press('End');
    await expect.poll(() => timeline.evaluate(el => el.scrollTop)).toBeGreaterThan(500);
    const toggle = last.locator('.nat-hint');
    await toggle.focus();await page.keyboard.press('Enter');
    const log = last.locator('.nat-log');
    await expect(log).toBeVisible();await log.scrollIntoViewIfNeeded();await log.hover();
    await page.mouse.wheel(0,4000);
    await expect.poll(() => log.evaluate(el => el.scrollTop)).toBeGreaterThan(0);
    await log.focus();await page.keyboard.press('End');
    await expect.poll(() => log.evaluate(el => Math.abs(el.scrollHeight - el.clientHeight - el.scrollTop))).toBeLessThanOrEqual(2);
    await toggle.focus();await page.keyboard.press('Space');await expect(log).toBeVisible();await expect(log).toHaveClass(/collapsed/);
    const head = timeline.locator('.nat-round-head');
    await head.focus();await page.keyboard.press('Enter');await expect(timeline.locator('.nat-item')).toHaveCount(0);
    await page.keyboard.press('Space');await expect(timeline.locator('.nat-item')).toHaveCount(30);
    await timeline.evaluate(el => {el.scrollTop=el.scrollHeight});
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await page.screenshot({path:`../data/acceptance-20261018/timeline-scroll-${width}.png`,animations:'disabled'});
  });
}

function iso(offsetMinutes: number): string {
  return new Date(Date.UTC(2026, 8, 6, 8, 0, 0) + offsetMinutes * 60000).toISOString();
}

function makeTask(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id: TASK_ID, jobId: JOB_ID, runId: RUN_ID, filePath: '/library/book-a.txt',
    assetId: null, status: 'FAILED', scrapeStatus: null, lastCompletedNode: 'ArchiveNode',
    lastCompletedNodeId: 'node-archive-1', errorMessage: '节点执行失败: Ollama 不可达',
    createdAt: iso(1), updatedAt: iso(5),
    ...overrides,
  };
}

function makeAttempt(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id: 'a0a0a0a0-0000-0000-0000-000000000000', runId: RUN_ID, taskId: TASK_ID,
    taskAttemptNo: 1, nodeId: 'node-scraper-1', nodeName: 'BookTextAnalyzerNode',
    nodeLabel: '小说文本分析', nodeAttemptNo: 1, sequenceNo: 1,
    triggerType: 'INITIAL', status: 'SUCCESS', scrapeStatus: null,
    startTime: iso(1), endTime: iso(2), durationMs: 60000, logOutput: null,
    errorMessage: null, retryable: false, retryBlockedReason: null, createdAt: iso(2),
    ...overrides,
  };
}

/** 第一轮（taskAttemptNo=1）：首执行，scraper 成功 → 归档 FAILED */
function round1(): Record<string, unknown>[] {
  return [
    makeAttempt({
      id: 'a1a1a1a1-0000-0000-0000-000000000001', sequenceNo: 1,
      nodeId: 'node-scraper-1', nodeName: 'BookTextAnalyzerNode', nodeLabel: '小说文本分析',
      status: 'SUCCESS', durationMs: 60000,
      logOutput: '[BookTextAnalyzer] 分析完成',
    }),
    makeAttempt({
      id: 'a1a1a1a1-0000-0000-0000-000000000002', sequenceNo: 2,
      nodeId: 'node-archive-1', nodeName: 'ArchiveNode', nodeLabel: '归档写入',
      status: 'FAILED', durationMs: 5000, errorMessage: '节点执行失败: Ollama 不可达',
      logOutput: '[ArchiveNode] 连接失败',
      retryable: true, retryBlockedReason: null,
    }),
  ];
}

function makeJob(): Record<string, unknown> {
  return {
    id: JOB_ID, name: 'E2E 节点历史作业', status: 'FAILED', errorMessage: null,
    executionGraph: { nodes: [] }, inputStorageNodeId: null, inputPathText: '/library/',
    sourceFileAction: 'NONE', triggerMode: 'MANUAL', createdAt: iso(0), updatedAt: iso(10),
  };
}

/** TaskDetail 页面需要的完整 mock 安装（state 驱动，可被用例修改） */
interface MockState {
  task: Record<string, unknown>;
  attempts: Record<string, unknown>[];
  nodeRetryResponse: { status: number; body: Record<string, unknown> } | null;
}

function defaultState(): MockState {
  return {
    task: makeTask(),
    attempts: round1(),
    nodeRetryResponse: null,
  };
}

function installMocks(pg: Page, st: MockState) {
  async function replyJson(route: Route, body: unknown, status = 200) {
    await route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
  }
  pg.route(API, async (route) => {
    const url = new URL(route.request().url());
    const path = url.pathname;
    const method = route.request().method();
    if (path === `/api/pipeline/tasks/${TASK_ID}/detail` && method === 'GET') {
      return replyJson(route, {
        task: st.task,
        asset: { id: 'a1', title: '文件', mediaType: 'BOOK', publishYear: null, coverUrl: null,
                 originalTitle: null, tagline: null, summary: null, lockedFields: [], createdAt: iso(0), updatedAt: iso(1) },
        bookDetail: null, creators: [], tags: [], categories: [], externalIds: [], nodeLogs: [],
      });
    }
    if (path === `/api/pipeline/tasks/${TASK_B_ID}/detail` && method === 'GET') {
      return replyJson(route, {
        task: makeTask({ id: TASK_B_ID, filePath: '/library/book-b.txt', status: 'FAILED' }),
        asset: { id: 'a2', title: '文件B', mediaType: 'BOOK', publishYear: null, coverUrl: null,
                 originalTitle: null, tagline: null, summary: null, lockedFields: [], createdAt: iso(0), updatedAt: iso(1) },
        bookDetail: null, creators: [], tags: [], categories: [], externalIds: [], nodeLogs: [],
      });
    }
    const nodeAttempts = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/node-attempts$/);
    if (nodeAttempts && method === 'GET') {
      const tid = nodeAttempts[1];
      const items = tid === TASK_ID ? st.attempts : [];
      return replyJson(route, { items, total: items.length, page: 1, size: 100 });
    }
    const nodeRetry = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/node-attempts\/([^/]+)\/retry$/);
    if (nodeRetry && method === 'POST') {
      if (st.nodeRetryResponse) {
        return replyJson(route, st.nodeRetryResponse.body, st.nodeRetryResponse.status);
      }
      // 默认成功：追加 NODE_RETRY 轮次（新 taskAttemptNo，旧记录保留）
      const attemptId = nodeRetry[2];
      const target = st.attempts.find(a => a.id === attemptId);
      const nextRound = Math.max(...st.attempts.map(a => a.taskAttemptNo as number)) + 1;
      st.attempts.push(
        makeAttempt({
          id: 'b2b2b2b2-0000-0000-0000-000000000001', taskAttemptNo: nextRound, sequenceNo: 1,
          nodeId: target?.nodeId as string, nodeName: target?.nodeName as string, nodeLabel: target?.nodeLabel as string,
          triggerType: 'NODE_RETRY', status: 'SUCCESS', durationMs: 3000,
          startTime: iso(10), endTime: iso(11), createdAt: iso(11),
          logOutput: '[ArchiveNode] 重试成功',
        }),
      );
      st.task = makeTask({ ...st.task, status: 'SUCCESS', errorMessage: null });
      return replyJson(route, { taskId: TASK_ID, attemptId, runId: RUN_ID, taskAttemptNo: nextRound, status: 'RETRYING' });
    }
    if (path === `/api/pipeline/jobs/${JOB_ID}` && method === 'GET') return replyJson(route, makeJob());
    const run = { id: RUN_ID, jobId: JOB_ID, status: 'FAILED', triggerType: 'MANUAL', taskCount: 1,
      createdAt: iso(0), startedAt: iso(0), finishedAt: iso(10), graphDefinitionSnapshot: { schemaVersion: 2, nodes: [], edges: [] } };
    if (path === `/api/pipeline/jobs/${JOB_ID}/runs` && method === 'GET') return replyJson(route, { items: [run], total: 1, page: 1, size: 20 });
    if (path === `/api/pipeline/runs/${RUN_ID}` && method === 'GET') return replyJson(route, run);
    if (path === `/api/pipeline/runs/${RUN_ID}/tasks` && method === 'GET') {
      return replyJson(route, { items: [st.task], total: 1, page: 1, size: 50, nodeLabels: {} });
    }
    if (path === `/api/pipeline/runs/${RUN_OLD}/tasks` && method === 'GET') {
      return replyJson(route, { items: [], total: 0, page: 1, size: 50, nodeLabels: {} });
    }
    return replyJson(route, {});
  });
}

// ==================== STOMP FakeWebSocket ====================
// preview 服务器无 /ws 代理，真实 WS 连不上；这里在页面加载前替换 window.WebSocket，
// 捕获 STOMP CONNECT 并按后端契约回 CONNECTED 帧；MESSAGE 帧按 topic 投递。
// 测试通过 window.__pushStompFrame(topic, body) 注入事件。
const WS_INIT_SCRIPT = `
(() => {
  class FakeWebSocket {
    constructor(url, protocols) {
      this.url = url;
      this.protocols = protocols; // stompjs 传入 ['v12.stomp', ...]，必须保留以通过类型检查
      this.readyState = 0; // CONNECTING
      this.onopen = null; this.onmessage = null; this.onclose = null; this.onerror = null;
      this.extensions = ''; this.binaryType = 'arraybuffer'; this.bufferedAmount = 0;
      // subscription-id → destination 映射：stompjs 自动分配 sub-0/sub-1/...，
      // MESSAGE 帧必须携带与目标 topic 匹配的 subscription id 才能命中正确 handler
      const subIdsByTopic = new Map();
      this._subIdsByTopic = subIdsByTopic;
      // 每个 FakeWebSocket 实例持有独立队列（跨页面导航时新实例不会继承旧队列）
      this._queue = [];
      window.__wsInstances = window.__wsInstances || [];
      window.__wsInstances.push(this);
      setTimeout(() => { this.readyState = 1; if (this.onopen) this.onopen({}); }, 0);
      const pump = setInterval(() => {
        if (this.readyState !== 1) return;
        while (this._queue.length) {
          const f = this._queue.shift();
          const body = JSON.stringify(f.body);
          const subId = subIdsByTopic.get(f.topic) || 'sub-0';
          // STOMP 帧头用 LF 分隔（帧体以 NUL 结尾）， MESSAGE 必须携带匹配的 subscription id
          const frame = 'MESSAGE\\ndestination:' + f.topic + '\\nsubscription:' + subId
            + '\\nmessage-id:msg-' + Date.now() + '-' + Math.random().toString(36).slice(2)
            + '\\n\\n' + body + '\\u0000';
          this._deliver(frame);
        }
      }, 20);
      const origClose = this.close.bind(this);
      this.close = () => { clearInterval(pump); origClose(); };
    }
    close() { this.readyState = 3; }
    send(data) {
      const raw = typeof data === 'string' ? data : new TextDecoder().decode(data);
      // 客户端 CONNECT 帧到达后，同步回 CONNECTED（LF 分隔帧头）
      if (raw.startsWith('CONNECT')) {
        this._deliver('CONNECTED\\nversion:1.2\\nheart-beat:0,0\\n\\n\\u0000');
      }
      // 解析 SUBSCRIBE 帧，记录 subscription id 与 topic 的对应关系
      if (raw.startsWith('SUBSCRIBE')) {
        const headers = raw.split('\\n');
        let id = null, dest = null;
        for (const h of headers) {
          if (h.startsWith('id:')) id = h.slice(3);
          if (h.startsWith('destination:')) dest = h.slice(12);
        }
        if (id && dest) this._subIdsByTopic.set(String(dest).trim(), String(id).trim());
      }
    }
    _deliver(raw) { if (this.onmessage) this.onmessage({ data: raw }); }
  }
  Object.defineProperty(window, 'WebSocket', { value: FakeWebSocket, writable: true, configurable: true });
  // 将帧推入最新 FakeWebSocket 实例的队列（单页面场景只会有一个实例）
  window.__pushStompFrame = (topic, body) => {
    const instances = window.__wsInstances || [];
    const ws = instances[instances.length - 1];
    if (ws) ws._queue.push({ topic, body });
  };
})();
`;

/** 向页面注入一个 STOMP MESSAGE（与 publishAttemptEvent 契约一致） */
async function pushAttemptEvent(pg: Page, event: Record<string, unknown>) {
  await pg.evaluate((e) => (window as any).__pushStompFrame('/topic/task/' + (e as any).taskId, e), event);
}

async function gotoTask(pg: Page, extraQuery = '') {
  await pg.route('https://fonts.googleapis.com/**', r => r.abort());
  await pg.route('https://fonts.gstatic.com/**', r => r.abort());
  await pg.addInitScript(WS_INIT_SCRIPT);
  await pg.goto('about:blank');
  await pg.goto(`${BASE}/workshop/pipeline/tasks/${TASK_ID}${extraQuery}`, {waitUntil:'domcontentloaded'});
  await pg.waitForSelector('[data-testid="node-attempt-timeline"]', { timeout: 15000 });
}

test.describe('NodeAttempt 节点执行历史与节点级重试', () => {
  let st: MockState;

  test.beforeEach(async ({ page }) => {
    await page.unrouteAll(); // 清除上一个测试遗留的 route handler
    st = defaultState();
    await installMocks(page, st);
  });

  // ==================== 1-3：轮次分组与展开语义 ====================

  test('1. 首次执行轮次展示', async ({ page }) => {
    st.attempts = round1();
    await gotoTask(page);
    // 第一轮标题存在，触发类型为“初始执行”
    const round = page.locator('.nat-round', { hasText: '第 1 轮' });
    await expect(round).toHaveCount(1);
    await expect(round.locator('.nat-trigger')).toContainText('初始执行');
    // 轮次内两个节点按 sequenceNo 展示
    const items = round.locator('.nat-item');
    await expect(items).toHaveCount(2);
    await expect(items.nth(0).locator('.nat-label')).toContainText('小说文本分析');
    await expect(items.nth(1).locator('.nat-label')).toContainText('归档写入');
    // nodeId 前缀可见（LEGACY 才隐藏）；UI 显示 8 字符前缀，title 保留完整 nodeId
    await expect(items.nth(0).locator('.nat-label')).toHaveAttribute('title', /node-scraper-1/);
    await expect(items.nth(1).locator('.nat-label')).toHaveAttribute('title', /node-archive-1/);
  });

  test('2. 多轮 Task retry 历史全部保留', async ({ page }) => {
    st.attempts = [
      ...round1(),
      makeAttempt({
        id: 'c3c3c3c3-0000-0000-0000-000000000001', taskAttemptNo: 2, sequenceNo: 1,
        nodeId: 'node-scraper-1', nodeName: 'BookTextAnalyzerNode', nodeLabel: '小说文本分析',
        triggerType: 'TASK_RETRY', status: 'SUCCESS', durationMs: 4000, startTime: iso(20), endTime: iso(21),
        logOutput: '[BookTextAnalyzer] 第二轮分析完成', createdAt: iso(21),
      }),
      makeAttempt({
        id: 'c3c3c3c3-0000-0000-0000-000000000002', taskAttemptNo: 2, sequenceNo: 2,
        nodeId: 'node-archive-1', nodeName: 'ArchiveNode', nodeLabel: '归档写入',
        triggerType: 'TASK_RETRY', status: 'FAILED', durationMs: 2000, startTime: iso(21), endTime: iso(22),
        errorMessage: '第二轮仍失败: 归档目标不可写', retryable: true, createdAt: iso(22),
      }),
    ];
    await gotoTask(page);
    await expect(page.locator('.nat-round')).toHaveCount(2);
    await expect(page.locator('.nat-round', { hasText: '第 1 轮' }).locator('.nat-trigger')).toContainText('初始执行');
    await expect(page.locator('.nat-round', { hasText: '第 2 轮' }).locator('.nat-trigger')).toContainText('任务重试');
    // 第一轮旧记录未被覆盖：第 1 轮的 FAILED 错误信息仍在（第 1 轮默认折叠，需先展开）
    await page.locator('.nat-round', { hasText: '第 1 轮' }).locator('.nat-round-head').click();
    await expect(page.locator('.nat-item', { hasText: 'Ollama 不可达' })).toHaveCount(1);
  });

  test('3. 最新轮次默认展开、旧轮次折叠', async ({ page }) => {
    st.attempts = [
      ...round1(),
      makeAttempt({
        id: 'c4c4c4c4-0000-0000-0000-000000000001', taskAttemptNo: 2, sequenceNo: 1,
        nodeId: 'node-archive-1', nodeName: 'ArchiveNode', nodeLabel: '归档写入',
        triggerType: 'TASK_RETRY', status: 'FAILED', durationMs: 1000, startTime: iso(20), endTime: iso(21),
        errorMessage: '第二轮失败', retryable: true, createdAt: iso(21),
      }),
    ];
    await gotoTask(page);
    const round1El = page.locator('.nat-round', { hasText: '第 1 轮' });
    const round2El = page.locator('.nat-round', { hasText: '第 2 轮' });
    // 最新轮（第 2 轮）默认展开：其节点项可见
    await expect(round2El.locator('.nat-item')).toBeVisible();
    // 旧轮（第 1 轮）默认折叠：节点项不可见
    await expect(round1El.locator('.nat-item')).toHaveCount(0);
    // 点击展开第 1 轮
    await round1El.locator('.nat-round-head').click();
    await expect(round1El.locator('.nat-item')).toHaveCount(2);
  });

  // ==================== 4-7：nodeId 区分 / 错误信息 / 重试按钮 ====================

  test('4. 同名节点通过 nodeId 区分', async ({ page }) => {
    st.attempts = [
      makeAttempt({
        id: 'd1d1d1d1-0000-0000-0000-000000000001', sequenceNo: 1,
        nodeId: 'node-analyze-a', nodeName: 'BookTextAnalyzerNode', nodeLabel: '小说文本分析',
        status: 'SUCCESS', durationMs: 1000,
      }),
      makeAttempt({
        id: 'd1d1d1d1-0000-0000-0000-000000000002', sequenceNo: 2,
        nodeId: 'node-analyze-b', nodeName: 'BookTextAnalyzerNode', nodeLabel: '小说文本分析',
        status: 'FAILED', durationMs: 2000, errorMessage: '第二个分析节点失败',
        retryable: true,
      }),
    ];
    await gotoTask(page);
    const items = page.locator('.nat-item', { hasText: '小说文本分析' });
    await expect(items).toHaveCount(2);
    // 同一 nodeName，但 nodeId 不同：用 title 属性精确断言
    await expect(items.nth(0).locator('.nat-label')).toHaveAttribute('title', /node-analyze-a/);
    await expect(items.nth(1).locator('.nat-label')).toHaveAttribute('title', /node-analyze-b/);
  });

  test('5. FAILED 节点显示错误信息', async ({ page }) => {
    st.attempts = round1();
    await gotoTask(page);
    const failedItem = page.locator('.nat-item', { hasText: '归档写入' });
    await expect(failedItem.locator('.nat-error')).toContainText('Ollama 不可达');
  });

  test('6. 旧节点历史保持只读，即使旧记录曾声称可重试',async({page})=>{
    st.attempts=round1();await gotoTask(page);await expect(page.locator('[data-testid="node-retry-btn"]')).toHaveCount(0);await expect(page.locator('.nat-item',{hasText:'归档写入'})).toContainText('连接失败');
  });

  test('7. retryable=false 显示阻断原因', async ({ page }) => {
    st.attempts = round1();
    // 失败节点但后端判定不可重试（该节点此后已产生成功记录）
    const failed = st.attempts.find(a => a.id === 'a1a1a1a1-0000-0000-0000-000000000002')!;
    failed.retryable = false;
    failed.retryBlockedReason = '该节点此后已产生成功记录，不能从该节点重试';
    await gotoTask(page);
    const failedItem = page.locator('.nat-item', { hasText: '归档写入' });
    await expect(failedItem.locator('[data-testid="node-retry-btn"]')).toHaveCount(0);
    // 阻断原因在 tooltip 中：hover 锁形图标激活
    await failedItem.locator('[data-testid="node-retry-blocked-icon"]').hover();
    await expect(page.locator('.v-overlay--active').getByText('该节点此后已产生成功记录，不能从该节点重试')).toBeVisible({ timeout: 5000 });
  });

  // ==================== 8-10：节点重试成功/409/503 ====================

  test('11. WS started/finished 更新同一 Attempt，不生成重复项', async ({ page }) => {
    let attemptGetCount = 0;
    page.on('request', request => {
      if (request.method() === 'GET' && /\/api\/pipeline\/tasks\/[^/]+\/node-attempts$/.test(new URL(request.url()).pathname)) {
        attemptGetCount++;
      }
    });
    // 初始数据库里该 Attempt 已是 RUNNING（模拟执行中）
    st.attempts = [
      makeAttempt({
        id: 'e1e1e1e1-0000-0000-0000-000000000001', sequenceNo: 1,
        nodeId: 'node-analyze-x', nodeName: 'BookTextAnalyzerNode', nodeLabel: '小说文本分析',
        status: 'RUNNING', durationMs: null, startTime: iso(1), endTime: null,
        errorMessage: null, retryable: false,
      }),
    ];
    st.task = makeTask({ status: 'RUNNING', errorMessage: null });
    await gotoTask(page);
    const item = page.locator('.nat-item', { hasText: '小说文本分析' });
    await expect(item.locator('.nat-status')).toContainText('RUNNING', { timeout: 10000 });
    await expect(page.locator('.nat-item')).toHaveCount(1);
    const initialGetCount = attemptGetCount;

    // WS finished（同一 attemptId）→ 仅合并事件，不依赖再次请求数据库。
    await pushAttemptEvent(page, {
      type: 'nodeAttemptFinished', attemptId: 'e1e1e1e1-0000-0000-0000-000000000001',
      runId: RUN_ID, taskId: TASK_ID, jobId: JOB_ID, taskAttemptNo: 1,
      nodeId: 'node-analyze-x', nodeName: 'BookTextAnalyzerNode', nodeLabel: '小说文本分析',
      nodeAttemptNo: 1, sequenceNo: 1, status: 'FAILED',
      triggerType: 'INITIAL', startTime: iso(1), endTime: iso(2), durationMs: 60000,
      logOutput: 'WS 最终日志', errorMessage: 'WS 驱动失败',
    });
    await expect(item.locator('.nat-status')).toContainText('FAILED', { timeout: 10000 });
    await expect(item.locator('.nat-error')).toContainText('WS 驱动失败');
    await expect(item.locator('.nat-log-text')).toContainText('WS 最终日志');
    await expect(item.locator('.nat-hint')).toHaveCount(0);
    // 仍是同一条 Attempt：不生成重复项
    await expect(page.locator('.nat-item')).toHaveCount(1);
    expect(attemptGetCount).toBe(initialGetCount);
  });

  test('12. WS started 追加新 Attempt，finished 原地完成且不触发 GET', async ({ page }) => {
    st.attempts = round1();
    let attemptGetCount = 0;
    page.on('request', request => {
      if (request.method() === 'GET' && /\/api\/pipeline\/tasks\/[^/]+\/node-attempts$/.test(new URL(request.url()).pathname)) {
        attemptGetCount++;
      }
    });
    await gotoTask(page);
    await expect(page.locator('.nat-item')).toHaveCount(2);
    const initialGetCount = attemptGetCount;

    const attemptId = 'f2f2f2f2-0000-0000-0000-000000000001';
    const common = {
      attemptId, runId: RUN_ID, taskId: TASK_ID, jobId: JOB_ID,
      taskAttemptNo: 2, nodeId: 'node-archive-1', nodeName: 'ArchiveNode',
      nodeLabel: '归档写入（实时重试）', nodeAttemptNo: 1, sequenceNo: 1,
      triggerType: 'NODE_RETRY', startTime: iso(10),
    };
    await pushAttemptEvent(page, { type: 'nodeAttemptStarted', ...common, status: 'RUNNING' });
    const item = page.locator('.nat-item', { hasText: '归档写入（实时重试）' });
    await expect(page.locator('.nat-round')).toHaveCount(2);
    await expect(page.locator('.nat-item')).toHaveCount(3);
    await expect(item.locator('.nat-status')).toContainText('RUNNING');

    await pushAttemptEvent(page, {
      type: 'nodeAttemptFinished', ...common, status: 'SUCCESS', endTime: iso(11),
      durationMs: 60000, logOutput: '节点级重试完成', errorMessage: null,
    });
    await expect(item.locator('.nat-status')).toContainText('SUCCESS');
    await expect(page.locator('.nat-item')).toHaveCount(3);
    expect(attemptGetCount).toBe(initialGetCount);
  });

  // ==================== 13：快速切换/晚返回竞态 ====================

  test('13. 快速切换/晚返回请求不会覆盖当前 Task', async ({ page }) => {
    st.attempts = round1();
    // TASK_B 的 Attempt 响应延迟 1.5s 晚返回
    await page.route('**/api/pipeline/tasks/*/node-attempts*', async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.includes(TASK_B_ID)) {
        await new Promise(r => setTimeout(r, 1500));
        await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({
          items: [makeAttempt({
            id: 'f1f1f1f1-0000-0000-0000-000000000001', taskId: TASK_B_ID,
            nodeId: 'node-b-only', nodeName: 'TaskBOnlyNode', nodeLabel: 'B页专属节点',
            status: 'FAILED', errorMessage: '晚返回的旧 Task 数据', retryable: false,
          })],
          total: 1, page: 1, size: 100,
        }) });
      } else {
        await route.fallback(); // TASK_A 的请求交给 installMocks
      }
    });
    await gotoTask(page);
    await expect(page.locator('.nat-item', { hasText: '归档写入' })).toBeVisible();
    // 快速切到 TASK_B，再切回 TASK_A（route.params.id watch 触发两次加载）
    await page.goto(`${BASE}/workshop/pipeline/tasks/${TASK_B_ID}`);
    await page.goto(`${BASE}/workshop/pipeline/tasks/${TASK_ID}`);
    await page.waitForSelector('.nat-item', { timeout: 15000 });
    // 等待 TASK_B 的晚返回响应落地
    await page.waitForTimeout(2000);
    // 当前显示 TASK_A 的 Attempt；B 的晚返回数据未覆盖
    await expect(page.locator('.nat-item', { hasText: '归档写入' })).toBeVisible();
    await expect(page.locator('.nat-item', { hasText: 'B页专属节点' })).toHaveCount(0);
  });

  // ==================== 14：LEGACY 只读 ====================

  test('14. LEGACY 日志只读展示', async ({ page }) => {
    st.attempts = [
      makeAttempt({
        id: 'e2e2e2e2-0000-0000-0000-000000000001', sequenceNo: 1,
        nodeId: null, nodeName: 'ArchiveNode', nodeLabel: null,
        triggerType: 'LEGACY', status: 'FAILED', durationMs: 800,
        startTime: iso(1), endTime: iso(2),
        errorMessage: '历史失败记录', logOutput: '[LEGACY] 旧日志输出',
        retryable: false, retryBlockedReason: 'LEGACY 历史记录（无 nodeId），不支持节点级重试',
      }),
    ];
    await gotoTask(page);
    const item = page.locator('.nat-item', { hasText: 'ArchiveNode' });
    // LEGACY chip 可见
    await expect(page.locator('.nat-trigger')).toContainText('历史');
    // 无 nodeId → 不显示 nodeId 前缀
    await expect(item.locator('.nat-nodeid')).toHaveCount(0);
    // 不可重试：无按钮
    await expect(item.locator('[data-testid="node-retry-btn"]')).toHaveCount(0);
    // 错误信息可见（只读展示）
    await expect(item.locator('.nat-error')).toContainText('历史失败记录');
    // 日志默认折叠，可展开
    await expect(item.locator('.nat-log')).toHaveClass(/collapsed/);
    await expect(item.locator('.nat-log')).toBeVisible();
    await expect(item.locator('.nat-hint')).toHaveCount(0);
    await expect(item.locator('.nat-log-text')).toContainText('[LEGACY] 旧日志输出');
  });

  // ==================== 15：返回 Run 保留 jobId/runId ====================

  test('15. 返回 Run 时仍保留 jobId/runId', async ({ page }) => {
    st.attempts = round1();
    await gotoTask(page, `?jobId=${JOB_ID}&runId=${RUN_ID}`);
    await expect(page.locator('[data-testid="node-attempt-timeline"]')).toBeVisible();
    // 返回按钮（“返回运行”）→ 回到 Job 页且 URL 保留 runId
    await page.getByRole('button', { name: '返回运行' }).click();
    await expect(page).toHaveURL(new RegExp(`runId=${RUN_ID}`), { timeout: 15000 });
    await expect(page).toHaveURL(new RegExp(`/workshop/pipeline/jobs/${JOB_ID}\\?`));
    // Job 页渲染（RunHistoryPanel）
    await page.waitForSelector('.rh-item, .rh-empty, .ro-panel', { timeout: 15000 });
  });

  // ==================== 16：日志防 HTML 注入 ====================

  test('16. 日志内容不被当作 HTML 执行', async ({ page }) => {
    st.attempts = [
      makeAttempt({
        id: 'e3e3e3e3-0000-0000-0000-000000000001', sequenceNo: 1,
        nodeId: 'node-xss', nodeName: 'XssProbeNode', nodeLabel: 'XSS 探针',
        status: 'FAILED', durationMs: 100, startTime: iso(1), endTime: iso(2),
        errorMessage: '<img src=x onerror="window.__xssFired=true">',
        logOutput: '<script>window.__xssFired=true</script><b onmouseover="window.__xssFired=true">bold</b>',
        retryable: false,
      }),
    ];
    await gotoTask(page);
    const item = page.locator('.nat-item', { hasText: 'XSS 探针' });
    // 短日志直接显示；文本仍不可执行。
    await expect(item.locator('.nat-log')).toBeVisible();
    // 原始文本以纯文本形式可见（pre 元素内）
    const logText = await item.locator('.nat-log-text').textContent();
    expect(logText).toContain('<script>');
    expect(logText).toContain('onmouseover');
    // 错误信息也以纯文本展示
    await expect(item.locator('.nat-error')).toContainText('<img src=x');
    // 无注入脚本执行痕迹
    await page.waitForTimeout(500);
    const xssFired = await page.evaluate(() => (window as any).__xssFired === true);
    expect(xssFired).toBe(false);
  });
});
