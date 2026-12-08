import { test, expect, type Page } from '@playwright/test'

// 2026-11-17：独立 /workshop/organize 页面已在 457db886 重定向到 /workshop/files（同提交后本文件未再适配），
// 且 organizer-input/organizer-summary/organizer-output 等测试锚点已从源码移除，本文件 36 项在干净 HEAD 即全红。
// 现行整理弹窗行为由 organizer-consolidation／organizer-directory-preview／organizer-library-target／
// organizer-fragment-withdrawal 四套规格承接；整文件跳过，不把跳过计作通过，待旧页面退役工作包统一处理。
test.skip(true, '独立整理页已退役重定向，行为由文件管理内整理弹窗四套新规格承接')

async function openCustomConfiguration(page:Page){
 await page.getByRole('radio',{name:'自定义本次',exact:true}).check()
}

for(const width of [1440,390])test(`整理配置默认全部继承，旧偏好与隐藏覆盖不混入提交 ${width}`,async({page})=>{
 const state=await mock(page)
 await page.setViewportSize({width,height:1000})
 await page.addInitScript(()=>{
  localStorage.setItem('theme','dark')
  localStorage.setItem('umcms.organizer.preferences.v1',JSON.stringify({input:{storage_node_id:'local',path:'/books'},paths:{input:{}},ai:false,jjwxc:true,douban:false,sources:{'metadata.jjwxc':true,'metadata.douban':false},policyMode:'custom',retries:9,exhausted:'stop'}))
  localStorage.setItem('umcms.organizer.config.JjwxcScraperNode',JSON.stringify({mode:'custom',values:{sourcePriority:777}}))
 })
 await page.route('**/api/products/novel-organizer/default-policy',r=>r.fulfill({json:{retries:2,exhausted:'continue',capabilities:{'metadata.jjwxc':false,'metadata.douban':true},sourcePriorities:{'metadata.jjwxc':7},internetSupplement:{enabled:false,requiredFields:['summary']}}}))
 await page.goto('/workshop/organize')
 await expect(page.locator('.advanced-options')).toBeVisible()
 await expect(page.getByRole('radio',{name:'全部继承',exact:true})).toBeChecked()
 await expect(page.locator('.custom-configuration')).toHaveCount(0)
 await expect(page.getByRole('spinbutton',{name:'失败后的重试次数',exact:true})).toHaveCount(0)
 await expect(page.getByTestId('organizer-summary')).toContainText('重试 2 次')
 await page.screenshot({path:`/tmp/cms-organizer-inherit-${width}.png`,fullPage:true,animations:'disabled'})
 await page.getByRole('radio',{name:'自定义本次',exact:true}).check()
 await expect(page.getByRole('checkbox',{name:'晋江文学城',exact:true})).not.toBeChecked()
 await expect(page.getByRole('checkbox',{name:'豆瓣图书',exact:true})).toBeChecked()
 await expect(page.getByRole('spinbutton',{name:'失败后的重试次数',exact:true})).toHaveValue('2')
 await page.getByRole('checkbox',{name:'晋江文学城',exact:true}).check()
 await page.locator('[data-source-id="metadata.jjwxc"]').getByRole('button',{name:'配置',exact:true}).click()
 await expect(page.getByRole('spinbutton',{name:'来源优先级',exact:true})).toHaveValue('7')
 await page.getByRole('radio',{name:'本次调整',exact:true}).check()
 await page.getByRole('spinbutton',{name:'来源优先级',exact:true}).fill('12')
 await page.getByRole('button',{name:'关闭配置',exact:true}).click()
 await page.getByRole('spinbutton',{name:'失败后的重试次数',exact:true}).fill('-1')
 await expect(page.getByRole('button',{name:'开始整理',exact:true})).toBeDisabled()
 await page.screenshot({path:`/tmp/cms-organizer-custom-${width}.png`,fullPage:true,animations:'disabled'})
 await page.getByRole('radio',{name:'全部继承',exact:true}).check()
 await expect(page.getByRole('button',{name:'开始整理',exact:true})).toBeEnabled()
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
 await page.getByRole('button',{name:'开始整理',exact:true}).click()
 await expect.poll(()=>state.payloads.length).toBe(1)
 expect(state.payloads[0]).toEqual({input:{storageNodeId:'local',path:'/books'},capabilityOverrides:{},options:{policyMode:'inherit'}})
 expect(state.writes).toEqual(['/api/products/novel-organizer/start'])
 expect(state.outside).toEqual([])
})

for(const width of [1440,390])test(`整理自定义区来源、搜索与内容补充统一卡片 ${width}`,async({page})=>{
 const state=await mock(page,{coverPlugin:true})
 await page.setViewportSize({width,height:1100})
 await page.route('**/api/internet-metadata/settings',r=>r.fulfill({json:{configuration:{revision:0,modelId:null,modelSelection:null,mode:'SEQUENTIAL',providers:[]},providers:[{id:'search-one',name:'搜索服务一',available:true,configured:true,keyConfigured:true},{id:'search-two',name:'搜索服务二',available:true,configured:true,keyConfigured:true}]}}))
 await page.goto('/workshop/organize');await openCustomConfiguration(page)
 const metadata=page.locator('[data-source-id="metadata.jjwxc"]'),search=page.locator('[data-source-id="search-one"]'),cover=page.locator('[data-source-id="extension.text-cover.generate"]')
 for(const property of ['background-color','border-radius','padding']) {
   const value=await metadata.evaluate((el,key)=>getComputedStyle(el).getPropertyValue(key),property)
   expect(await search.evaluate((el,key)=>getComputedStyle(el).getPropertyValue(key),property)).toBe(value)
   expect(await cover.evaluate((el,key)=>getComputedStyle(el).getPropertyValue(key),property)).toBe(value)
 }
 const metadataBox=await metadata.boundingBox(),searchBox=await search.boundingBox()
 expect(Math.abs(metadataBox!.width-searchBox!.width)).toBeLessThan(2)
 await expect(cover.getByRole('button',{name:'配置',exact:true})).toBeVisible()
 await expect(cover.getByRole('checkbox')).toHaveCount(1)
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
 await page.screenshot({path:`/tmp/cms-organizer-unified-custom-${width}.png`,fullPage:true,animations:'disabled'})
 expect(state.writes).toEqual([])
})

