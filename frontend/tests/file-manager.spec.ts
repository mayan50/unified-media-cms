import {test,expect} from '@playwright/test'

// Keep these local API contract fixtures independent of external font availability.
test.beforeEach(async({page})=>{
 await page.route('https://fonts.googleapis.com/**',route=>route.abort())
 await page.route('https://fonts.gstatic.com/**',route=>route.abort())
})

test('删除确认立即打开，打开和取消均不请求文件检查或执行',async({page})=>{
 const operations:string[]=[]
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const path=new URL(route.request().url()).pathname
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'测试存储',providerType:'LOCAL',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse'))return route.fulfill({json:[{name:'测试.txt',path:'/books/101',is_dir:false,size:20}]})
  if(path.includes('/operations/')){operations.push(path);return route.abort()}
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=local&path=/books')
 for(const width of [1440,390]){
  await page.setViewportSize({width,height:900})
  await page.getByRole('button',{name:'文件操作：测试.txt',exact:true}).click()
  await page.locator('.v-list-item').filter({hasText:'删除源文件'}).click()
  const dialog=page.getByRole('dialog')
  await expect(dialog).toContainText('确认要删除源文件「测试.txt」吗？')
  await expect(dialog.getByRole('button',{name:'删除',exact:true})).toBeEnabled()
  await expect(dialog.getByRole('progressbar')).toHaveCount(0)
  await dialog.getByRole('button',{name:'取消',exact:true}).click();await expect(dialog).toHaveCount(0)
 }
 expect(operations).toEqual([])
})

test('重命名一次提交，成功关闭并更新实际地址，不刷新目录',async({page})=>{
 let browses=0,submits=0
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const path=new URL(route.request().url()).pathname
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'cloud',name:'云盘测试',providerType:'CLOUD115',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse')){browses++;return route.fulfill({json:[{name:'测试.txt',path:'/books/101',is_dir:false,size:20}]})}
  if(path.endsWith('/operations/submit')){submits++;expect(route.request().postDataJSON()).toMatchObject({action:'RENAME',paths:['/books/101'],newName:'新名称.txt'});return route.fulfill({json:{items:[{path:'/books/101',completed:true,reason:null,destination:'/books/101',name:'新名称.txt'}]}})}
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=cloud&path=/books')
 await page.getByRole('button',{name:'文件操作：测试.txt',exact:true}).click();await page.locator('.v-list-item').filter({hasText:'重命名'}).click()
 await page.getByLabel('新文件名',{exact:true}).fill('新名称.txt');await page.getByRole('dialog').getByRole('button',{name:'重命名',exact:true}).click()
 await expect(page.getByRole('dialog')).toHaveCount(0);await expect(page.getByRole('button',{name:'文件操作：新名称.txt',exact:true})).toBeVisible()
 expect(browses).toBe(1);expect(submits).toBe(1)
})

test('实际删除期间保持禁止取消及重复提交',async({page})=>{
 let release!:()=>void,executions=0;const gate=new Promise<void>(resolve=>release=resolve)
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),async route=>{
  const path=new URL(route.request().url()).pathname
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'测试存储',providerType:'LOCAL',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse'))return route.fulfill({json:executions?[]:[{name:'测试.txt',path:'/books/101',is_dir:false,size:20}]})
  if(path.endsWith('/operations/submit')){executions++;await gate;return route.fulfill({json:{items:[{path:'/books/101',completed:true,reason:null}]}})}
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=local&path=/books')
 await page.getByRole('button',{name:'文件操作：测试.txt',exact:true}).click()
 await page.locator('.v-list-item').filter({hasText:'删除源文件'}).click()
 const dialog=page.getByRole('dialog');await dialog.getByRole('button',{name:'删除',exact:true}).click()
 await expect.poll(()=>executions).toBe(1)
 await expect(dialog.getByRole('button',{name:'取消',exact:true})).toBeDisabled()
 await expect(dialog.getByRole('button',{name:'关闭',exact:true})).toBeDisabled()
 await page.keyboard.press('Escape');await expect(dialog).toBeVisible()
 release();await expect(dialog).toHaveCount(0);await expect(page.getByRole('checkbox',{name:'选择测试.txt',exact:true})).toHaveCount(0);expect(executions).toBe(1)
})

