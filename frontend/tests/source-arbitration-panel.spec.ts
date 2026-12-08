/**
 * PLUGIN-03B.2 六（前端）：来源裁决面板组件级浏览器测试。
 * 全部使用 page.route() 模拟后端 API（webServer = vite preview，无需真实后端）。
 * 覆盖：PENDING jjwxc 且列表 [douban, jjwxc] 时搜索请求携带 source=jjwxc；
 * PENDING 不在列表 → 不请求错误来源、操作禁用；多 PENDING → 禁用；
 * skip/AI 无唯一来源不发 resume；409 后重新拉权威状态；正常 skip 先 skip 后 resume。
 * 运行：npm run build && npx playwright test --config playwright.source-arbitration.config.ts
 */
import { test, expect, type Page, type Route } from '@playwright/test';
import {bookSearchSeed} from '../src/utils/bookSearchSeed';

const BASE = '';
test.beforeEach(async({page})=>{
  await page.route('**/api/**',r=>r.fulfill({status:404,json:{message:'Fixture endpoint not provided'}}))
  await page.routeWebSocket('**/ws',socket=>socket.close())
  await page.route('https://fonts.googleapis.com/**',route=>route.abort());await page.route('https://fonts.gstatic.com/**',route=>route.abort())
})
const TASK_ID = 'aaaaaaaa-1111-1111-1111-111111111111';
const ASSET_ID = 'aaaaaaaa-2222-2222-2222-222222222222';

const TASK_DETAIL = {
  nodeLogs: [],
  asset: { id: ASSET_ID, title: '测试资产', mediaType: 'BOOK' },
  task: {
    id: TASK_ID,
    assetId: ASSET_ID,
    status: 'PENDING_ARBITRATION',
    scrapeStatus: 'MULTI_RESULT',
    filePath: '/books/x.txt',
    lastCompletedNode: null,
    jobTitle: 'IT-Job',
    runId: 'aaaaaaaa-3333-3333-3333-333333333333',
  },
};

const SOURCES = [
  { source: 'douban', label: '豆瓣', searchFields: [{ key: 'title', label: '标题', required: true, placeholder: '' }] },
  { source: 'jjwxc', label: '晋江', searchFields: [{ key: 'title', label: '标题', required: true, placeholder: '' }] },
];

test('书名预填只清完整文件附注，不删真实标题文字或覆盖已有作者',()=>{
  expect(bookSearchSeed('《桃李不言gl》（精校版全本+番外完）作者：一盏夜灯.txt',undefined)).toEqual({title:'《桃李不言gl》',author:'一盏夜灯'})
  expect(bookSearchSeed('《全本人生》[精校版].txt',undefined)).toEqual({title:'《全本人生》',author:''})
  expect(bookSearchSeed('全本人生.txt',undefined)).toEqual({title:'全本人生',author:''})
  expect(bookSearchSeed('《书名》(纪念日)',undefined)).toEqual({title:'《书名》(纪念日)',author:''})
  expect(bookSearchSeed('《书名》作者：旧线索.txt','已有作者')).toEqual({title:'《书名》',author:'已有作者'})
})