for(const custom of [false,true])test(`单次整理就地修改第三方全局配置，${custom?'保留本次覆盖':'刷新继承值'}且保留明确文件选择`,async({page})=>{
  const st=await mock(page,{extraSource:true}),writes:any[]=[]
  let limit=5
  const selection='a1234567-1234-1234-1234-123456789abc'
  await page.addInitScript(key=>sessionStorage.setItem('file-selection:'+key,JSON.stringify({nodeId:'local',directory:'/books',paths:['/books/selected.txt'],returnTo:'/workshop/files?node=local&path=/books'})),selection)
  await page.route('**/api/plugins/extra-plugin/nodes/AdditionalBookSource/configuration',route=>{
    if(route.request().method()==='PUT'){writes.push(route.request().postDataJSON());limit=route.request().postDataJSON().values.limit}
    return route.fulfill({json:{fields:[{key:'limit',label:'最大候选数',type:'number',options:[]}],values:{limit},overriddenFields:['limit'],cookie:{supported:false,configured:false,error:false}}})
  })
  await page.goto(`/workshop/organize?selection=${selection}`)
  await openCustomConfiguration(page)
  await page.getByRole('checkbox',{name:'新增来源',exact:true}).check()
  await page.locator('[data-source-id="metadata.extra-plugin.fixture"]').getByRole('button',{name:'配置',exact:true}).click()
  const local=page.getByRole('dialog').filter({has:page.getByText('本次整理设置',{exact:true})})
  await expect(local.getByRole('spinbutton',{name:'最大候选数',exact:true})).toHaveValue('5')
  if(custom){await local.getByRole('radio',{name:'本次调整',exact:true}).check();await local.getByRole('spinbutton',{name:'最大候选数',exact:true}).fill('7')}
  await local.getByRole('button',{name:'全局设置',exact:true}).click()
  const global=page.getByRole('dialog').filter({has:page.getByText('新增来源 · 配置',{exact:true})})
  await expect(page).toHaveURL(new RegExp(`/workshop/organize\\?selection=${selection}$`))
  await global.getByRole('spinbutton',{name:'最大候选数',exact:true}).fill('9')
  await global.getByRole('button',{name:'保存默认配置',exact:true}).click()
  await expect.poll(()=>writes.length).toBe(1)
  await global.getByRole('button',{name:'关闭配置',exact:true}).click()
  await expect(local.getByRole('spinbutton',{name:'最大候选数',exact:true})).toHaveValue(custom?'7':'9')
  await local.getByRole('button',{name:'关闭配置',exact:true}).click()
  await expect(page.locator('.file-selection-summary')).toContainText('selected.txt')
  await expect(page.getByRole('checkbox',{name:'新增来源',exact:true})).toBeChecked()
  await page.getByRole('button',{name:'开始整理',exact:true}).click()
  await expect.poll(()=>st.payloads.length).toBe(1)
  expect(st.payloads[0].selectedPaths).toEqual(['/books/selected.txt'])
  expect(st.payloads[0].capabilityOverrides).toEqual(custom?{'metadata.extra-plugin.fixture':{limit:7}}:{})
})

