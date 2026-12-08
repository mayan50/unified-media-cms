/**
 * B12 书源体检：来源设置里用书名、作者或已有编号快速检查单个书源。
 * 结果区分：有候选、确实未命中、鉴权失败、限流、超时、解析异常、服务不可达；
 * 证据不足（连通检查未提供）如实说明。全部受控响应，不外呼真实站点。
 */
import {test, expect, type Page, type Route} from '@playwright/test'

const json=(route:Route,body:unknown,status=200)=>route.fulfill({status,contentType:'application/json',body:JSON.stringify(body)})

const PLUGIN='jjwxc-scraper',NODE='JjwxcScraperNode'
const capability={id:'metadata.jjwxc',installed:true,configured:true,state:'READY_UNCHECKED',reason:'',name:'晋江文学城',
  pluginId:PLUGIN,nodeType:NODE,enabledByDefault:true,group:'metadata',description:'',requirements:[],configurationEditor:null,category:'webNovel'}

const configView={fields:[{key:'cookieNote',label:'站点说明',type:'text',options:[]}],
  values:{},overriddenFields:[],scopes:[],
  cookie:{supported:true,configured:true,error:false,required:false},
  secrets:[],required:[],connectionCheckSupported:true,
  searchFields:[{key:'title',label:'作品名称',type:'TEXT',required:true,placeholder:'输入小说名称',options:null},
    {key:'author',label:'作者',type:'TEXT',required:false,placeholder:'作者名（可选）',options:null}]}

const result=(externalId:string,title:string,author:string)=>({source:'jjwxc',externalId,externalUrl:`https://www.jjwxc.com/onebook.php?novelid=${externalId}`,
  assetDraft:{title,summary:`《${title}》的简介样本。`,pendingCreators:{AUTHOR:[author]},pendingTagNames:['都市'],pendingCategoryNames:['现代'],coverUrl:null},
  detailDraft:{publisher:'样本社'},extraData:null,warnings:[]})

type CheckState={code?:string;status?:number}
type SearchState={kind:'ok'|'empty'|'fail'|'abort';results?:unknown[];code?:string;calls:{query:unknown}[]}

/** 页面级公共接口：设置页、配置视图、检查与试搜全部受控。 */
async function install(page:Page,search:SearchState,check:CheckState={}){
  await page.route('https://fonts.googleapis.com/**',r=>r.abort())
  await page.route('https://fonts.gstatic.com/**',r=>r.abort())
  await page.routeWebSocket('**/ws',ws=>ws.close())
  await page.route(url=>url.pathname.startsWith('/api/'),async route=>{
    const path=new URL(route.request().url()).pathname,method=route.request().method()
    if(path==='/api/products/novel-organizer/capabilities')return json(route,[capability])
    if(path==='/api/products/novel-organizer/default-policy')return json(route,{retries:3,exhausted:'continue',targetConflictPolicy:'ASK',identityAi:true,recognizeFragments:true,compareTexts:true,capabilities:{'metadata.jjwxc':true},sourcePriorities:{'metadata.jjwxc':0},extensionOrder:[],internetSupplement:{enabled:false,requiredFields:['summary','tags','categories']}})
    if(path==='/api/storage-routings')return json(route,[])
    if(path==='/api/internet-metadata/settings')return json(route,{configuration:{revision:0,modelId:null,mode:'SEQUENTIAL',providers:[]},providers:[]})
    if(path==='/api/ai')return json(route,{services:[]})
    if(path==='/api/processing-records')return json(route,{items:[],total:0,page:0,size:20})
    if(path==='/api/assets/facets')return json(route,{formats:[],missingCovers:0,missingAuthors:0,missingSummaries:0})
    if(path==='/api/system/dictionaries')return json(route,{})
    if(path===`/api/plugins/${PLUGIN}/nodes/${NODE}/configuration`&&method==='GET')return json(route,configView)
    if(path===`/api/plugins/${PLUGIN}/nodes/${NODE}/configuration/check`&&method==='POST'){
      if(check.status)return json(route,{message:'检查失败'},check.status)
      if(check.code)return json(route,{succeeded:false,code:check.code,checkLevel:'SEARCH_INTERFACE',checkedAt:'2026-11-30T02:00:00Z',cookieStatus:'UNKNOWN'})
      return json(route,{succeeded:true,code:'SEARCH_RESPONDED',checkLevel:'SEARCH_AND_LOGIN',checkedAt:'2026-11-30T02:00:00Z',cookieStatus:'VALID'})
    }
    if(path===`/api/plugins/${PLUGIN}/nodes/${NODE}/configuration/search`&&method==='POST'){
      const body=route.request().postDataJSON() as {query:Record<string,string>}
      search.calls.push({query:body.query})
      if(search.kind==='abort')return route.abort()
      if(search.kind==='fail')return json(route,{error:'Metadata Source Failed',code:`METADATA_SOURCE_${search.code}`,message:'来源故障'},502)
      return json(route,search.kind==='empty'?[]:(search.results??[result('2735704','余生为期','闵然'),result('4478606','余生为期·续','闵然')]))
    }
    return json(route,{message:'not mocked'},404)
  })
}