test('裁决与普通查找使用相同文件名预填，用户修改后按原值检索',async({page})=>{
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]})
  await page.route('**/api/pipeline/tasks/*/detail',r=>r.fulfill({json:{...TASK_DETAIL,asset:{...TASK_DETAIL.asset,title:'《桃李不言gl》（精校版全本+番外完）作者：一盏夜灯.txt'}}}))
  await page.route('**/api/scrape/sources?**',r=>r.fulfill({json:SOURCES.map(s=>({...s,searchFields:[...s.searchFields,{key:'author',label:'作者',required:false,placeholder:''}]}))}))
  const queries:Record<string,unknown>[]=[]
  await page.route('**/api/scrape/search',r=>{queries.push(r.request().postDataJSON());return r.fulfill({json:[]})})
  await openTask(page)
  await expect.poll(()=>queries.length).toBe(1)
  expect(queries[0]).toMatchObject({title:'《桃李不言gl》',author:'一盏夜灯'})
  await page.getByRole('dialog').getByRole('button',{name:'关闭',exact:true}).click()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await page.getByRole('button',{name:'查找资料',exact:true}).click()
  const dialog=page.getByRole('dialog')
  await expect(dialog.getByRole('textbox',{name:'标题',exact:true})).toHaveValue('《桃李不言gl》')
  await expect(dialog.getByRole('textbox',{name:'作者',exact:true})).toHaveValue('一盏夜灯')
  await dialog.getByRole('textbox',{name:'标题',exact:true}).fill('用户填写（保留）')
  await dialog.getByRole('textbox',{name:'作者',exact:true}).fill('自填作者')
  await dialog.getByRole('button',{name:'搜索',exact:true}).click()
  await expect.poll(()=>queries.length).toBe(2)
  expect(queries[1]).toMatchObject({title:'用户填写（保留）',author:'自填作者'})
})

for(const width of [1440,390])test(`历史50个与本次0个分开，编辑条件不展示旧结果 ${width}`,async({page})=>{
  const calls:string[]=[]
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:'来源 jjwxc 候选 50 个，无法自动匹配（候选书名与已识别书名不匹配）'}],searchCapture:calls})
  await page.setViewportSize({width,height:950});await openTask(page)
  await expect(page.locator('[data-test="source-arbitration-reason"]')).toContainText('自动匹配时的记录（非本次搜索结果）')
  await expect(page.locator('[data-test="source-arbitration-reason"]')).toContainText('50 个')
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveText('本次搜索结果：0 个')
  await expect(page.getByText('本次搜索未找到结果。可修改标题、作者或来源后重试。',{exact:true})).toBeVisible()
  await page.getByRole('textbox',{name:'标题',exact:true}).fill('修正书名')
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveCount(0)
  await expect(page.getByText('请点击搜索，查看当前条件下的候选。',{exact:true})).toBeVisible()
  expect(calls).toEqual(['jjwxc'])
  await page.route('**/api/scrape/search',r=>r.fulfill({json:[{source:'jjwxc',externalId:'book1',assetDraft:{title:'修正书名'}}]}))
  await page.getByRole('dialog').getByRole('button',{name:'搜索',exact:true}).click()
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveText('本次搜索结果：1 个')
  await expect(page.locator('[data-test="arbitration-query"]')).toContainText('修正书名')
  await expect(page.locator('.search-result-card')).toHaveCount(1)
  await page.screenshot({path:`../data/acceptance-20261018/arbitration-state-${width}.png`,animations:'disabled'})
  expect(await page.getByRole('dialog').evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
})

test('检索中不显示0条，错误响应不当空结果，重试恢复',async({page})=>{
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]})
  let release:()=>void=()=>{};const gate=new Promise<void>(resolve=>{release=resolve})
  await page.route('**/api/scrape/search',async r=>{await gate;await r.fulfill({json:{wrongShape:true}})})
  await openTask(page)
  await expect(page.getByRole('dialog').locator('.v-progress-linear[aria-hidden="false"]')).toBeVisible()
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveCount(0)
  await expect(page.getByText('本次搜索未找到结果。可修改标题、作者或来源后重试。',{exact:true})).toHaveCount(0)
  release()
  await expect(page.getByRole('dialog').getByRole('alert')).toContainText('搜索失败')
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveCount(0)
  await page.route('**/api/scrape/search',r=>r.fulfill({json:[]}))
  await page.getByRole('dialog').getByRole('button',{name:'搜索',exact:true}).click()
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveText('本次搜索结果：0 个')
})