test('单次整理封面插件复用声明的编辑器，关闭后刷新继承样式不跳页',async({page})=>{
  await mock(page,{coverPlugin:true})
  let layout='CLASSIC'
  const writes:string[]=[]
  await page.route('**/api/plugins/text-cover/nodes/TextCoverNode/configuration',r=>r.fulfill({json:{fields:[{key:'coverLayout',label:'封面排版',type:'select',options:['CLASSIC','TOP_CENTER']}],values:{coverLayout:layout}}}))
  await page.route('**/api/plugins/text-cover/configuration',r=>{
    if(r.request().method()==='PUT'){writes.push(r.request().url());layout=r.request().postDataJSON().common.layout}
    return r.fulfill({json:{common:{layout,palette:'INK',backgroundId:null},epubOverride:null}})
  })
  await page.route('**/api/plugins/text-cover/cover-preview',r=>r.fulfill({contentType:'image/png',body:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jvXkAAAAASUVORK5CYII=','base64')}))
  await page.goto('/workshop/organize');await fillLocations(page)
  await openCustomConfiguration(page)
  await page.locator('[data-source-id="extension.text-cover.generate"]').getByRole('button',{name:'配置',exact:true}).click()
  const local=page.getByRole('dialog').filter({has:page.getByText('本次整理设置',{exact:true})})
  await local.getByRole('button',{name:'全局设置',exact:true}).click()
  const global=page.getByRole('dialog').filter({has:page.getByText('文字封面 · 配置',{exact:true})})
  await expect(global.getByRole('combobox',{name:'背景',exact:true})).toBeVisible()
  await page.screenshot({path:'/tmp/cms-plugin-config-other-cover.png',animations:'disabled'})
  await expect(global.getByRole('radio',{name:'上置居中',exact:true})).toBeEnabled()
  await global.getByRole('radio',{name:'上置居中',exact:true}).check()
  await global.getByRole('button',{name:'保存默认配置',exact:true}).click();await expect.poll(()=>writes.length).toBe(1)
  await global.getByRole('button',{name:'关闭配置',exact:true}).click()
  await expect(local.getByRole('combobox',{name:'封面排版',exact:true})).toHaveValue('上置居中')
  await local.getByRole('button',{name:'关闭配置',exact:true}).click()
  await expect(page).toHaveURL(/\/workshop\/organize$/)
  await expect(page.getByTestId('organizer-input').getByRole('textbox',{name:'目录',exact:true})).toHaveValue('/books')
})

test('单次整理继承互联网补充默认值，可单独关闭且不改全局配置',async({page})=>{
  const state=await mock(page)
  await page.route('**/api/products/novel-organizer/default-policy',r=>r.fulfill({json:{retries:3,exhausted:'continue',internetSupplement:{enabled:true,requiredFields:['summary']}}}))
  await page.goto('/workshop/organize');await fillLocations(page);await openCustomConfiguration(page)
  const toggle=page.getByLabel('启用互联网资料补充',{exact:true})
  await expect(toggle).toBeChecked();await toggle.uncheck();await page.getByRole('button',{name:'开始整理',exact:true}).click()
  await expect.poll(()=>state.payloads.length).toBe(1)
  expect(state.payloads[0].options).toMatchObject({internetSupplement:false,internetSupplementFields:['summary']})
  expect(state.writes).toEqual(['/api/products/novel-organizer/start'])
})

test('自动整理入口沿用当前输入目录，不在单次页面重复配置',async({page})=>{
 const state=await mock(page);await page.goto('/workshop/organize');await fillLocations(page)
 const link=page.getByRole('link',{name:'配置自动整理',exact:true});await expect(link).toHaveAttribute('href',/\/workshop\/automatic\?node=.+&path=/)
 expect(state.writes).toEqual([])
})

// The preview-only assertions are replaced by the submitted-flow contract. No business API is real here.
async function mock(page: Page, flags: { coverPlugin?:boolean;noStorage?: boolean; storageFailure?: boolean; browseFailure?: boolean; configFailure?: boolean; sourceConfigFailure?: boolean; submitFailure?: boolean; extraSource?:boolean; customBackground?:boolean } = {}) {
  const writes: string[] = [], outside: string[] = [], payloads: Record<string, unknown>[] = []
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
  await page.routeWebSocket('**/ws', s => s.close())
  await page.route('**/api/**', route => {
    const request = route.request(), path = new URL(request.url()).pathname
    if(!path.startsWith('/api/')) return route.continue()
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
    if (request.method() !== 'GET') writes.push(path)
    if (/\/scrape\/(?:search|apply)|openai|ollama/.test(path)) outside.push(path)
    if (path.endsWith('/novel-organizer/start')) {
      payloads.push(request.postDataJSON() as Record<string, unknown>)
      return flags.submitFailure ? json({ message: '输入目录无法读取，请检查目录和存储连接' }, 400)
        : json({ jobId: 'job-fixture', runId: 'run-fixture', status: 'QUEUED', warnings: [] })
    }
    if (path.endsWith('/default-policy')) return json({ retries: 3, exhausted: 'continue',extensionOrder:['analysis.ai'],capabilities:{'extension.text-cover.generate':!!flags.coverPlugin},sourcePriorities:{'metadata.jjwxc':7,'metadata.douban':7} })
    if(path==='/api/plugins/text-cover/nodes/TextCoverNode/configuration')return json({fields:[{key:'coverLayout',label:'封面排版',type:'select',options:['CLASSIC','TOP_CENTER']},{key:'coverPalette',label:'封面配色',type:'select',options:['INK','SAND']},{key:'coverBackgroundId',label:'背景',type:'text',options:[]}],values:{coverLayout:'CLASSIC',coverPalette:'INK',coverBackgroundId:flags.customBackground?'43cdb012-fb23-43aa-85c1-e89b2188be00':''}})
    if(path.endsWith('/cover-configuration')) return json({fields:[{key:'layout',label:'封面排版',type:'select',options:['CLASSIC','TOP_CENTER']},{key:'palette',label:'封面配色',type:'select',options:['INK','SAND']},{key:'backgroundId',label:'背景',type:'background',options:[]}],values:{layout:'CLASSIC',palette:'INK',backgroundId:flags.customBackground?'43cdb012-fb23-43aa-85c1-e89b2188be00':''}})
    if(path==='/api/cover-backgrounds') return json(flags.customBackground?[{id:'43cdb012-fb23-43aa-85c1-e89b2188be00',name:'全局背景.png',bytes:100,width:600,height:840},{id:'8259728d-a39a-40be-9238-7ac2573357ef',name:'本次背景.png',bytes:100,width:600,height:840}]:[])
    if(path.endsWith('/configuration')) return json({fields:[{key:'sourcePriority',label:'来源优先级',type:'number',options:[]}],values:{sourcePriority:2},overriddenFields:[],cookie:{supported:true,configured:false,error:false}})
    if (path === '/api/storage-nodes') return flags.storageFailure ? json({}, 503) : json(flags.noStorage ? [] : [
      { id: 'local', name: '测试本地', providerType: 'LOCAL', isReadonly: false, isMaintaining: false },
      { id: 'readonly', name: '只读来源', providerType: 'WEBDAV', isReadonly: true, isMaintaining: false },
      { id: 'maintenance', name: '维护来源', providerType: 'S3', isReadonly: false, isMaintaining: true },
    ])
    if (path.endsWith('/browse')) return flags.browseFailure ? json({}, 503) : json([{ name: '待整理', path: '/books', is_dir: true }])
    if (path.endsWith('/novel-organizer/capabilities')) return flags.configFailure ? json({}, 503) : json([
      ...(flags.coverPlugin?[{id:'extension.text-cover.generate',name:'文字封面',group:'enrichment',pluginId:'text-cover',nodeType:'TextCoverNode',enabledByDefault:false,installed:true,configured:true,state:'READY_UNCHECKED',configurationEditor:'cover-style',description:'缺少封面时生成'}]:[]),
      { id:'analysis.ai',name:'AI 内容分析',group:'enrichment',description:'按需分析正文',pluginId:'book-content-analysis',nodeType:'BookContentAnalysisNode',enabledByDefault:false, installed:true, configured:false, state:'NOT_CONFIGURED', reason:'未选择 AI 模型，请检查设置' },
      { id:'metadata.jjwxc', name:'晋江文学城',pluginId:'jjwxc-scraper',nodeType:'JjwxcScraperNode',enabledByDefault:true, installed:true, configured:!flags.sourceConfigFailure,
        state:flags.sourceConfigFailure ? 'CONFIGURATION_ERROR' : 'READY_UNCHECKED',
        reason:flags.sourceConfigFailure ? '配置不可读取，请检查插件配置及主密钥' : '尚未检查来源可用性' },
      { id:'metadata.douban',name:'豆瓣图书',pluginId:'douban-scraper',nodeType:'DoubanScraperNode',enabledByDefault:true, installed:false, configured:false, state:'NOT_INSTALLED', reason:'插件未安装' },
      ...(flags.extraSource?[{id:'metadata.extra-plugin.fixture',name:'新增来源',pluginId:'extra-plugin',nodeType:'AdditionalBookSource',enabledByDefault:false,installed:true,configured:true,state:'READY_UNCHECKED',reason:'尚未检查来源可用性'}]:[]),
    ])
    if (path.endsWith('/nodes/registry')) return json([{ nodes: [{ name: 'JjwxcScraperNode' }] }])
    if (path.endsWith('/jobs/count')) return json({ total: 0 })
    if (path.endsWith('/dictionaries')) return json({})
    if (path.endsWith('/jobs/job-fixture')) return json({ id: 'job-fixture', name: '小说整理', status: 'RUNNING', jobConfigs: {}, sourceFileAction: 'COPY' })
    if (path.endsWith('/runs')) return json({ content: [], totalElements: 0 })
    if (path.endsWith('/runs/run-fixture')) return json({ id: 'run-fixture', jobId: 'job-fixture', status: 'QUEUED', taskCount: 0 })
    if (path.endsWith('/tasks')) return json({ content: [], totalElements: 0 })
    return json([])
  })
  return { writes, outside, payloads }
}

test('新增来源默认关闭，刷新不带上次自定义，可提交真实能力标识且不修改全局',async({page})=>{
  const st=await mock(page,{extraSource:true});await page.goto('/workshop/organize');await fillLocations(page)
  await openCustomConfiguration(page)
  const added=page.getByRole('checkbox',{name:'新增来源',exact:true})
  await expect(added).not.toBeChecked();await added.check();await page.reload()
  await openCustomConfiguration(page);await expect(added).not.toBeChecked();await added.check()
  await expect(page.getByRole('checkbox',{name:'晋江文学城',exact:true})).toBeChecked()
  await page.getByRole('button',{name:'开始整理',exact:true}).click()
  await expect.poll(()=>st.payloads.length).toBe(1)
  expect(st.payloads[0]?.options).toMatchObject({'metadata.extra-plugin.fixture':true,'metadata.jjwxc':true})
  expect(st.writes).toEqual(['/api/products/novel-organizer/start'])
})
for(const width of [1440,390])test(`目录输入框点击展开且可粘贴定位、无效草稿保留浏览 ${width}`,async({page})=>{
  const state=await mock(page)
  const paths:string[]=[]
  await page.route('**/api/storage-nodes/*/browse?*',route=>{
    const path=new URL(route.request().url()).searchParams.get('path')||'/'
    paths.push(path)
    if(path==='/missing')return route.fulfill({status:404,json:{message:'目录不存在'}})
    return route.fulfill({json:[{name:path==='/'?'books':'子目录',path:path==='/'?'/books':path+'/child',is_dir:true}]})
  })
  await page.setViewportSize({width,height:1000})
  await page.goto('/workshop/organize')
  const field=page.getByTestId('organizer-input').getByRole('textbox',{name:'目录',exact:true})
  await field.click()
  const browser=page.locator('.browser-panel:visible')
  await expect(browser).toBeVisible()
  await expect(browser.locator('.browser-current-path')).toContainText(':/')
  await field.fill('/books/valid')
  await expect(browser.locator('.browser-current-path')).toContainText(':/books/valid')
  await expect(field).toHaveValue('/books/valid')
  await field.click() // clicking to position the caret must not close the browser
  await expect(browser).toBeVisible()
  await field.fill('/missing')
  await expect(browser.getByRole('status')).toContainText('暂时无法访问')
  await expect(field).toHaveValue('/missing')
  await expect(browser.locator('.browser-current-path')).toContainText(':/books/valid')
  await browser.locator('.choose-directory').click()
  await expect(field).toHaveValue('/books/valid')
  await expect(page.locator('.browser-panel:visible')).toHaveCount(0)
  expect(paths).toContain('/missing');expect(state.writes).toEqual([])
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
})

test('目录粘贴定位只接受最新响应，关闭后不再跳转',async({page})=>{
  await mock(page)
  let release:()=>void=()=>{},started=false
  const gate=new Promise<void>(resolve=>{release=resolve})
  await page.route('**/api/storage-nodes/*/browse?*',async route=>{
    const path=new URL(route.request().url()).searchParams.get('path')||'/'
    if(path==='/slow'){started=true;await gate}
    await route.fulfill({json:[{name:'子目录',path:path+'/child',is_dir:true}]})
  })
  await page.goto('/workshop/organize')
  const field=page.getByTestId('organizer-input').getByRole('textbox',{name:'目录',exact:true})
  await field.click();await expect(page.locator('.browser-panel:visible')).toBeVisible()
  await expect(page.locator('.browser-current-path:visible')).toContainText(':/')
  await field.fill('/slow');await expect.poll(()=>started).toBe(true)
  await field.fill('/newest')
  await expect(page.locator('.browser-current-path:visible')).toContainText(':/newest')
  release()
  await expect(field).toHaveValue('/newest')
  await field.press('Escape');await expect(page.locator('.browser-panel:visible')).toHaveCount(0)
  await field.click();await expect(page.locator('.browser-current-path:visible')).toContainText(':/newest')
})

test('目录首次加载期间即可粘贴路径，迟到根目录不会覆盖定位结果',async({page})=>{
  await mock(page)
  let release:()=>void=()=>{},rootStarted=false
  const gate=new Promise<void>(resolve=>{release=resolve})
  await page.route('**/api/storage-nodes/*/browse?*',async route=>{
    const path=new URL(route.request().url()).searchParams.get('path')||'/'
    if(path==='/'){rootStarted=true;await gate}
    await route.fulfill({json:[{name:path==='/'?'根目录项':'已定位项',path:path+'/child',is_dir:true}]})
  })
  await page.goto('/workshop/organize')
  const field=page.getByTestId('organizer-input').getByRole('textbox',{name:'目录',exact:true})
  await field.click();await expect.poll(()=>rootStarted).toBe(true)
  await field.fill('/paste-while-loading')
  // Hold the original request beyond the typing debounce, then finish it.
  await page.waitForTimeout(450);release()
  await expect(page.locator('.browser-current-path:visible')).toContainText(':/paste-while-loading')
  await expect(page.locator('.browser-panel:visible')).toContainText('已定位项')
  await expect(page.locator('.browser-panel:visible')).not.toContainText('根目录项')
  await expect(field).toHaveValue('/paste-while-loading')
})

async function chooseNode(page: Page, role: 'input', name = '测试本地') {
  await expect(page.locator('.browser-panel:visible')).toHaveCount(0)
  await page.getByTestId(`organizer-${role}`).locator('.folder-trigger').click()
  await page.locator('.browser-panel:visible .v-select .v-field').click()
  await page.getByRole('option', { name, exact: true }).click()
  await page.getByRole('heading', { name: '小说整理', exact: true }).click()
  await expect(page.locator('.browser-panel:visible')).toHaveCount(0)
}
async function fillLocations(page: Page) {
  for (const role of ['input'] as const) {
    await chooseNode(page, role)
    await page.getByTestId(`organizer-${role}`).getByRole('textbox', { name: '目录', exact: true }).fill('/books')
    await page.getByTestId(`organizer-${role}`).getByRole('textbox', { name: '目录', exact: true }).press('Escape')
  }
}

test('能力单独配置仅覆盖修改参数，重开保留本次草稿，新页面恢复全局',async({page})=>{
  const st=await mock(page);await page.goto('/workshop/organize',{waitUntil:'domcontentloaded'});await fillLocations(page)
  await openCustomConfiguration(page)
  await page.locator('[data-source-id="metadata.jjwxc"]').getByRole('button',{name:'配置',exact:true}).click()
  await expect(page.getByRole('spinbutton',{name:'来源优先级',exact:true})).toHaveValue('7')
  await expect(page.getByRole('spinbutton',{name:'来源优先级',exact:true})).toBeDisabled()
  await page.getByRole('radio',{name:'本次调整',exact:true}).first().check()
  await page.getByRole('spinbutton',{name:'来源优先级',exact:true}).fill('1001')
  await expect(page.getByText('参数不合法，请修正数字、选项或恢复继承后再开始整理。',{exact:true})).toBeVisible()
  await expect(page.getByRole('button',{name:'开始整理',exact:true})).toBeDisabled()
  await page.getByRole('spinbutton',{name:'来源优先级',exact:true}).fill('12')
  await page.getByRole('button',{name:'关闭配置',exact:true}).click()
  await page.locator('[data-source-id="metadata.jjwxc"]').getByRole('button',{name:'配置',exact:true}).click()
  await expect(page.getByRole('spinbutton',{name:'来源优先级',exact:true})).toHaveValue('12')
  await page.getByRole('button',{name:'关闭配置',exact:true}).click()
  await page.getByRole('button',{name:'开始整理',exact:true}).click()
  await expect.poll(()=>st.payloads.length).toBe(1)
  expect(st.payloads[0]?.capabilityOverrides).toMatchObject({'metadata.jjwxc':{sourcePriority:12}})
  expect(st.writes.filter(path=>path.includes('/configuration'))).toEqual([])
  await page.goto('/workshop/organize',{waitUntil:'domcontentloaded'})
  await openCustomConfiguration(page)
  await page.locator('[data-source-id="metadata.jjwxc"]').getByRole('button',{name:'配置',exact:true}).click()
  await page.getByRole('radio',{name:'使用全局设置',exact:true}).first().check()
  await expect(page.getByRole('spinbutton',{name:'来源优先级',exact:true})).toHaveValue('7')
  await expect(page.getByRole('spinbutton',{name:'来源优先级',exact:true})).toBeDisabled()
  await page.getByRole('button',{name:'关闭配置',exact:true}).click()
  await page.getByRole('button',{name:'开始整理',exact:true}).click()
  await expect.poll(()=>st.payloads.length).toBe(2)
  expect(st.payloads[1]?.capabilityOverrides).not.toHaveProperty('metadata.jjwxc')
})

test('整理背景继承和本次覆盖保留当前草稿，提交不修改全局',async({page})=>{
  const st=await mock(page,{coverPlugin:true,customBackground:true});await page.goto('/workshop/organize');await fillLocations(page)
  await openCustomConfiguration(page)
  await page.locator('[data-source-id="extension.text-cover.generate"]').getByRole('button',{name:'配置',exact:true}).click()
  await expect(page.getByRole('combobox',{name:'背景',exact:true})).toHaveValue('全局背景.png')
  await expect(page.getByRole('combobox',{name:'背景',exact:true})).toBeDisabled()
  await page.getByRole('radio',{name:'本次调整',exact:true}).check()
  await page.getByRole('combobox',{name:'背景',exact:true}).locator('..').click()
  await page.getByRole('option',{name:'本次背景.png',exact:true}).click()
  await page.getByRole('button',{name:'关闭配置',exact:true}).click()
  await page.locator('[data-source-id="extension.text-cover.generate"]').getByRole('button',{name:'配置',exact:true}).click()
  await expect(page.getByRole('combobox',{name:'背景',exact:true})).toHaveValue('本次背景.png')
  await page.getByRole('button',{name:'关闭配置',exact:true}).click()
  await page.getByRole('button',{name:'开始整理',exact:true}).click()
  await expect.poll(()=>st.payloads.length).toBe(1)
  expect(st.payloads[0]?.capabilityOverrides).toEqual({'extension.text-cover.generate':{coverBackgroundId:'8259728d-a39a-40be-9238-7ac2573357ef'}})
  expect(st.writes.filter(path=>path.includes('/configuration'))).toEqual([])
  expect(st.payloads[0]?.options).not.toHaveProperty('output.epub')
})

test('整理封面单独配置只提交改变的排版，不附带转换或改全局',async({page})=>{
  const st=await mock(page,{coverPlugin:true});await page.goto('/workshop/organize',{waitUntil:'domcontentloaded'});await fillLocations(page)
  await openCustomConfiguration(page)
  await page.locator('[data-source-id="extension.text-cover.generate"]').getByRole('button',{name:'配置',exact:true}).click()
  await page.getByRole('radio',{name:'本次调整',exact:true}).check()
  await page.getByRole('combobox',{name:'封面排版',exact:true}).press('ArrowDown')
  await page.getByRole('option',{name:'上置居中',exact:true}).click()
  await page.getByRole('button',{name:'关闭配置',exact:true}).click()
  await page.getByRole('button',{name:'开始整理',exact:true}).click()
  await expect.poll(()=>st.payloads.length).toBe(1)
  expect(st.payloads[0]?.capabilityOverrides).toEqual({'extension.text-cover.generate':{coverLayout:'TOP_CENTER'}})
  expect(st.payloads[0]?.options).not.toHaveProperty('output.epub')
  expect(st.writes.filter(path=>path.includes('/configuration'))).toEqual([])
})

test('默认进入整理，默认能力开启但不虚报可用；无位置不能启动', async ({ page }) => {
  const st = await mock(page); await page.goto('/workshop')
  await expect(page).toHaveURL(/\/workshop\/organize$/)
  await expect(page.getByRole('button', { name: '开始整理', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: '查看整理方案', exact: true })).toHaveCount(0)
  await expect(page.locator('.advanced-options')).not.toHaveAttribute('open', '')
  await openCustomConfiguration(page)
  for (const name of ['晋江文学城', '豆瓣图书']) await expect(page.getByRole('checkbox', { name, exact: true })).toBeChecked()
  await expect(page.getByRole('checkbox',{name:'AI 内容分析',exact:true})).not.toBeChecked()
  await expect(page.getByRole('checkbox',{name:'AI 内容分析',exact:true})).toBeEnabled()
  await expect(page.locator('.advanced-options')).toContainText('可选用')
  await expect(page.locator('.advanced-options')).not.toContainText('连接正常')
  expect(st.writes).toEqual([]); expect(st.outside).toEqual([])
})

test('来源配置异常显示具体原因，不偷偷关闭用户开关或发起外网检查', async ({ page }) => {
  const st = await mock(page, { sourceConfigFailure: true }); await page.goto('/workshop/organize')
  await openCustomConfiguration(page)
  await expect(page.locator('.advanced-options')).toContainText('配置不可读取，请检查插件配置及主密钥')
  await expect(page.getByRole('checkbox', { name: '晋江文学城', exact: true })).toBeChecked()
  expect(st.outside).toEqual([]); expect(st.writes).toEqual([])
})

test('开始整理一次提交完整选择并直达既有运行记录；不再重复预览', async ({ page }) => {
  const st = await mock(page); await page.goto('/workshop/organize'); await fillLocations(page)
  await openCustomConfiguration(page)
  await page.getByRole('checkbox', { name: '豆瓣图书', exact: true }).uncheck()
  await page.getByRole('radio', { name: '自定义本次' }).check()
  await page.getByRole('spinbutton', { name: '失败后的重试次数' }).fill('5')
  await page.getByRole('button', { name: '开始整理', exact: true }).click()
  await expect(page).toHaveURL(/jobs\/job-fixture\?runId=run-fixture/)
  expect(st.payloads).toHaveLength(1)
  expect(st.payloads[0]).toEqual({ input: { storageNodeId: 'local', path: '/books' },
    capabilityOverrides:{},
    options: { 'analysis.ai': false, 'metadata.jjwxc': true, 'metadata.douban': false,extensionOrder:['analysis.ai'], policyMode: 'custom', retries: 5, exhausted: 'continue' } })
  await page.goBack(); await expect(page.getByTestId('organizer-input').getByRole('textbox', { name: '目录', exact: true })).toHaveValue('/books')
  expect(st.outside).toEqual([])
})

test('启动失败不伪装成功，保留目录和选项供修改', async ({ page }) => {
  const st = await mock(page, { submitFailure: true }); await page.goto('/workshop/organize'); await fillLocations(page)
  await page.getByRole('button', { name: '开始整理', exact: true }).click()
  await expect(page.getByText('输入目录无法读取，请检查目录和存储连接', { exact: true })).toBeVisible()
  await expect(page).toHaveURL(/\/organize$/)
  await expect(page.getByTestId('organizer-input').getByRole('textbox', { name: '目录', exact: true })).toHaveValue('/books')
  expect(st.payloads).toHaveLength(1)
})

test('普通整理没有输出和文件动作，不出现移动确认或附带转换', async ({ page }) => {
  const st = await mock(page); await page.goto('/workshop/organize'); await fillLocations(page)
  for (const id of ['organizer-output', 'organizer-source-action', 'organizer-downstream']) await expect(page.getByTestId(id)).toHaveCount(0)
  await page.getByRole('button', { name: '开始整理', exact: true }).click()
  await expect(page).toHaveURL(/job-fixture/); expect(st.payloads).toHaveLength(1)
})

test('刷新只恢复目录，配置回到默认；清空和切换连接后可恢复各自上次目录', async ({ page }) => {
  const st = await mock(page); await page.goto('/workshop/organize'); await fillLocations(page)
  await openCustomConfiguration(page); await page.getByRole('checkbox', { name: '豆瓣图书', exact: true }).uncheck()
  await page.getByRole('radio', { name: '自定义本次' }).check(); await page.getByRole('spinbutton', { name: '失败后的重试次数' }).fill('5')
  await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('umcms.organizer.preferences.v1') ?? '{}').retries)).toBe(5)
  await page.reload(); await openCustomConfiguration(page)
  await expect(page.getByRole('spinbutton', { name: '失败后的重试次数' })).toHaveValue('3')
  await expect(page.getByRole('checkbox', { name: '豆瓣图书', exact: true })).toBeChecked()
  const input = page.getByTestId('organizer-input'); await input.getByRole('textbox', { name: '目录', exact: true }).fill(''); await input.getByRole('textbox', { name: '目录', exact: true }).press('Escape')
  await input.getByRole('button', { name: '使用上次路径' }).click(); await expect(input.getByRole('textbox', { name: '目录', exact: true })).toHaveValue('/books')
  await chooseNode(page, 'input', '只读来源'); await expect(input.getByRole('button', { name: '使用上次路径' })).toBeDisabled()
  await chooseNode(page, 'input'); await input.getByRole('button', { name: '使用上次路径' }).click()
  await expect(input.getByRole('textbox', { name: '目录', exact: true })).toHaveValue('/books'); expect(st.writes).toEqual([])
})