test('删除提交结果未知时保留提示，不允许原按钮重复执行',async({page})=>{
 let submitted=0
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const path=new URL(route.request().url()).pathname
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'测试存储',providerType:'LOCAL',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse'))return route.fulfill({json:[{name:'测试.txt',path:'/books/101',is_dir:false,size:20}]})
  if(path.endsWith('/operations/submit')){submitted++;return route.fulfill({status:504,json:{}})}
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=local&path=/books')
 await page.getByRole('button',{name:'文件操作：测试.txt',exact:true}).click()
 await page.locator('.v-list-item').filter({hasText:'删除源文件'}).click()
 const dialog=page.getByRole('dialog');await dialog.getByRole('button',{name:'删除',exact:true}).click()
 await expect(dialog).toContainText('未确认操作结果')
 await expect(dialog.getByRole('button',{name:'删除',exact:true})).toBeDisabled()
 await expect(dialog.getByRole('button',{name:'取消',exact:true})).toBeEnabled();expect(submitted).toBe(1)
})

test('ID型地址的删除确认与重命名使用文件名，请求仍使用原地址',async({page})=>{
 const path='/3464953628492564252/3502463824785573727',name='云端甲.txt'
 const previews:Record<string,unknown>[]=[];let executes=0
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const request=route.request(),url=new URL(request.url())
  if(url.pathname==='/api/storage-nodes')return route.fulfill({json:[{id:'cloud',name:'云盘测试',providerType:'CLOUD115',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(url.pathname.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(url.pathname.endsWith('/browse'))return route.fulfill({json:[{name,path,sourcePath:path,is_dir:false,size:20}]})
  if(url.pathname.endsWith('/operations/submit')){
   const body=request.postDataJSON();previews.push(body)
   return route.fulfill({json:{items:[{path,completed:false,destination:null,name:null,reason:'同名文件已存在，不能覆盖'}]}})
  }
  if(url.pathname.endsWith('/operations/execute')){executes++;return route.abort()}
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=cloud&path=/3464953628492564252')
 await page.getByRole('button',{name:'文件操作：'+name,exact:true}).click()
 await page.getByRole('listitem').filter({hasText:'删除源文件'}).click()
 const dialog=page.getByRole('dialog')
 await expect(dialog).toContainText('确认要删除源文件「云端甲.txt」吗？')
 await expect(dialog.getByRole('button',{name:'删除',exact:true})).toBeEnabled()
 expect(previews).toEqual([]);await expect(dialog).not.toContainText('3502463824785573727')
 await dialog.getByRole('button',{name:'取消',exact:true}).click()
 await page.getByRole('button',{name:'文件操作：'+name,exact:true}).click()
 await page.getByRole('listitem').filter({hasText:'重命名'}).click()
 await expect(dialog.getByLabel('新文件名',{exact:true})).toHaveValue(name)
 await expect(dialog.getByRole('button',{name:'重命名',exact:true})).toBeDisabled()
 await dialog.getByLabel('新文件名',{exact:true}).fill('新名称.txt')
 await dialog.getByRole('button',{name:'重命名',exact:true}).click()
 await expect(dialog).toContainText('同名文件已存在，不能覆盖')
 expect(previews[0]).toMatchObject({paths:[path],newName:'新名称.txt',action:'RENAME'});expect(executes).toBe(0)
})

test('ID型地址的批量受阻和失败结果保留文件名，不依赖刷新后的目录',async({page})=>{
 const paths=['/books/3502463824785573727','/books/3502463824785573728'],names=['云端甲.txt','云端乙.txt']
 let executed=false
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const request=route.request(),url=new URL(request.url())
  if(url.pathname==='/api/storage-nodes')return route.fulfill({json:[{id:'cloud',name:'云盘测试',providerType:'CLOUD115',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(url.pathname.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(url.pathname.endsWith('/browse'))return route.fulfill({json:executed?[]:names.map((name,i)=>({name,path:paths[i],is_dir:false,size:20}))})
  if(url.pathname.endsWith('/operations/submit')){
   expect(request.postDataJSON()).toMatchObject({storageNodeId:'cloud',directory:'/books',paths,action:'DELETE'});executed=true
   return route.fulfill({json:{items:paths.map((path,i)=>({path,completed:false,reason:i===1?'文件被引用，不能删除':'文件已变化，未删除'}))}})
  }
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=cloud&path=/books')
 for(const name of names)await page.getByRole('checkbox',{name:'选择'+name,exact:true}).check()
 await page.getByRole('button',{name:'删除所选（2）',exact:true}).click()
 const dialog=page.getByRole('dialog')
 for(const name of names)await expect(dialog).toContainText(name)
 await dialog.getByRole('button',{name:'删除',exact:true}).click()
 await expect(dialog).toContainText('已完成 0 / 2 个文件。');await expect(dialog).toContainText('文件被引用，不能删除')
 await expect(page.getByRole('checkbox',{name:'选择云端甲.txt',exact:true})).toBeChecked()
 for(const name of names)await expect(dialog).toContainText(name)
 await expect(dialog).not.toContainText('3502463824785573727');await expect(dialog).not.toContainText('3502463824785573728')
})
test('删除部分失败直接移除成功行，保留失败选择且不自动刷新',async({page})=>{
 let browses=0,submitted=0
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const path=new URL(route.request().url()).pathname
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'隔离存储',providerType:'LOCAL',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse')){browses++;return route.fulfill({json:['甲.txt','乙.txt'].map(name=>({name,path:'/books/'+name,is_dir:false,size:20}))})}
  if(path.endsWith('/operations/submit')){submitted++;return route.fulfill({json:{items:[{path:'/books/甲.txt',completed:true,reason:null},{path:'/books/乙.txt',completed:false,reason:'文件已变化，未删除'}]}})}
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=local&path=/books')
 for(const name of ['甲.txt','乙.txt'])await page.getByRole('checkbox',{name:'选择'+name,exact:true}).check()
 await page.getByRole('button',{name:'删除所选（2）',exact:true}).click();await page.getByRole('dialog').getByRole('button',{name:'删除',exact:true}).click()
 await expect(page.getByRole('dialog')).toContainText('已完成 1 / 2 个文件。')
 await page.getByRole('dialog').getByRole('button',{name:'关闭',exact:true}).last().click()
 await expect(page.getByRole('checkbox',{name:'选择甲.txt',exact:true})).toHaveCount(0)
 await expect(page.getByRole('checkbox',{name:'选择乙.txt',exact:true})).toBeChecked()
 expect(browses).toBe(1);expect(submitted).toBe(1)
})

test('结果未知仅后台刷新，失败保留原列表；重试只读目录不重做操作',async({page})=>{
 let browses=0,submitted=0
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const path=new URL(route.request().url()).pathname
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'隔离存储',providerType:'LOCAL',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse')){browses++;return browses===2?route.fulfill({status:503,json:{}}):route.fulfill({json:browses===1?[{name:'测试.txt',path:'/books/101',is_dir:false,size:20}]:[]})}
  if(path.endsWith('/operations/submit')){submitted++;return route.fulfill({status:504,json:{}})}
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=local&path=/books')
 await page.getByRole('button',{name:'文件操作：测试.txt',exact:true}).click();await page.locator('.v-list-item').filter({hasText:'删除源文件'}).click()
 await page.getByRole('dialog').getByRole('button',{name:'删除',exact:true}).click();await expect(page.getByRole('dialog')).toContainText('未确认操作结果')
 await page.getByRole('dialog').getByRole('button',{name:'取消',exact:true}).click()
 await expect(page.getByRole('checkbox',{name:'选择测试.txt',exact:true})).toBeVisible()
 await expect(page.getByRole('alert').filter({hasText:'目录未能更新，请刷新核对文件状态。'})).toBeVisible()
 await page.getByRole('button',{name:'重试刷新目录',exact:true}).click()
 await expect(page.getByRole('checkbox',{name:'选择测试.txt',exact:true})).toHaveCount(0)
 expect(submitted).toBe(1);expect(browses).toBe(3)
})

for(const width of [320,1440])test(`独立识别只读取选中文件，不创建整理任务 ${width}`,async({page})=>{
 const writes:{path:string;body:unknown}[]=[];let responseMode:'failure'|'legacy'|'empty'|'success'='failure'
 const errors:string[]=[];page.on('pageerror',error=>errors.push(error.message))
 await page.setViewportSize({width,height:950});await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const req=route.request(),path=new URL(req.url()).pathname
  if(req.method()!=='GET'){
   writes.push({path,body:req.postDataJSON()})
   if(path==='/api/files/recognition'){
    const file={path:'/books/甲.txt',format:'TXT',title:'合成书名',author:null,contentHash:'fixture',steps:['文件名规则识别完成'],size:20,mediaType:'BOOK'}
    if(responseMode==='failure')return route.fulfill({status:400,json:{message:'文件暂不可读'}})
    if(responseMode==='legacy')return route.fulfill({json:file})
    if(responseMode==='empty')return route.fulfill({json:{}})
    return route.fulfill({json:{file,metadata:{candidates:[],warnings:[]}}})
   }
   return route.abort()
  }
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'隔离只读存储',providerType:'LOCAL',isReadonly:true,isMaintaining:false}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse'))return route.fulfill({json:[{name:'甲.txt',path:'/books/甲.txt',is_dir:false,size:20}]})
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=local&path=/books')
 await page.getByRole('button',{name:'文件操作：甲.txt',exact:true}).click();await page.getByText('识别',{exact:true}).click()
 const dialog=page.getByRole('dialog');await expect(dialog.getByRole('alert')).toContainText('文件暂不可读')
 for(const mode of ['legacy','empty'] as const){
  responseMode=mode;await dialog.getByRole('button',{name:'重试',exact:true}).click()
  await expect(dialog.getByRole('alert')).toContainText('识别服务返回的数据不完整')
  await expect(dialog).toContainText('甲.txt')
 }
 responseMode='success';await dialog.getByRole('button',{name:'重试',exact:true}).click()
 await expect(dialog).toContainText('合成书名');await expect(dialog).toContainText('未识别')
 await expect(dialog).toContainText('暂未找到匹配资料');await expect(dialog).not.toContainText('文件名规则识别完成')
 expect(errors).toEqual([])
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
 await page.screenshot({path:`../data/acceptance-20261022/recognition-${width}.png`,animations:'disabled'})
 await dialog.locator('.v-card-actions').getByRole('button',{name:'关闭',exact:true}).click();await expect(dialog).toHaveCount(0)
 expect(writes).toEqual(Array.from({length:4},()=>({path:'/api/files/recognition',body:{storageNodeId:'local',path:'/books/甲.txt'}})))
})
for(const width of [320,390,1440])test(`深层长目录不横滚，省略菜单能跳转，完整路径可地址栏直输 ${width}`,async({page})=>{
 const directory='/图书资料'.repeat(9)+'/一个非常长的当前目录名称'.repeat(2),requests:string[]=[]
 await page.setViewportSize({width,height:950})
 await page.routeWebSocket('**/ws',s=>s.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),r=>{const u=new URL(r.request().url())
  if(u.pathname==='/api/storage-nodes')return r.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isMaintaining:false}]})
  if(u.pathname.endsWith('/default-policy'))return r.fulfill({json:{inputFormats:['TXT']}})
  if(u.pathname.endsWith('/browse')){requests.push(u.searchParams.get('path')!);return r.fulfill({json:[]})}
  return r.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=local&path='+encodeURIComponent(directory))
 const path=page.getByRole('navigation',{name:'路径',exact:true})
 await expect(path.locator('[aria-current="location"]')).toHaveAttribute('title',directory)
 expect(await path.evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
 await path.getByRole('button',{name:'选择上级目录',exact:true}).focus();await page.keyboard.press('Enter')
 const ancestor=page.getByRole('listitem').filter({has:page.locator('.v-list-item-subtitle').getByText('/图书资料/图书资料',{exact:true})})
 await expect(ancestor).toBeVisible()
 await page.screenshot({path:`../data/acceptance-20261021/directory-menu-${width}.png`,animations:'disabled'})
 await ancestor.click();await expect.poll(()=>requests.at(-1)).toBe('/图书资料/图书资料')
 // 已确认行为：面包屑保持逐级可点，完整路径直接点地址栏空白处输入，不再有独立铅笔按钮。
 await expect(page.getByRole('button',{name:'编辑路径',exact:true})).toHaveCount(0)
 const input=page.locator('.path-form input')
 await input.fill(directory)
 await input.press('Enter')
 await expect.poll(()=>requests.at(-1)).toBe(directory)
 await page.screenshot({path:`../data/acceptance-20261021/directory-${width}.png`,animations:'disabled'})
})
test('窄屏深层目录树保留可点击名称，不被层层缩进撑出横向滚动',async({page})=>{
 const label=(depth:number)=>`第${depth}层很长的目录名称用于测试省略`
 await page.setViewportSize({width:320,height:950});await page.routeWebSocket('**/ws',s=>s.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),r=>{const u=new URL(r.request().url())
  if(u.pathname==='/api/storage-nodes')return r.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isMaintaining:false}]})
  if(u.pathname.endsWith('/default-policy'))return r.fulfill({json:{inputFormats:['TXT']}})
  if(u.pathname.endsWith('/browse')){const p=u.searchParams.get('path')??'/',depth=p.split('/').filter(Boolean).length;return r.fulfill({json:depth<8?[{name:label(depth+1),path:(p==='/'?'':p)+'/'+label(depth+1),is_dir:true}]:[]})}
  return r.fulfill({json:[]})
 })
 await page.goto('/workshop/files');await page.getByRole('button',{name:'目录树',exact:true}).click()
 const tree=page.getByRole('complementary',{name:'目录树',exact:true})
 await tree.getByRole('button',{name:'展开或收起根目录',exact:true}).click()
 for(let depth=1;depth<=7;depth++)await tree.getByRole('button',{name:'展开或收起'+label(depth),exact:true}).click()
 const last=tree.getByRole('button',{name:label(8),exact:true});await last.scrollIntoViewIfNeeded()
 expect(await tree.evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
 await expect(last).toBeVisible();expect((await last.boundingBox())!.width).toBeGreaterThan(90)
 await page.screenshot({path:'../data/acceptance-20261021/directory-tree-320.png',animations:'disabled'})
 await last.click();await expect.poll(()=>new URL(page.url()).searchParams.get('path')).toContain(label(8))
})
test('整理配置失败不阻断文件浏览，未取得格式前不允许整理',async({page})=>{
 let broken=true
 await page.routeWebSocket('**/ws',s=>s.close());await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),r=>{
  const p=new URL(r.request().url()).pathname
  if(p==='/api/storage-nodes')return r.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isMaintaining:false}]})
  if(p.endsWith('/default-policy'))return broken?r.fulfill({status:503,json:{}}):r.fulfill({json:{inputFormats:['TXT']}})
  if(p.endsWith('/browse'))return r.fulfill({json:[{name:'可浏览目录',path:'/books',is_dir:true}]})
  return r.fulfill({json:{}})
 })
 await page.goto('/workshop/files');await expect(page.getByRole('button',{name:'可浏览目录',exact:true})).toBeVisible()
 await expect(page.getByRole('button',{name:'整理当前目录',exact:true})).toBeDisabled()
 const warning=page.getByRole('alert').filter({hasText:'整理配置暂不可用，仍可浏览文件；恢复后才能发起整理。'})
 await expect(warning).toBeVisible();broken=false;await warning.getByRole('button',{name:'重试',exact:true}).click()
 await expect(page.getByRole('button',{name:'整理当前目录',exact:true})).toBeEnabled();await expect(warning).toHaveCount(0)
})
test('存储返回越界修改时间不使文件管理整页崩溃',async({page})=>{
 const errors:string[]=[];page.on('pageerror',e=>errors.push(e.message))
 await page.routeWebSocket('**/ws',s=>s.close());await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),r=>{const p=new URL(r.request().url()).pathname
  if(p==='/api/storage-nodes')return r.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isMaintaining:false}]})
  if(p.endsWith('/default-policy'))return r.fulfill({json:{inputFormats:['TXT']}})
  if(p.endsWith('/browse'))return r.fulfill({json:[{name:'正常正文.txt',path:'/正常正文.txt',is_dir:false,modifiedAt:9e15}]})
  return r.fulfill({json:[]})
 })
 await page.goto('/workshop/files');await expect(page.getByRole('button',{name:'查看文件详情：正常正文.txt',exact:true})).toBeVisible();expect(errors).toEqual([])
})
test('文件管理初始化晚返回不能把已离开的用户拉回文件页',async({page})=>{
 let release!:()=>void;const gate=new Promise<void>(r=>release=r)
 await page.routeWebSocket('**/ws',s=>s.close());await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),async r=>{const p=new URL(r.request().url()).pathname
  if(p==='/api/storage-nodes'){await gate;return r.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isMaintaining:false,isReadonly:false,connectionConfig:{},credentialStates:{}}]})}
  if(p.endsWith('/default-policy'))return r.fulfill({json:{inputFormats:['TXT']}})
  if(p.endsWith('/browse'))return r.fulfill({json:[]})
  if(p==='/api/settings/resource-location'){const selection={storageNodeId:'local',path:'/resources',overridden:false};return r.fulfill({json:{current:selection,deploymentDefault:selection}})}
  return r.fulfill({json:[]})
 })
 await page.goto('/workshop/files');await page.getByRole('link',{name:'配置存储连接',exact:true}).click()
 // Vite loads the settings route lazily; keep the storage response gated until navigation finishes.
 await expect(page).toHaveURL(/\/settings\/storage/,{timeout:15000});release();await page.waitForLoadState('networkidle')
 await expect(page).toHaveURL(/\/settings\/storage/)
})
test('文件管理只提交显式选择，进入原整理配置并保留返回目录',async({page})=>{
 const writes:any[]=[],browse:string[]=[]
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const req=route.request(),url=new URL(req.url()),path=url.pathname
  if(!path.startsWith('/api/'))return route.continue()
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isMaintaining:false}]})
  if(path.endsWith('/browse')){const folder=url.searchParams.get('path')!;browse.push(folder);return route.fulfill({json:folder==='/'?[{name:'图书',path:'/books',is_dir:true}]:[{name:'甲.txt',path:'/books/甲.txt',is_dir:false,size:1200,modifiedAt:1000},{name:'乙.epub',path:'/books/乙.epub',is_dir:false,size:3300},{name:'不支持.zip',path:'/books/不支持.zip',is_dir:false},{name:'子目录',path:'/books/sub',is_dir:true}]})}
  if(path.endsWith('/default-policy'))return route.fulfill({json:{retries:3,exhausted:'continue',capabilities:{'analysis.ai':false},inputFormats:['TXT','EPUB']}})
  if(path.endsWith('/capabilities')||path==='/api/scrape/sources')return route.fulfill({json:[]})
  // 2026-11-16：输出位置改为只从目标库内容目录派生；夹具库与入口 outputNode/outputPath 对齐。
  if(path==='/api/libraries')return route.fulfill({json:[{id:'lib-local',name:'本地书库',allowedMediaTypes:[],settings:{},metadataRetention:'LONG_TERM',formalMetadataNodeId:null,formalMetadataRoot:null,localMetadataRoot:'/tmp/m',contentDirectoryId:'d1',contentStorageNodeId:'local',contentRoot:'/out',displayOrder:0,isDefault:true}]})
  if(path.endsWith('/novel-organizer/start')){writes.push(req.postDataJSON());return route.fulfill({json:{jobId:'job',runId:'run',status:'QUEUED',warnings:[]}})}
  if(path==='/api/processing-records')return route.fulfill({json:{items:[],total:0}})
  return route.fulfill({json:{}})
 })
 await page.goto('/workshop/files?outputNode=local&outputPath=/out');await page.getByRole('button',{name:'图书',exact:true}).click();await expect.poll(()=>new URL(page.url()).searchParams.get('path')).toBe('/books')
 await page.goBack();await expect(page.getByRole('button',{name:'图书',exact:true})).toBeVisible()
 await page.goForward();await expect(page.getByRole('checkbox',{name:'选择甲.txt',exact:true})).toBeVisible()
 await expect(page.getByRole('checkbox',{name:'选择不支持.zip',exact:true})).toBeVisible()
 await page.getByRole('checkbox',{name:'选择不支持.zip',exact:true}).check()
 await expect(page.getByRole('button',{name:'整理所选（1）',exact:true})).toBeDisabled()
 await page.getByRole('checkbox',{name:'选择不支持.zip',exact:true}).uncheck()
 await expect(page.getByRole('checkbox',{name:'选择子目录',exact:true})).toHaveCount(0)
 await page.getByRole('checkbox',{name:'选择甲.txt',exact:true}).check()
 await page.getByRole('checkbox',{name:'选择乙.epub',exact:true}).check()
 await page.getByRole('textbox',{name:'筛选当前目录',exact:true}).fill('甲')
 await expect(page.getByRole('button',{name:'整理所选（2）',exact:true})).toBeEnabled()
 await page.getByRole('button',{name:'整理所选（2）',exact:true}).click()
 await expect(page.getByText('仅整理以下2个文件，不包含其他同级文件或子目录。',{exact:true})).toBeVisible()
 await expect(page.locator('.file-selection-summary')).toContainText('甲.txt');await expect(page.locator('.file-selection-summary')).toContainText('乙.epub')
 await expect(page.getByTestId('organizer-input')).toHaveCount(0)
 await expect(page.locator('.watch-panel')).toHaveCount(0)
 await page.reload();await expect(page.locator('.file-selection-summary')).toContainText('乙.epub')
 await page.getByRole('button',{name:'开始整理',exact:true}).click()
 await expect.poll(()=>writes.length).toBe(1)
 expect(writes[0]).toMatchObject({input:{storageNodeId:'local',path:'/books'},selectedPaths:['/books/甲.txt','/books/乙.epub']})
 await expect.poll(()=>new URL(new URL(page.url()).searchParams.get('returnTo')!,'http://local').searchParams.get('path')).toBe('/books')
 expect(browse).toEqual(['/','/books','/','/books','/books'])
})