test('切换来源清除候选和数量，其他来源结果不能解决当前来源',async({page})=>{
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]})
  const applies:string[]=[]
  await page.route('**/api/scrape/apply',r=>{applies.push(r.request().method());return r.fulfill({json:{}})})
  await page.route('**/api/scrape/search',r=>r.fulfill({json:[{source:r.request().postDataJSON().source,externalId:'book1',assetDraft:{title:'候选'}}]}))
  await openTask(page);await expect(page.locator('.search-result-card')).toHaveCount(1)
  await page.getByRole('combobox',{name:'搜索源',exact:true}).focus()
  await page.keyboard.press('ArrowDown')
  await page.getByRole('option',{name:'豆瓣',exact:true}).click()
  await expect(page.locator('.search-result-card')).toHaveCount(0)
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveCount(0)
  await page.getByRole('dialog').getByRole('button',{name:'搜索',exact:true}).click()
  await expect(page.locator('[data-test="arbitration-query"]')).toContainText('豆瓣')
  await expect(page.locator('.search-result-card').getByRole('button',{name:'选择',exact:true})).toBeDisabled()
  expect(applies).toEqual([])
})

test('裁决状态读取失败不降级成空状态后自动搜索',async({page})=>{
  const searches:string[]=[]
  await mockBackend(page,{arbitrationRows:[],searchCapture:searches})
  await page.route('**/api/scrape/tasks/*/source-arbitrations',r=>r.fulfill({status:503,json:{message:'Unavailable'}}))
  await openTask(page)
  await expect(page.getByText('确认信息读取异常，请刷新重试。',{exact:true})).toBeVisible()
  await expect(page.getByRole('dialog').getByRole('button',{name:'搜索',exact:true})).toBeDisabled()
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveCount(0)
  expect(searches).toEqual([])
})

test('关闭重开后旧搜索响应不能覆盖新候选',async({page})=>{
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]})
  let release:()=>void=()=>{};const gate=new Promise<void>(resolve=>{release=resolve});let requests=0
  await page.route('**/api/scrape/search',async r=>{
    if(++requests===1){await gate;await r.fulfill({json:[{source:'jjwxc',externalId:'old',assetDraft:{title:'旧响应'}}]})}
    else await r.fulfill({json:[{source:'jjwxc',externalId:'new',assetDraft:{title:'新响应'}}]})
  })
  await openTask(page);await expect.poll(()=>requests).toBe(1)
  await page.getByRole('button',{name:'关闭',exact:true}).click()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await page.getByRole('button',{name:'确认文件与封面',exact:true}).click()
  await expect(page.locator('.search-result-card')).toContainText('新响应')
  const response=page.waitForResponse(r=>r.url().endsWith('/scrape/search'));release();await response
  await expect(page.locator('.search-result-card')).not.toContainText('旧响应')
  await expect(page.locator('[data-test="arbitration-result-count"]')).toHaveText('本次搜索结果：1 个')
})

async function mockBackend(page: Page, options: {
  arbitrationRows: Array<{ source: string; status: string; safeSummary: string | null }>;
  searchCapture: string[];
}) {
  await page.route('**/api/pipeline/tasks/*/detail', async (route: Route) => {
    await route.fulfill({ json: TASK_DETAIL });
  });
  await page.route('**/api/pipeline/tasks/*/node-attempts*', async (route: Route) => {
    await route.fulfill({ json: { content: [], totalElements: 0 } });
  });
  await page.route('**/api/pipeline/tasks/*/logs*', async (route: Route) => {
    await route.fulfill({ json: [] });
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/source-arbitrations', async (route: Route) => {
    await route.fulfill({ json: options.arbitrationRows });
  });
  await page.route('**/api/scrape/sources?**', async (route: Route) => {
    await route.fulfill({ json: SOURCES });
  });
  await page.route('**/api/pipeline/jobs/count', async (route: Route) => {
    await route.fulfill({ json: { count: 0 } });
  });
  await page.route('**/api/system/dictionaries', async (route: Route) => {
    await route.fulfill({ json: {} });
  });
  await page.route('**/api/scrape/search', async (route: Route) => {
    const body = route.request().postDataJSON() as { source?: string };
    options.searchCapture.push(body.source ?? '');
    await route.fulfill({ json: [] });
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/candidates', async (route: Route) => {
    await route.fulfill({ json: options.arbitrationRows });
  });
}