test('只读输入可整理，维护来源仍不可选', async ({ page }) => {
  await mock(page); await page.goto('/workshop/organize'); await chooseNode(page, 'input', '只读来源')
  await page.getByTestId('organizer-input').getByRole('textbox', { name: '目录', exact: true }).fill('/books')
  await page.getByTestId('organizer-input').getByRole('textbox', { name: '目录', exact: true }).press('Escape')
  await expect(page.getByRole('button', { name: '开始整理', exact: true })).toBeEnabled()
  await page.getByTestId('organizer-input').locator('.folder-trigger').click(); await page.locator('.browser-panel:visible .v-select .v-field').click()
  await expect(page.getByRole('option', { name: '维护来源' })).toHaveCount(0)
})

test('无连接和连接读取失败不生成虚构配置', async ({ page }) => {
  await mock(page, { noStorage: true }); await page.goto('/workshop/organize')
  await expect(page.getByRole('link', { name: '配置存储连接', exact: true })).toBeVisible(); await expect(page.getByRole('button', { name: '开始整理', exact: true })).toBeDisabled()
})
test('目录读取失败不允许选择，提供重试', async ({ page }) => {
  await mock(page, { browseFailure: true }); await page.goto('/workshop/organize'); await page.getByTestId('organizer-input').locator('.folder-trigger').click()
  await expect(page.locator('.browser-panel')).toContainText('目录读取失败')
  await expect(page.getByRole('button', { name: '选择此目录 /', exact: true })).toBeDisabled()
})
test('目录浏览支持键盘展开选择，手输不弹菜单且不展示不可选文件', async ({page}) => {
  const st=await mock(page)
  await page.route('**/api/storage-nodes/*/browse**', route => {
    const path=new URL(route.request().url()).searchParams.get('path')
    return route.fulfill({contentType:'application/json',body:JSON.stringify(path==='/books'
      ? [{name:'子目录',path:'/books/child',is_dir:true}]
      : [{name:'小说目录',path:'/books',is_dir:true},{name:'不应显示.txt',path:'/text.txt',is_dir:false}])})
  })
  await page.goto('/workshop/organize',{waitUntil:'domcontentloaded'})
  const input=page.getByTestId('organizer-input').getByRole('textbox',{name:'目录',exact:true})
  await input.fill('/manual')
  await expect(page.locator('.browser-panel:visible')).toHaveCount(0)
  await page.getByRole('button',{name:'浏览目录',exact:true}).press('Enter')
  await expect(page.locator('.browser-panel')).not.toContainText('不应显示.txt')
  await page.getByRole('button',{name:'展开全部 小说目录',exact:true}).press('Enter')
  await expect(page.locator('.browser-panel:visible')).toHaveCount(1)
  await page.getByRole('button',{name:'子目录',exact:true}).press('Enter')
  await expect(input).toHaveValue('/books/child')
  await expect(page.locator('.browser-panel:visible')).toHaveCount(0)
  expect(st.writes).toEqual([])
})
test('关闭后重新浏览，旧目录迟到响应不覆盖新列表',async({page})=>{
  const st=await mock(page)
  let calls=0,oldDelivered=false,releaseOld:()=>void=()=>{}
  const gate=new Promise<void>(resolve=>{releaseOld=resolve})
  await page.route('**/api/storage-nodes/*/browse**',async route=>{
    const first=++calls===1
    if(first)await gate
    await route.fulfill({contentType:'application/json',body:JSON.stringify([{name:first?'旧目录':'新目录',path:first?'/old':'/fresh',is_dir:true}])})
    if(first)oldDelivered=true
  })
  await page.goto('/workshop/organize',{waitUntil:'domcontentloaded'})
  const browse=page.getByRole('button',{name:'浏览目录',exact:true})
  await browse.click();await expect.poll(()=>calls).toBe(1)
  await page.keyboard.press('Escape');await expect(page.locator('.browser-panel:visible')).toHaveCount(0)
  await browse.click();await expect(page.getByRole('button',{name:'新目录',exact:true})).toBeVisible()
  releaseOld()
  await expect.poll(()=>oldDelivered).toBe(true)
  await expect(page.getByRole('button',{name:'新目录',exact:true})).toBeVisible()
  await expect(page.getByRole('button',{name:'旧目录',exact:true})).toHaveCount(0)
  await page.getByRole('button',{name:'新目录',exact:true}).click()
  await expect(page.getByTestId('organizer-input').getByRole('textbox',{name:'目录',exact:true})).toHaveValue('/fresh')
  expect(st.writes).toEqual([])
})
test('重新浏览定位已填目录，可回上级或根目录，坏路径不伪装可选',async({page})=>{
  const st=await mock(page),paths:string[]=[]
  await page.route('**/api/storage-nodes/*/browse**',route=>{
    const path=new URL(route.request().url()).searchParams.get('path')||'/'
    paths.push(path)
    return route.fulfill({status:path==='/gone'?404:200,contentType:'application/json',body:JSON.stringify(path==='/gone'?{}:
      [{name:path==='/'?'小说目录':'子目录',path:path==='/'?'/books':'/books/child',is_dir:true}])})
  })
  await page.goto('/workshop/organize',{waitUntil:'domcontentloaded'})
  await chooseNode(page,'input')
  const input=page.getByTestId('organizer-input').getByRole('textbox',{name:'目录',exact:true})
  await input.fill('/books')
  await page.setViewportSize({width:360,height:780})
  const browse=page.getByRole('button',{name:'浏览目录',exact:true})
  await browse.click()
  await expect(page.getByRole('button',{name:'选择此目录 /books',exact:true})).toBeEnabled()
  expect(paths.at(-1)).toBe('/books')
  await expect(page.getByRole('button',{name:'子目录',exact:true})).toBeVisible()
  await expect.poll(async()=>(await page.locator('.browser-panel:visible').boundingBox())?.width??0).toBeGreaterThan(300)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await page.getByRole('button',{name:'上级目录',exact:true}).click()
  await expect(page.getByRole('button',{name:'小说目录',exact:true})).toBeVisible()
  expect(paths.at(-1)).toBe('/')
  await expect(input).toHaveValue('/books')
  await page.keyboard.press('Escape')
  await input.fill('/gone');await browse.click()
  await expect(page.getByRole('button',{name:'选择此目录 /gone',exact:true})).toBeDisabled()
  await page.getByRole('button',{name:'连接根目录',exact:true}).click()
  await expect(page.getByRole('button',{name:'选择此目录 /',exact:true})).toBeEnabled()
  await expect(input).toHaveValue('/gone')
  expect(st.writes).toEqual([])
})
test('非法重试阻止提交，继承恢复后显示服务端默认策略', async ({ page }) => {
  await mock(page); await page.goto('/workshop/organize'); await fillLocations(page); await openCustomConfiguration(page)
  await page.getByRole('radio', { name: '自定义本次' }).check(); await page.getByRole('spinbutton', { name: '失败后的重试次数' }).fill('-1')
  await expect(page.getByRole('button', { name: '开始整理', exact: true })).toBeDisabled()
  await page.getByRole('radio', { name: '全部继承' }).check(); await expect(page.getByRole('button', { name: '开始整理', exact: true })).toBeEnabled()
  await expect(page.getByTestId('organizer-summary')).toContainText('重试 3 次')
})
test('整理不提交附带转换，能力关闭仍可整理', async ({ page }) => {
  const st = await mock(page); await page.goto('/workshop/organize'); await fillLocations(page)
  await openCustomConfiguration(page)
  for (const name of ['AI 内容分析', '晋江文学城', '豆瓣图书']) await page.getByRole('checkbox', { name, exact: true }).uncheck()
  await page.getByRole('button', { name: '开始整理', exact: true }).click(); await expect.poll(() => st.payloads.length).toBe(1)
  expect(st.payloads[0]?.options).toEqual({ 'analysis.ai': false, 'metadata.jjwxc': false, 'metadata.douban': false,extensionOrder:['analysis.ai'], policyMode: 'custom', retries: 3, exhausted: 'continue' })
})
test('摘要在表单下方，长路径完整显示，选用能力只读标签', async ({ page }) => {
  await mock(page); await page.goto('/workshop/organize'); await fillLocations(page)
  const longPath = '/books/' + '长目录名称'.repeat(30)
  await page.getByTestId('organizer-input').getByRole('textbox', { name: '目录', exact: true }).fill(longPath)
  await page.getByTestId('organizer-input').getByRole('textbox', { name: '目录', exact: true }).press('Escape')
  await expect(page.getByTestId('organizer-summary')).toContainText(longPath)
  expect(await page.getByTestId('organizer-summary').evaluate(el => el.getBoundingClientRect().top > document.querySelector('.form-column')!.getBoundingClientRect().bottom)).toBe(true)
  await expect(page.getByTestId('organizer-summary').getByRole('checkbox')).toHaveCount(0)
})
test('窄屏无横向溢出，增强开关仍可键盘切换', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 }); await mock(page); await page.goto('/workshop/organize')
  await openCustomConfiguration(page)
  const internet=page.getByLabel('启用互联网资料补充',{exact:true})
  await internet.press('Space');await expect(internet).toBeChecked()
  await internet.press('Space');await expect(internet).not.toBeChecked()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})