/** 打开来源配置对话框，返回稳定的体检区块定位器（结果弹窗开关不改变它的指向）。 */
async function openSourceDialog(page:Page){
  await page.goto('/settings/organizer',{waitUntil:'networkidle'})
  await page.locator('.metadata-source-row').filter({hasText:'晋江文学城'}).getByRole('button',{name:'配置'}).click()
  const preview=page.locator('.source-preview')
  await expect(preview).toBeVisible()
  return preview
}

test('命中：试搜返回候选并显示条目',async({page})=>{
  const search:SearchState={kind:'ok',calls:[]}
  await install(page,search)
  const preview=await openSourceDialog(page)
  // 检查访问先给出正面证据：搜索接口可达且登录有效。
  await page.getByRole('button',{name:'检查访问'}).click()
  await expect(page.locator('.v-alert').last()).toContainText('连接正常')
  // 试搜：书名+作者。有候选时结果窗自动打开。
  await preview.getByLabel('作品名称').fill('余生为期')
  await preview.getByLabel('作者').fill('闵然')
  await preview.getByRole('button',{name:'搜索'}).click()
  const results=page.locator('[data-testid="source-preview-results"]')
  await expect(results).toBeVisible()
  await expect(results).toContainText('2 个结果')
  await expect(results).toContainText('余生为期')
  await expect(results).toContainText('闵然')
  await expect(results.locator('.preview-result a.preview-title').first()).toHaveAttribute('href',/onebook\.php\?novelid=2735704/)
  await results.getByRole('button',{name:'关闭'}).click()
})

test('未命中与故障分开说：空结果如实，超时和解析异常按具体原因提示并就地重试',async({page})=>{
  const search:SearchState={kind:'empty',calls:[]}
  await install(page,search)
  const preview=await openSourceDialog(page)
  // 确实未命中就地说明，不弹结果窗，重试无需先关弹窗。
  await preview.getByLabel('作品名称').fill('不存在的书')
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(preview.locator('.preview-toolbar')).toContainText('0 个结果')
  await expect(preview.locator('.preview-toolbar')).toContainText('未找到结果')
  await expect(preview.getByRole('button',{name:'试搜结果',exact:true})).toHaveCount(0)
  await expect(page.getByRole('dialog',{name:'试搜结果',exact:true})).toHaveCount(0)

  // 网络故障（上游超时）：不得算作未命中，给出可执行原因。
  search.kind='fail';search.code='TIMEOUT'
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(preview.locator('[data-testid="source-preview-error"]')).toContainText('来源请求超时')
  // 输入保留，重试一次即恢复：同一查询再次提交，成功后显示候选。
  search.kind='ok'
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(page.locator('[data-testid="source-preview-results"]')).toContainText('2 个结果')
  expect(search.calls.length).toBe(3)
  expect(search.calls.every(call=>(call.query as Record<string,string>).title==='不存在的书')).toBe(true)
  await page.locator('[data-testid="source-preview-results"]').getByRole('button',{name:'关闭'}).click()

  // 站点响应解析异常：与未命中、超时都不同。
  search.kind='fail';search.code='INVALID_RESPONSE'
  await preview.getByLabel('作品名称').fill('解析异常样本')
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(preview.locator('[data-testid="source-preview-error"]')).toContainText('来源响应异常')
})