async function openTask(page: Page) {
  await page.goto(`${BASE}/workshop/pipeline/tasks/${TASK_ID}`);
  try {
    await expect(page.locator('.v-dialog--active, [role="dialog"]').first()).toBeVisible({ timeout: 10_000 });
  } catch (e) {
    // 诊断：任务页未渲染面板时输出当前可见文本摘要
    const text = await page.locator('body').innerText().catch(() => '<no body>');
    console.log('PANEL NOT OPEN — body head:', text.slice(0, 600));
    throw e;
  }
}

test('partial source details show a warning without losing usable candidates',async({page})=>{
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]})
  await page.route('**/api/scrape/search',route=>route.fulfill({json:[{source:'jjwxc',externalId:'123',assetDraft:{title:'可用候选'},warnings:['评分与评论：元数据来源服务暂时不可用，请稍后重试']}]}))
  await openTask(page)
  await expect(page.locator('.search-result-card')).toContainText('可用候选')
  await expect(page.locator('.search-result-card')).toContainText('评分与评论：元数据来源服务暂时不可用，请稍后重试')
  await expect(page.locator('.search-result-card').getByRole('button',{name:'选择',exact:true})).toBeEnabled()
})

test('source warning never displays credential-like upstream text',async({page})=>{
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]})
  await page.route('**/api/scrape/search',route=>route.fulfill({json:[{source:'jjwxc',externalId:'123',assetDraft:{title:'可用候选'},warnings:['password=fixture-private']}]}))
  await openTask(page)
  await expect(page.locator('.search-result-card')).toContainText('部分详情未取得，当前候选仅包含已获取资料。')
  await expect(page.locator('body')).not.toContainText('fixture-private')
})

for (const [code, message] of [
  ['METADATA_SOURCE_TIMEOUT', '来源请求超时，请稍后重试'],
  ['METADATA_SOURCE_REQUEST_FAILED', '来源请求失败，请稍后重试或检查来源配置'],
  ['METADATA_SOURCE_INVALID_RESPONSE', '来源响应异常，请稍后重试或检查来源状态'],
]) {
  test(`source failure ${code} uses safe local explanation instead of no-results`, async ({ page }) => {
    await mockBackend(page, {
      arbitrationRows: [{ source: 'jjwxc', status: 'PENDING', safeSummary: null }], searchCapture: [],
    });
    await page.route('**/api/scrape/search', route => route.fulfill({
      status: 502, json: { code, message: 'password=fixture-private-value' },
    }));
    await openTask(page);
    const dialog = page.locator('.v-dialog');
    await expect(dialog).toContainText(message);
    await expect(dialog).not.toContainText('未找到结果');
    await expect(dialog).not.toContainText('fixture-private-value');
  });
}

test('待处理面板展示已记录的具体原因并继续使用正确来源', async ({ page }) => {
  const searchCapture: string[] = [];
  await mockBackend(page, {
    arbitrationRows: [{ source: 'jjwxc', status: 'PENDING', safeSummary: '多个候选仍符合现有书名和作者线索' }],
    searchCapture,
  });
  await openTask(page);
  await expect(page.locator('[data-test="source-arbitration-reason"]')).toContainText('多个候选仍符合');
  await expect.poll(() => searchCapture).toContain('jjwxc');
});

test('待处理摘要包含凭据时不回显', async ({ page }) => {
  await mockBackend(page, {
    arbitrationRows: [{ source: 'jjwxc', status: 'PENDING', safeSummary: 'Authorization: Bearer fixture-private-value' }],
    searchCapture: [],
  });
  await openTask(page);
  await expect(page.locator('[data-test="source-arbitration-reason"]')).toHaveCount(0);
  await expect(page.locator('.v-dialog')).not.toContainText('fixture-private-value');
});