test('网盘整理确认显示文件名并保持提交路径为远端编号',async({page})=>{
 const writes:any[]=[],browse:string[]=[]
 const outputPath='/123456789'
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const req=route.request(),url=new URL(req.url()),path=url.pathname
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'cloud',name:'网盘测试',providerType:'CLOUD115',isMaintaining:false}]})
  if(path.endsWith('/browse')){
   const directory=url.searchParams.get('path')!
   browse.push(directory)
   return route.fulfill({json:directory===outputPath
     ?{entries:[],breadcrumbs:[{name:'整理成品',path:outputPath}]}
     :{entries:[{name:'真实书名.txt',path:'/987654321',is_dir:false,size:1200}],breadcrumbs:[]}})
  }
  if(path.endsWith('/default-policy'))return route.fulfill({json:{retries:3,exhausted:'continue',inputFormats:['TXT'],capabilities:{'analysis.ai':false}}})
  if(path.endsWith('/capabilities')||path==='/api/scrape/sources')return route.fulfill({json:[]})
  // 网盘入口同样要求目标库：夹具库内容目录指向网盘节点，保持远端编号路径提交语义。
  if(path==='/api/libraries')return route.fulfill({json:[{id:'lib-cloud',name:'网盘书库',allowedMediaTypes:[],settings:{},metadataRetention:'LONG_TERM',formalMetadataNodeId:null,formalMetadataRoot:null,localMetadataRoot:'/tmp/m',contentDirectoryId:'d2',contentStorageNodeId:'cloud',contentRoot:outputPath,displayOrder:0,isDefault:true}]})
  if(path.endsWith('/novel-organizer/start')){writes.push(req.postDataJSON());return route.fulfill({json:{jobId:'job',runId:'run',status:'QUEUED',warnings:[]}})}
  return route.fulfill({json:{}})
 })
 await page.goto(`/workshop/files?node=cloud&path=/&outputNode=cloud&outputPath=${outputPath}`)
 await page.getByRole('checkbox',{name:'选择真实书名.txt',exact:true}).check()
 await page.getByRole('button',{name:'整理所选（1）',exact:true}).click()
 await expect(page.locator('.file-selection-summary')).toContainText('真实书名.txt')
 await expect(page.locator('.file-selection-summary')).not.toContainText('987654321')
 await page.reload()
 await expect(page.locator('.file-selection-summary')).toContainText('真实书名.txt')
 await expect(page.getByText('/整理成品',{exact:true})).toBeVisible()
 await page.getByRole('button',{name:'开始整理',exact:true}).click()
 await expect.poll(()=>writes.length).toBe(1)
 expect(writes[0]).toMatchObject({selectedPaths:['/987654321'],output:{storageNodeId:'cloud',path:outputPath}})
 expect(browse.filter(directory=>directory!==outputPath)).toEqual(['/','/'])
 expect(browse).toContain(outputPath)
})

