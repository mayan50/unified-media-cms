import {test,expect,type Page} from '@playwright/test'
const ROOT='/incoming/百部图书',TOKEN='c8db9fb2-0abb-4f02-b9b3-45092e69e129'
const files=Array.from({length:100},(_,i)=>({name:`作品${i}.txt`,path:`${ROOT}/分类${i%5}/作品${i}.txt`,format:'TXT',size:100}))
// 2026-11-20：目录预览改为服务端采样——后端最多返回 50 份文件 + truncated/规模计数，前端不再分页。
const served=files.slice(0,50)
const servedCloud=served.map((file,i)=>({...file,name:`云端作品${i}.txt`,path:String(800000000+i)}))
// 2026-11-20 预览卡片重设计：来源信息并入常驻卡片；超大目录只说明不报数（根层规模的"约 N 项"有误导，不再上屏）。
const largeText='目录较大，提交时以实际内容为准'
async function setup(page:Page,mode:'ready'|'failed'|'empty'|'slow'='ready',cloud=false){
 const state={starts:[] as any[],previews:[] as any[],fragments:[] as any[],browses:[] as string[],token:TOKEN,canonical:false,ttl:300000,mode,truncatedOverride:undefined as boolean|undefined,
  batchPreviews:[] as {fileNames:string[];outputPath:string}[],failBatch:false}
 await page.route('https://fonts.googleapis.com/**',r=>r.abort())
 await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.routeWebSocket('**/ws',s=>s.close())
 await page.route(url=>url.pathname.startsWith('/api/'),async route=>{
  const req=route.request(),url=new URL(req.url()),path=url.pathname
  const json=(body:unknown,status=200)=>route.fulfill({status,contentType:'application/json',body:JSON.stringify(body)})
  if(path.endsWith('/input-preview')){
   state.previews.push(req.postDataJSON())
   if(state.mode==='slow')await new Promise(resolve=>setTimeout(resolve,700))
   if(state.mode==='failed')return json({message:'目录权限不足'},503)
   return json({id:state.token,input:{...req.postDataJSON().input,path:state.canonical?req.postDataJSON().input.path.replace(/\/$/,''):req.postDataJSON().input.path},recursive:true,directoryCount:6,fileCount:state.mode==='empty'?0:50,files:state.mode==='empty'?[]:cloud?servedCloud:served,truncated:state.truncatedOverride??state.mode!=='empty',rootExactCount:state.mode==='empty'?undefined:250,skipped:[cloud?{path:'999999999',name:'云端封面.jpg',reason:'不支持的格式'}:{path:ROOT+'/说明.jpg',reason:'不支持的格式'}],expiresAt:new Date(Date.now()+state.ttl).toISOString()})
  }
  if(path.endsWith('/fragment-preview')){state.fragments.push(req.postDataJSON());return json({groups:[],files:[],warnings:[]})}
  if(path.endsWith('/start')){state.starts.push(req.postDataJSON());return json({jobId:'mock-job',runId:'mock-run',status:'QUEUED',warnings:[]})}
  if(path==='/api/storage-nodes')return json([{id:'local',name:cloud?'115网盘':'本地',providerType:cloud?'115':'LOCAL',isReadonly:false,isMaintaining:false}])
  if(path.endsWith('/browse')){state.browses.push(url.searchParams.get('path')??'');return json([{name:cloud?'云端书架':'百部图书',path:cloud?'987654321':ROOT,is_dir:true},{name:'单本.txt',path:'/incoming/单本.txt',is_dir:false},{name:'另一本.txt',path:'/incoming/另一本.txt',is_dir:false}])}
  if(path.endsWith('/default-policy'))return json({inputFormats:['TXT'],retries:3,exhausted:'continue',targetConflictPolicy:'NEWER',capabilities:{},recognizeFragments:true,compareTexts:true})
  if(path.endsWith('/archive-preview')&&req.postDataJSON().fileName==='单本.txt')return json({
   pathRule:'{{material.fileName}}',targetSubdir:'',targetFileName:'单本.txt',relativePath:'单本.txt',estimated:false,
   pendingFields:[],sameNameConflict:true,conflictCheckStatus:'CONFLICT',supported:true,
  })
  if(path.endsWith('/archive-preview/batch')){
   const request=req.postDataJSON() as {fileNames:string[];outputPath:string}
   state.batchPreviews.push(request)
   if(state.failBatch)return json({message:'暂时不可用'},503)
   return json({unavailableReason:null,files:request.fileNames.map(name=>({
    relativePath:name==='单本.txt'?name:`待识别作品名/${name}`,estimated:name!=='单本.txt',
    conflictCheckStatus:name==='单本.txt'?'CONFLICT':'PENDING_SCRAPE',sameBatchConflict:name==='另一本.txt',
   }))})
  }
  if(path.endsWith('/capabilities'))return json([])
  // 2026-11-16：目标库夹具。入口 outputNode/outputPath 命中一号库（入口显式首选优先于默认标记），
  // 二号库带 isDefault；displayOrder 决定下拉次序。
  if(path==='/api/libraries')return json([
    {id:'lib-a',name:'一号库',allowedMediaTypes:[],settings:{},metadataRetention:'LONG_TERM',formalMetadataNodeId:null,formalMetadataRoot:null,localMetadataRoot:'/tmp/m1',contentDirectoryId:'d1',contentStorageNodeId:'local',contentRoot:'/output',displayOrder:0,isDefault:false},
    {id:'lib-b',name:'默认二号库',allowedMediaTypes:[],settings:{},metadataRetention:'LONG_TERM',formalMetadataNodeId:null,formalMetadataRoot:null,localMetadataRoot:'/tmp/m2',contentDirectoryId:'d2',contentStorageNodeId:'local',contentRoot:'/output-b',displayOrder:1,isDefault:true},
  ])
  if(path==='/api/internet-metadata/settings')return json({configuration:{revision:0,modelId:null,modelSelection:null,mode:'SEQUENTIAL',providers:[]},providers:[]})
  if(path.endsWith('/count'))return json({total:0})
  if(path.endsWith('/runs')||path.endsWith('/tasks'))return json({content:[],totalElements:0})
  return json([])
 })
 await page.goto('/workshop/files?node=local&path=/incoming&outputNode=local&outputPath=/output')
 await expect(page.getByRole('button',{name:cloud?'文件夹操作：云端书架':'文件夹操作：百部图书',exact:true})).toBeEnabled()
 return state
}
async function open(page:Page){await page.getByRole('button',{name:'文件夹操作：百部图书',exact:true}).click();await page.locator('.v-menu.v-overlay--active .v-list-item').filter({has:page.getByText('整理',{exact:true})}).click()}
const start=(page:Page)=>page.getByRole('button',{name:'开始整理',exact:true})