test('PENDING jjwxc 且列表 [douban, jjwxc] → 搜索请求携带 source=jjwxc（不是第一项 douban）', async ({ page }) => {
  const searchCapture: string[] = [];
  await mockBackend(page, {
    arbitrationRows: [{ source: 'jjwxc', status: 'PENDING', safeSummary: null }],
    searchCapture,
  });
  await openTask(page);
  // 打开面板后自动搜索必须使用 PENDING source
  await expect.poll(() => searchCapture).toContain('jjwxc');
  // 来源选择器显示 jjwxc
  await expect(page.locator('.v-dialog [role="listbox"], .v-dialog .v-select')).toContainText('晋江');
});

test('PENDING 来源不在可用列表 → 不搜索错误来源，但仍可跳过', async ({ page }) => {
  const searchCapture: string[] = [];
  await mockBackend(page, {
    arbitrationRows: [{ source: 'xinlang', status: 'PENDING', safeSummary: null }],
    searchCapture,
  });
  await openTask(page);
  // 不请求 xinlang 搜索
  await expect.poll(() => searchCapture).not.toContain('xinlang');
  await expect(page.getByText('此来源暂不可用，请刷新或检查插件设置。',{exact:true})).toBeVisible();
  await expect(page.getByRole('button', { name: '跳过此来源', exact: true })).toBeEnabled();
  await expect(page.getByRole('button', { name: '让 AI 处理' })).toHaveCount(0);
});

test('多个 PENDING → SOURCE_INCONSISTENT：只允许刷新，操作禁用', async ({ page }) => {
  const searchCapture: string[] = [];
  await mockBackend(page, {
    arbitrationRows: [
      { source: 'jjwxc', status: 'PENDING', safeSummary: null },
      { source: 'douban', status: 'PENDING', safeSummary: null },
    ],
    searchCapture,
  });
  await openTask(page);
  await expect(page.getByText('确认信息读取异常，请刷新重试。',{exact:true})).toBeVisible();
  await expect(page.getByRole('button', { name: '跳过此来源', exact: true })).toHaveClass(/v-btn--disabled/);
  await expect(page.getByRole('button', { name: '跳过全部来源' })).toHaveClass(/v-btn--disabled/);
  await expect(page.getByRole('button', { name: '让 AI 处理' })).toHaveCount(0);
});

test('无 PENDING（NO_SOURCE_ARBITRATION）→ skip/AI 不发 resume', async ({ page }) => {
  const searchCapture: string[] = [];
  const resumeCalls: string[] = [];
  await mockBackend(page, { arbitrationRows: [], searchCapture });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/resume?**', async (route: Route) => {
    resumeCalls.push(route.request().url());
    await route.fulfill({ json: { success: true } });
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/skip', async (route: Route) => {
    await route.fulfill({ status: 409, json: { error: 'Conflict', message: '当前待裁决来源不唯一或不存在（0 行）' } });
  });
  await openTask(page);
  // 无 PENDING → 操作禁用（fail closed，不会发 resume）
  await expect(page.getByRole('button', { name: '跳过此来源', exact: true })).toHaveClass(/v-btn--disabled/);
  await expect(page.getByRole('button', { name: '让 AI 处理' })).toHaveCount(0);
  expect(resumeCalls).toHaveLength(0);
});

test('正常 skip 成功：只发一次携带 skip 模式的命令，不重复 resume', async ({ page }) => {
  const searchCapture: string[] = [];
  const callOrder: string[] = [];
  await mockBackend(page, {
    arbitrationRows: [{ source: 'jjwxc', status: 'PENDING', safeSummary: null }],
    searchCapture,
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/skip', async (route: Route) => {
    const body = route.request().postDataJSON() as { dispatchMode?: string };
    callOrder.push(`skip:${body.dispatchMode}`);
    await route.fulfill({ json: { success: true, source: 'jjwxc', skipAll: false } });
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/resume?**', async (route: Route) => {
    callOrder.push('resume');
    await route.fulfill({ json: { success: true } });
  });
  await openTask(page);
  await expect(page.getByText('跳过此来源后，按本次配置继续查询；跳过全部来源也会略过互联网补充。',{exact:true})).toBeVisible();
  await page.getByRole('button', { name: '跳过此来源', exact: true }).click();
  // 后端在事务提交后恢复；浏览器不能重复请求 /resume。
  await expect.poll(() => callOrder).toEqual(['skip:skip']);
  await expect(page.getByRole('dialog')).toHaveCount(0);
});