test('文件管理宽窄布局、目录树与切换清空选择，读取失败不显示空目录',async({page})=>{
 let failing=false
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const url=new URL(route.request().url()),path=url.pathname
  if(!path.startsWith('/api/'))return route.continue()
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isMaintaining:false}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse'))return failing?route.fulfill({status:503,json:{}}):route.fulfill({json:url.searchParams.get('path')==='/'?[{name:'books',path:'/books',is_dir:true}]:[{name:'很长的图书文件名'.repeat(8)+'.txt',path:'/books/a.txt',is_dir:false,size:1200}]})
  return route.fulfill({json:{}})
 })
 await page.goto('/workshop/files?node=local&path=/books')
 await page.getByRole('checkbox',{name:'选择'+('很长的图书文件名'.repeat(8)+'.txt'),exact:true}).check()
 await page.getByRole('button',{name:'目录树',exact:true}).click()
 await page.getByRole('button',{name:'展开或收起根目录',exact:true}).click()
 await expect(page.getByLabel('目录树',{exact:true}).getByRole('button',{name:'books',exact:true})).toBeVisible()
 for(const [mode,width] of [['light',1440],['dark',390]] as const){
  await page.setViewportSize({width,height:900});await page.evaluate(value=>localStorage.setItem('theme',value),mode);await page.reload()
  await expect(page.getByRole('button',{name:'整理所选（0）',exact:true})).toBeDisabled()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  if(width===390){
   await expect(page.locator('.compact-file-meta')).toContainText('1.2 KB')
   await page.getByRole('button',{name:'查看文件详情：'+('很长的图书文件名'.repeat(8)+'.txt'),exact:true}).click()
   const dialog=page.getByRole('dialog')
   await expect(dialog).toContainText('/books/a.txt')
   await expect(dialog).toContainText('很长的图书文件名'.repeat(8)+'.txt')
   await page.screenshot({path:'/tmp/cms-ui-batch-file-details-dark.png',animations:'disabled'})
   await dialog.getByRole('button',{name:'关闭',exact:true}).click()
  }
  await page.screenshot({path:`/tmp/cms-files-${mode}.png`,animations:'disabled'})
 }
 failing=true;await page.getByRole('button',{name:'刷新',exact:true}).click()
 await expect(page.getByRole('alert').filter({hasText:'目录无法读取，请检查路径、存储连接及访问权限。'})).toBeVisible()
 await expect(page.getByText('此目录为空。',{exact:true})).toHaveCount(0)
})