test('多选明细逐本预演、独立重试，提交仍使用原选择',async({page})=>{
 const state=await setup(page)
 await page.setViewportSize({width:390,height:844})
 state.failBatch=true
 await page.getByRole('checkbox',{name:'选择单本.txt',exact:true}).check()
 await page.getByRole('checkbox',{name:'选择另一本.txt',exact:true}).check()
 await page.getByRole('button',{name:'整理所选（2）',exact:true}).click()
 const details=page.getByTestId('selection-details')
 await expect(details).toBeVisible()
 expect(state.batchPreviews).toHaveLength(0)
 await details.locator('summary').click()
 await expect(details.getByRole('alert')).toContainText('HTTP 503')
 state.failBatch=false
 await details.getByRole('button',{name:'重试',exact:true}).click()
 await expect(details.locator('li[title="/incoming/单本.txt"]')).toContainText('目标已存在同名文件')
 const estimated=details.locator('li[title="/incoming/另一本.txt"]')
 await expect(estimated).toContainText('预计路径 待识别作品名/另一本.txt')
 await expect(estimated).toContainText('本批可能同名')
 expect(state.batchPreviews.map(p=>p.fileNames)).toEqual(Array(2).fill(['单本.txt','另一本.txt']))
 await details.locator('summary').click()
 await details.locator('summary').click()
 await expect(estimated).toBeVisible()
 expect(state.batchPreviews).toHaveLength(2)
 expect(state.starts).toHaveLength(0)
 await start(page).click()
 await expect.poll(()=>state.starts.length).toBe(1)
 expect(state.starts[0].selectedPaths).toEqual(['/incoming/单本.txt','/incoming/另一本.txt'])
})