test('整理方案说明受管成果与原件边界，不显示额外输出要求', async ({ page }) => {
  await mock(page); await page.goto('/workshop/organize'); await fillLocations(page)
  await expect(page.getByRole('button', { name: '开始整理', exact: true })).toBeEnabled()
  await expect(page.getByTestId('organizer-summary')).toContainText('不依赖输入原件')
  await expect(page.getByTestId('organizer-summary')).not.toContainText('输出目录')
})
test('配置读取失败不冒充绿色可用，原因可查看', async ({ page }) => {
  await mock(page, { configFailure: true }); await page.goto('/workshop/organize')
  await openCustomConfiguration(page)
  await expect(page.getByRole('alert').filter({hasText:'无法读取状态，请刷新'})).toBeVisible()
  await expect(page.getByRole('button',{name:'开始整理',exact:true})).toBeDisabled()
  await expect(page.getByTestId('organizer-summary').getByRole('button', { name: /AI 内容分析/ })).toHaveCount(0)
})
test('损坏及不可选历史连接安全回退', async ({ page }) => {
  await mock(page); await page.addInitScript(() => localStorage.setItem('umcms.organizer.preferences.v1', '{bad json'))
  await page.goto('/workshop/organize'); await expect(page.getByRole('button', { name: '开始整理', exact: true })).toBeDisabled()
})
test('已删除输入连接的历史目录不会恢复，旧输出与动作不再显示', async ({ page }) => {
  await mock(page); await page.addInitScript(() => localStorage.setItem('umcms.organizer.preferences.v1', JSON.stringify({
    input: { storage_node_id: 'deleted', path: '/old' }, output: { storage_node_id: 'readonly', path: '/old-output' },
    paths: { input: { deleted: '/old' }, output: { readonly: '/old-output' } }, ai: true, jjwxc: true, douban: true, epub: true,
    sourceAction: 'copy', policyMode: 'inherit', retries: 3, exhausted: 'continue',
  })))
  await page.goto('/workshop/organize')
  for (const role of ['input']) {
    await expect(page.getByTestId(`organizer-${role}`).getByRole('textbox', { name: '目录', exact: true })).toHaveValue('')
    await expect(page.getByTestId(`organizer-${role}`).getByRole('button', { name: '使用上次路径' })).toBeDisabled()
  }
  await expect(page.getByTestId('organizer-output')).toHaveCount(0)
})
test('提交期间禁止重复提交，不创建第二个作业', async ({ page }) => {
  await mock(page); let calls = 0
  let finish: (() => void) | undefined
  await page.route('**/api/products/novel-organizer/start', async route => {
    calls++; await new Promise<void>(resolve => { finish = resolve })
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify({ jobId: 'job-fixture', runId: 'run-fixture', status: 'QUEUED', warnings: [] }) })
  })
  await page.goto('/workshop/organize'); await fillLocations(page)
  const button = page.getByRole('button', { name: '开始整理', exact: true })
  await button.click(); await expect.poll(() => calls).toBe(1); await expect(button).toBeDisabled()
  finish?.(); await expect(page).toHaveURL(/job-fixture/); expect(calls).toBe(1)
})
test('浏览器无法保存偏好不影响本次操作', async ({ page }) => {
  await mock(page); await page.addInitScript(() => {
    const original = Storage.prototype.setItem
    Storage.prototype.setItem = function(key: string, value: string) { if (key === 'umcms.organizer.preferences.v1') throw new DOMException('disabled'); original.call(this, key, value) }
  })
  await page.goto('/workshop/organize'); await fillLocations(page)
  await expect(page.getByText('浏览器暂无法保存偏好；本次选择仍可使用。')).toBeVisible()
  await expect(page.getByRole('button', { name: '开始整理', exact: true })).toBeEnabled()
})