for(const action of ['skip','skip-all','apply'] as const)test(`${action} 响应丢失但裁决已保存：关闭旧弹框，不重复提交`,async({page})=>{
  const rows=[{source:'jjwxc',status:'PENDING',safeSummary:null}];const calls:string[]=[];
  await mockBackend(page,{arbitrationRows:rows,searchCapture:[]});let saved=false;
  await page.route('**/api/pipeline/tasks/*/detail',route=>route.fulfill({json:{...TASK_DETAIL,task:{...TASK_DETAIL.task,status:saved?'RUNNING':'PENDING_ARBITRATION'}}}));
  await page.route('**/api/scrape/search',route=>route.fulfill({json:[{source:'jjwxc',externalId:'123',assetDraft:{title:'候选'}}]}));
  await page.route(action==='apply'?'**/api/scrape/apply':`**/api/scrape/tasks/${TASK_ID}/skip`,route=>{
    calls.push(route.request().url());rows[0]!.status=action==='apply'?'RESOLVED':'SKIPPED';saved=true;
    return route.abort('timedout');
  });
  await openTask(page);
  const button=action==='apply'?page.locator('.search-result-card').getByRole('button',{name:'选择',exact:true})
    :page.getByRole('button',{name:action==='skip'?'跳过此来源':'跳过全部来源',exact:true});
  await button.click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await expect(page.getByText('此确认已处理，已刷新任务状态',{exact:true})).toBeVisible();
  await expect(page.getByText('恢复失败',{exact:true})).toHaveCount(0);expect(calls).toHaveLength(1);
});

for(const readFails of [false,true])test(`响应丢失且尚不能确认保存（读取失败=${readFails}）：保留说明，禁止重复命令`,async({page})=>{
  let submitted=false,writes=0;
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]});
  if(readFails)await page.route(`**/api/scrape/tasks/${TASK_ID}/source-arbitrations`,route=>route.fulfill(submitted?{status:503,json:{}}:{json:[{source:'jjwxc',status:'PENDING',safeSummary:null}]}));
  await page.route(`**/api/scrape/tasks/${TASK_ID}/skip`,route=>{submitted=true;writes++;return route.abort('timedout')});
  await openTask(page);await page.getByRole('button',{name:'跳过此来源',exact:true}).click();
  await expect(page.getByRole('dialog')).toContainText('暂时无法确认提交结果');
  await expect(page.getByRole('button',{name:'跳过此来源',exact:true})).toBeDisabled();
  await expect(page.getByRole('button',{name:'跳过全部来源',exact:true})).toBeDisabled();
  await expect(page.getByRole('button',{name:'关闭',exact:true})).toBeEnabled();expect(writes).toBe(1);
});

test('409时原裁决已处理且出现新裁决，不沿旧弹框再次提交',async({page})=>{
  const old='11111111-1111-1111-1111-111111111111',next='22222222-2222-2222-2222-222222222222';
  let writes=0;
  await mockBackend(page,{arbitrationRows:[],searchCapture:[]});
  await page.route(`**/api/scrape/tasks/${TASK_ID}/source-arbitrations`,route=>route.fulfill({json:writes
    ?[{source:'jjwxc',status:'SKIPPED',decisionId:old},{source:'douban',status:'PENDING',decisionId:next}]
    :[{source:'jjwxc',status:'PENDING',decisionId:old}]}));
  await page.route(`**/api/scrape/tasks/${TASK_ID}/skip`,route=>{writes++;return route.fulfill({status:409,json:{message:'状态已变化'}})});
  await openTask(page);await page.getByRole('button',{name:'跳过此来源',exact:true}).click();
  await expect(page.getByText('此确认已处理，已刷新任务状态',{exact:true})).toBeVisible();expect(writes).toBe(1);
});