test('同名冲突可在首屏单独覆盖，其他设置继承',async({page})=>{
 const state=await setup(page)
 await page.getByRole('checkbox',{name:'选择单本.txt',exact:true}).check()
 await page.getByRole('button',{name:'整理所选（1）',exact:true}).click()
 const policy=page.getByTestId('confirm-conflict-policy')
 await expect(policy).toContainText('沿用全局 · 较新文件覆盖')
 await expect(page.getByTestId('confirm-conflict-warning')).toHaveText('目标位置已有同名文件。')
 const select=policy.getByRole('combobox',{name:'同名冲突处理',exact:true})
 const choices=page.getByRole('listbox')
 await select.press('ArrowDown')
 await choices.getByText('较大文件覆盖',{exact:true}).click()
 await expect(policy).toContainText('仅本次生效')
 await expect(policy).toContainText('较大文件覆盖')
 await expect(page.getByRole('radio',{name:'全部继承',exact:true})).toBeChecked()
 await select.press('ArrowDown')
 await choices.getByText('沿用全局 · 较新文件覆盖',{exact:true}).click()
 await expect(policy).not.toContainText('仅本次生效')
 await select.press('ArrowDown')
 await choices.getByText('较大文件覆盖',{exact:true}).click()
 await expect(page.getByTestId('confirm-conflict-warning')).toHaveText('目标位置已有同名文件。')
 await start(page).click()
 await expect.poll(()=>state.starts.length).toBe(1)
 expect(state.starts[0].options).toEqual({policyMode:'inherit',targetConflictPolicy:'LARGER'})
})

test('文件夹可直接选取，递归预览采样50份含跳过项与规模提示；取消不提交，确认只提交冻结根范围',async({page})=>{
 const state=await setup(page)
 await open(page)
 const preview=page.getByTestId('organizer-directory-preview')
 await expect(preview).toContainText(largeText)
 await expect(preview).toContainText('已采样前 50 份')
 // 根层规模数字（rootExactCount=250）不再上屏：它只描述根层，报了反而误导。
 await expect(preview).not.toContainText('250')
 await expect(preview).toContainText(ROOT)
 // 摘要优先 + 服务端采样：明细折叠，展开后固定 50 行（后端上限），无分页按钮。
 const details=page.getByTestId('directory-details')
 const fileList=page.getByTestId('directory-file-list')
 await expect(preview).not.toContainText(files[99]!.path)
 // 截断态绝不出现假占比彩条（占比是采样的）。
 await expect(page.getByTestId('directory-format-bar')).toHaveCount(0)
 await expect(fileList).toBeHidden()
 await page.getByTestId('directory-preview-toggle').click()
 await expect(fileList).toBeVisible()
 await expect(fileList.locator('li')).toHaveCount(50)
 await expect(details).toContainText('仅预演样本中的文件，提交时会重新读取目录。')
 expect(state.batchPreviews[0]?.fileNames).toEqual(served.map(file=>file.name))
 await expect(details).toContainText(files[49]!.name)
 await expect(details).not.toContainText(files[50]!.name)
 await expect(page.getByTestId('directory-load-more')).toHaveCount(0)
 await expect(fileList.locator(`li[title="${files[49]!.path}"]`)).toHaveCount(1)
 // 完整走完报一句真数（用户定案：目录数撤下，大小有则带上）；跳过项是真实总数（skippedCount）。
 state.truncatedOverride=false
 await page.getByRole('button',{name:'取消',exact:true}).click()
 await open(page)
 await expect(preview.getByTestId('directory-preview-counts')).toContainText('50个文件')
 // 总大小是右侧独立元素（.preview-meta），不在计数段落里。
 await expect(preview.locator('.preview-meta').first()).toContainText('共 ')
 await expect(preview.getByTestId('directory-preview-counts')).toContainText('1 个跳过项')
 // 完整走完才展示格式占比彩条（真总量、真占比）。
 await expect(page.getByTestId('directory-format-bar')).toBeVisible()
 await expect(page.getByTestId('directory-format-bar')).toContainText('TXT 50')
 // 来源行手风琴：点目录名即开合明细（统计行/彩条不加点击）；chevron 仍可用，冒泡单翻。
 await page.getByTestId('directory-preview-title').click()
 await expect(fileList).toBeVisible()
 await page.getByTestId('directory-preview-title').click()
 await expect(fileList).toBeHidden()
 await page.getByTestId('directory-preview-toggle').click()
 await expect(fileList).toBeVisible()
 // 跳过项默认折叠，展开后可见原因。
 const skipped=page.getByTestId('directory-skipped')
 await expect(skipped).not.toHaveAttribute('open')
 await skipped.locator('summary').click()
 await expect(skipped).toContainText(ROOT+'/说明.jpg — 不支持的格式')
 // 分段确认已撤下：打开面板不再触发任何 fragment-preview 调用。
 expect(state.fragments).toHaveLength(0)
 expect(state.browses.every(path=>path!==ROOT)).toBeTruthy()
 expect(state.starts).toHaveLength(0)
 await page.getByRole('button',{name:'取消',exact:true}).click()
 expect(state.starts).toHaveLength(0)
 await open(page)
 await expect(start(page)).toBeEnabled()
 await start(page).click()
 await expect.poll(()=>state.starts.length).toBe(1)
 expect(state.starts[0].input).toEqual({storageNodeId:'local',path:ROOT})
 expect(state.starts[0].directoryPreviewId).toBe(TOKEN)
 expect(state.starts[0]).not.toHaveProperty('selectedPaths')
 expect(state.starts[0]).not.toHaveProperty('confirmedFragments')
 // COPY 语义不变，输出完全继承入口首选目标库的内容目录。
 expect(state.starts[0].sourceFileAction).toBe('COPY')
 expect(state.starts[0].output).toEqual({storageNodeId:'local',path:'/output'})
 expect(state.starts[0].options).toEqual({policyMode:'inherit'})
 // 三次预览：初次打开、完整走完校验的手动刷新、取消后重开。
 expect(state.previews).toEqual(Array(3).fill({input:{storageNodeId:'local',path:ROOT},recursive:true}))
})