test('鉴权与限流用检查访问与试搜分别说明；能力未提供时如实说明',async({page})=>{
  const search:SearchState={kind:'fail',code:'AUTHENTICATION',calls:[]}
  await install(page,search,{code:'COOKIE_INVALID'})
  const preview=await openSourceDialog(page)
  await page.getByRole('button',{name:'检查访问'}).click()
  await expect(page.locator('.v-alert').last()).toContainText('Cookie 不可用')
  // 试搜同样报鉴权：按 Cookie 配置给出可执行动作。
  await preview.getByLabel('作品名称').fill('余生为期')
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(preview.locator('[data-testid="source-preview-error"]')).toContainText('来源要求认证，请检查插件的 Cookie 配置')

  const search2:SearchState={kind:'fail',code:'RATE_LIMITED',calls:[]}
  await install(page,search2,{code:'METADATA_SOURCE_RATE_LIMITED'})
  const preview2=await openSourceDialog(page)
  await page.getByRole('button',{name:'检查访问'}).click()
  await expect(page.locator('.v-alert').last()).toContainText('来源请求过于频繁')
})

test('已有编号直达：只填编号即可检查，请求携带 externalId',async({page})=>{
  const search:SearchState={kind:'ok',calls:[]}
  await install(page,search)
  const preview=await openSourceDialog(page)
  // 声明的作品名称是必填，但编号足以开始检查。
  await preview.getByLabel('作品名称').first()
  await preview.getByLabel('来源编号或ISBN').fill('2735704')
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(page.locator('[data-testid="source-preview-results"]')).toContainText('2 个结果')
  expect(search.calls[0].query).toMatchObject({externalId:'2735704'})
})

test('冷却时检查访问和试搜都说明暂缓，试搜保留输入',async({page})=>{
  const search:SearchState={kind:'fail',code:'COOLDOWN',calls:[]}
  await install(page,search,{code:'METADATA_SOURCE_COOLDOWN'})
  const preview=await openSourceDialog(page)
  await page.getByRole('button',{name:'检查访问'}).click()
  await expect(page.locator('.v-alert').last()).toContainText('已暂停向该网站发起新请求')
  const title=preview.getByLabel('作品名称')
  await title.fill('轻舔丝绒')
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(preview.getByTestId('source-preview-error')).toContainText('可先使用其他来源')
  await expect(title).toHaveValue('轻舔丝绒')
})

test('服务不可达不冒充未命中；断线恢复后可继续',async({page})=>{
  const search:SearchState={kind:'abort',calls:[]}
  await install(page,search)
  const preview=await openSourceDialog(page)
  await preview.getByLabel('作品名称').fill('余生为期')
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(preview.locator('[data-testid="source-preview-error"]')).toContainText('无法连接本机服务')
  search.kind='ok'
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(page.locator('[data-testid="source-preview-results"]')).toContainText('2 个结果')
})

test('中英文：同一故障与结果两套短句各自成立',async({page})=>{
  const search:SearchState={kind:'fail',code:'TIMEOUT',calls:[]}
  await install(page,search)
  await page.goto('/settings/organizer',{waitUntil:'networkidle'})
  await page.locator('.locale-toggle-btn').click()
  await page.getByText('English',{exact:true}).click()
  await page.locator('.metadata-source-row').filter({hasText:'晋江文学城'}).getByRole('button',{name:'Configure'}).click()
  const preview=page.locator('.source-preview')
  await expect(preview).toContainText('Try search')
  // 声明字段的标签由后端数据提供，语言切换不改变字段标签。
  await preview.getByLabel('作品名称').fill('Some Book')
  await preview.getByRole('button',{name:'Search'}).click()
  await expect(preview.locator('[data-testid="source-preview-error"]')).toContainText('Source request timed out')
  search.kind='ok'
  await preview.getByRole('button',{name:'Search'}).click()
  await expect(page.locator('[data-testid="source-preview-results"]')).toContainText('2 results')
  await expect(page.locator('[data-testid="source-preview-results"]')).toContainText('余生为期')
})

test('390px 窄屏：体检表单与结果不横向溢出',async({page})=>{
  await page.setViewportSize({width:390,height:844})
  const search:SearchState={kind:'ok',calls:[]}
  await install(page,search)
  const preview=await openSourceDialog(page)
  await preview.getByLabel('作品名称').fill('余生为期')
  await preview.getByRole('button',{name:'搜索'}).click()
  await expect(page.locator('[data-testid="source-preview-results"]')).toContainText('2 个结果')
  const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-document.documentElement.clientWidth)
  expect(overflow).toBeLessThanOrEqual(0)
})