test('跳过请求在途时所有裁决按钮禁用，单次响应后关闭',async({page})=>{
  let writes=0,release:()=>void=()=>{};const gate=new Promise<void>(resolve=>release=resolve);
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]});
  await page.route(`**/api/scrape/tasks/${TASK_ID}/skip`,async route=>{writes++;await gate;await route.fulfill({json:{dispatchAccepted:true}})});
  await openTask(page);await page.getByRole('button',{name:'跳过此来源',exact:true}).click();
  try{
    await expect(page.getByRole('button',{name:'跳过此来源',exact:true})).toBeDisabled();
    await expect(page.getByRole('button',{name:'跳过全部来源',exact:true})).toBeDisabled();expect(writes).toBe(1);
  }finally{release()}
  await expect(page.getByRole('dialog')).toHaveCount(0);
});

test('旧AI入口不可见，不派发未接通的AI恢复请求', async ({ page }) => {
  const searchCapture: string[] = [];
  const callOrder: string[] = [];
  await mockBackend(page, {
    arbitrationRows: [{ source: 'jjwxc', status: 'PENDING', safeSummary: null }],
    searchCapture,
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/skip', async (route: Route) => {
    const body = route.request().postDataJSON() as { dispatchMode?: string };
    callOrder.push(`skip:${body.dispatchMode}`);
    await route.fulfill({ json: { success: true, source: 'jjwxc', skipAll: false } });
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/resume?**', async (route: Route) => {
    callOrder.push('resume');
    await route.fulfill({ json: { success: true } });
  });
  await openTask(page);
  await expect(page.getByRole('button', { name: '让 AI 处理' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '尝试 AI 分析' })).toHaveCount(0);
  expect(callOrder).toEqual([]);
});

test('409 后重新读取权威状态（不在前端猜测）', async ({ page }) => {
  const searchCapture: string[] = [];
  let arbitrationReads = 0;
  await mockBackend(page, {
    arbitrationRows: [{ source: 'jjwxc', status: 'PENDING', safeSummary: null }],
    searchCapture,
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/source-arbitrations', async (route: Route) => {
    arbitrationReads++;
    await route.fulfill({ json: [{ source: 'jjwxc', status: 'PENDING', safeSummary: null }] });
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/skip', async (route: Route) => {
    await route.fulfill({ status: 409, json: { error: 'Conflict', message: '状态已变化' } });
  });
  await page.route('**/api/scrape/tasks/' + TASK_ID + '/resume?**', async (route: Route) => {
    await route.fulfill({ json: { success: true } });
  });
  await openTask(page);
  const readsBefore = arbitrationReads;
  await page.getByRole('button', { name: '跳过此来源', exact: true }).click();
  // 409 → 组件必须重新拉取后端权威状态（reads 增加）
  await expect.poll(() => arbitrationReads).toBeGreaterThan(readsBefore);
});

test('已跳过但恢复派发失败：可显式继续，不重复搜索或跳过',async({page})=>{
  const searches:string[]=[];await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'SKIPPED',safeSummary:null}],searchCapture:searches});
  let resumed=0;await page.route(`**/api/scrape/tasks/${TASK_ID}/resume?**`,r=>{resumed++;return r.fulfill({json:{dispatchAccepted:true}})});
  await openTask(page);await expect(page.getByText('裁决已保存，但任务尚未继续。可以重试继续，无需重新搜索或重复采用。')).toBeVisible();
  await page.getByRole('button',{name:'继续任务',exact:true}).click();expect(resumed).toBe(1);expect(searches).toEqual([]);
});
test('来源搜索失败不阻止跳过已确认的当前来源',async({page})=>{
  await mockBackend(page,{arbitrationRows:[{source:'jjwxc',status:'PENDING',safeSummary:null}],searchCapture:[]});
  await page.route('**/api/scrape/search',r=>r.fulfill({status:504,json:{message:'来源请求超时'}}));
  await openTask(page);await expect(page.getByRole('button',{name:'跳过此来源',exact:true})).toBeEnabled();
});