test('失败后可重试；空范围不可提交；预览期间不可提交',async({page})=>{
 const state=await setup(page,'failed')
 await open(page)
 await expect(page.getByTestId('organizer-directory-preview')).toContainText('文件夹预览失败，请重试。')
 await expect(start(page)).toBeDisabled()
 expect(state.fragments).toHaveLength(0)
 state.mode='empty'
 await page.getByTestId('organizer-directory-preview').getByRole('button',{name:'重试'}).click()
 await expect(page.getByTestId('organizer-directory-preview')).toContainText('没有可整理的文件')
 await expect(start(page)).toBeDisabled()
 state.mode='slow'
 // 手动刷新按钮已按用户意见撤下；慢预览经取消重开触发，预览期间不可提交。
 await page.getByRole('button',{name:'取消',exact:true}).click()
 await open(page)
 await expect(start(page)).toBeDisabled()
 await expect(page.getByTestId('organizer-directory-preview')).toContainText('正在递归读取')
 await expect(start(page)).toBeEnabled()
 expect(state.starts).toHaveLength(0)
})

test('当前目录整理也先预览整个递归范围',async({page})=>{
 const state=await setup(page)
 await page.getByRole('button',{name:'整理当前目录',exact:true}).click()
 await expect(start(page)).toBeEnabled()
 expect(state.previews[0]).toEqual({input:{storageNodeId:'local',path:'/incoming'},recursive:true})
 await start(page).click()
 await expect.poll(()=>state.starts.length).toBe(1)
 expect(state.starts[0].input.path).toBe('/incoming')
 expect(state.starts[0].directoryPreviewId).toBe(TOKEN)
})

test('单文件保持selectedPaths提交，不创建目录预览',async({page})=>{
 const state=await setup(page)
 await page.getByRole('checkbox',{name:'选择单本.txt',exact:true}).check()
 await page.getByRole('button',{name:'整理所选（1）',exact:true}).click()
 await expect(start(page)).toBeEnabled()
 expect(state.previews).toHaveLength(0)
 await start(page).click()
 await expect.poll(()=>state.starts.length).toBe(1)
 expect(state.starts[0].selectedPaths).toEqual(['/incoming/单本.txt'])
 expect(state.starts[0]).not.toHaveProperty('directoryPreviewId')
})


test('预览过期自动重新读取，更新完成前不能提交旧token',async({page})=>{
 await page.clock.install()
 const state=await setup(page)
 await open(page)
 await expect(start(page)).toBeEnabled()
 state.token='22cfc0e5-5415-4c89-96fd-7e8fc9313cf1';state.mode='slow';state.ttl=600000
 await page.clock.fastForward(300001)
 await expect.poll(()=>state.previews.length).toBe(2)
 await expect(start(page)).toBeDisabled()
 await expect(page.getByTestId('organizer-directory-preview')).toContainText(largeText)
 await page.clock.runFor(400)
 await expect(start(page)).toBeEnabled()
 await start(page).click()
 await expect.poll(()=>state.starts.length).toBe(1)
 expect(state.starts[0].directoryPreviewId).toBe(state.token)
})