test('失效选择静默忽略，退回文件管理且不显示过期红条',async({page})=>{
 await page.routeWebSocket('**/ws',s=>s.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>new URL(route.request().url()).pathname.startsWith('/api/')?route.fulfill({json:[]}):route.continue())
 await page.goto('/workshop/organize?selection=missing')
 await expect(page).toHaveURL(/\/workshop\/files/)
 await expect(page).not.toHaveURL(/selection=missing/)
 await expect(page.getByRole('alert').filter({hasText:'本次文件选择已失效'})).toHaveCount(0)
 await expect(page.getByRole('button',{name:'开始整理',exact:true})).toHaveCount(0)
})

test('大目录短路只报条目数，不渲染列表也不误报空目录',async({page})=>{
 await page.routeWebSocket('**/ws',s=>s.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 const notice='115 目录约有 57342 项，超过单次浏览上限 10000，未加载文件列表'
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const path=new URL(route.request().url()).pathname
  if(path==='/api/storage-nodes')return route.fulfill({json:[{id:'cloud',name:'115测试',providerType:'CLOUD115',isReadonly:false,isMaintaining:false,sourceFileOperationsSupported:true}]})
  if(path.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(path.endsWith('/browse'))return route.fulfill({json:{entries:[],breadcrumbs:[{path:'/小说合集',name:'小说合集'}],notice}})
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=cloud&path=/小说合集')
 await expect(page.getByTestId('browse-notice')).toBeVisible()
 await expect(page.getByTestId('browse-notice')).toContainText('57342')
 await expect(page.getByTestId('browse-notice')).toContainText('未加载文件列表')
 await expect(page.getByText('此目录为空。',{exact:true})).toHaveCount(0)
 await expect(page.getByText('小说合集').first()).toBeVisible()
})

test('确认不存在的记忆目录静默回退根目录，其余读取错误保留目录并显示真实原因',async({page})=>{
 await page.routeWebSocket('**/ws',s=>s.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
  const u=new URL(route.request().url()),p=u.pathname
  if(p==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isReadonly:false,isMaintaining:false}]})
  if(p.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(p.endsWith('/browse')){
   const dir=u.searchParams.get('path')??'/'
   // A05：只有后端明确「目录不存在」才允许回退；权限/限流保留原目录。
   if(dir==='/deleted-old-dir')return route.fulfill({status:404,json:{code:'STORAGE_NOT_FOUND',message:'存储文件或目录不存在'}})
   if(dir==='/forbidden-dir')return route.fulfill({status:409,json:{code:'STORAGE_AUTH_REQUIRED',message:'该目录需要重新授权后才能读取'}})
   if(dir==='/busy-dir')return route.fulfill({status:429,json:{code:'STORAGE_RATE_LIMITED',message:'存储服务限流，请约 30 秒后重试'}})
   return route.fulfill({json:[{name:'根目录示例.txt',path:'/根目录示例.txt',is_dir:false,size:128}]})
  }
  return route.fulfill({json:[]})
 })
 await page.addInitScript(()=>{localStorage.setItem('umcms.files.location.v1',JSON.stringify({nodeId:'local',path:'/deleted-old-dir'}))})
 await page.goto('/workshop/files')
 await expect(page).toHaveURL(/path=(?:%2F|\/)$/)
 await expect(page.getByText('根目录示例.txt',{exact:true})).toBeVisible()
 await expect(page.getByRole('alert')).toHaveCount(0)

 // 显式无效路径：保留用户输入的目录，如实显示后端原因。
 await page.goto('/workshop/files?node=local&path=/forbidden-dir')
 await expect(page.getByTestId('file-manager-error')).toContainText('该目录需要重新授权后才能读取')
 await expect(page).toHaveURL(/path=(?:%2F|\/)forbidden-dir/)
 // 重试仍停在该目录，可继续处理，不会被静默带回根目录。
 await page.getByTestId('file-manager-error').getByRole('button',{name:'重试'}).click()
 await expect(page.getByTestId('file-manager-error')).toContainText('该目录需要重新授权后才能读取')
 await expect(page).toHaveURL(/path=(?:%2F|\/)forbidden-dir/)

 // 限流同样保留目录并给出具体原因。
 await page.goto('/workshop/files?node=local&path=/busy-dir')
 await expect(page.getByTestId('file-manager-error')).toContainText('限流')
 await expect(page).toHaveURL(/path=(?:%2F|\/)busy-dir/)
})