test('服务端规范化末尾斜杠时仍按原输入根和冻结token确认',async({page})=>{
 const state=await setup(page)
 state.canonical=true
 await page.goto('/workshop/files?node=local&path=/incoming/&outputNode=local&outputPath=/output')
 await page.getByRole('button',{name:'整理当前目录',exact:true}).click()
 await expect(start(page)).toBeEnabled()
 await start(page).click()
 await expect.poll(()=>state.starts.length).toBe(1)
 expect(state.starts[0].input.path).toBe('/incoming/')
 expect(state.starts[0].directoryPreviewId).toBe(TOKEN)
})

test('390窄屏文件夹直接入口及100文件预览没有横向溢出',async({page})=>{
 await page.setViewportSize({width:390,height:844})
 const state=await setup(page)
 const action=page.getByRole('button',{name:'文件夹操作：百部图书',exact:true})
 const bounds=await action.evaluate(button=>{
  const cell=button.closest('td')!.getBoundingClientRect(),rect=button.getBoundingClientRect()
  return {buttonRight:rect.right,cellRight:cell.right,scrollWidth:document.documentElement.scrollWidth,viewport:innerWidth}
 })
 expect(bounds.buttonRight).toBeLessThanOrEqual(bounds.cellRight+1)
 expect(bounds.scrollWidth).toBeLessThanOrEqual(bounds.viewport+1)
 await action.click()
 await page.locator('.v-menu.v-overlay--active .v-list-item').filter({has:page.getByText('整理',{exact:true})}).click()
 await expect(page.getByTestId('organizer-directory-preview')).toContainText(largeText)
 // 摘要优先在窄屏同样成立：绝对路径默认不可见，展开明细固定 50 行（服务端采样上限）。
 const narrowPreview=page.getByTestId('organizer-directory-preview')
 await expect(narrowPreview).not.toContainText(files[99]!.path)
 await page.getByTestId('directory-preview-toggle').click()
 await expect(page.getByTestId('directory-file-list').locator('li')).toHaveCount(50)
 await expect(narrowPreview.locator(`li[title="${files[49]!.path}"]`)).toHaveCount(1)
 await expect(start(page)).toBeEnabled()
 const overflow=await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1)
 expect(overflow).toBeFalsy()
 await page.getByRole('button',{name:'取消',exact:true}).click()
 expect(state.starts).toHaveLength(0)
})


test('390窄屏云盘编号范围以目录名和书名展示，保留编号供核对',async({page})=>{
 await page.setViewportSize({width:390,height:844})
 const state=await setup(page,'ready',true)
 await page.getByRole('button',{name:'文件夹操作：云端书架',exact:true}).click()
 await page.locator('.v-menu.v-overlay--active .v-list-item').filter({has:page.getByText('整理',{exact:true})}).click()
 const preview=page.getByTestId('organizer-directory-preview')
 await expect(page.getByRole('heading',{name:'云端书架',exact:true})).toBeVisible()
 // 卡片标题展示书架友好名，完整编号路径单行保留供核对。
 await expect(preview.getByTestId('directory-preview-title')).toHaveText('云端书架')
 await expect(preview).toContainText('987654321')
 await expect(preview).toContainText(largeText)
 // 云盘编号路径不进默认摘要；展开明细固定 50 行（服务端采样），行内仍保留编号供核对。
 await expect(preview).not.toContainText('云端作品99.txt')
 await page.getByTestId('directory-preview-toggle').click()
 await expect(page.getByTestId('directory-file-list').locator('li')).toHaveCount(50)
 await expect(preview).toContainText('云端作品49.txt')
 await expect(preview.locator('li[title="800000000"]')).toContainText('云端作品0.txt')
 await page.getByTestId('directory-skipped').locator('summary').click()
 await expect(preview.locator('li[title="999999999"]')).toContainText('云端封面.jpg — 不支持的格式')
 await expect(start(page)).toBeEnabled()
 expect(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1)).toBeFalsy()
 await start(page).click()
 await expect.poll(()=>state.starts.length).toBe(1)
 expect(state.starts[0].input.path).toBe('987654321')
 expect(state.starts[0].directoryPreviewId).toBe(TOKEN)
})
