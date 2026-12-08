import {installButtonAuditCapture} from './support/button-audit-capture'
installButtonAuditCapture()
import {test,expect} from '@playwright/test'
import {createServer} from 'node:http'
test('真实文件操作：取消、冲突、重命名、单删、批删部分阻止、刷新和窄屏',async({page})=>{
 const directory=process.env.CMS_FILES_DIRECTORY,node=process.env.CMS_FILES_NODE
 if(!directory||!node)throw Error('Requires disposable Spring/PostgreSQL source-file fixture')
 let executes=0,checks=0,browses=0
 page.on('request',request=>{if(/\/api\/files\/operations\/(execute|submit)$/.test(request.url()))executes++;if(request.url().endsWith('/api/files/operations/preview'))checks++;if(/\/api\/storage-nodes\/[^/]+\/browse/.test(request.url()))browses++})
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.goto('/workshop/files?'+new URLSearchParams({node,path:directory}))
 await expect(page.getByRole('checkbox',{name:'选择原件.txt',exact:true})).toBeVisible()
 async function menu(name:string,action:string){await page.getByRole('button',{name:'文件操作：'+name,exact:true}).click();await page.getByText(action,{exact:true}).last().click()}
 await menu('原件.txt','删除源文件');await expect(page.getByRole('dialog').getByRole('button',{name:'删除',exact:true})).toBeEnabled()
 await page.getByRole('button',{name:'取消',exact:true}).click();expect(executes).toBe(0);expect(checks).toBe(0)
 await menu('原件.txt','重命名');await page.getByRole('textbox',{name:'新文件名',exact:true}).fill('冲突.txt')
 await page.getByRole('dialog').getByRole('button',{name:'重命名',exact:true}).click();await expect(page.getByText('同名文件已存在，不能覆盖',{exact:true})).toBeVisible()
 expect(executes).toBe(1)
 await page.getByRole('textbox',{name:'新文件名',exact:true}).fill('新名称.txt')
 const beforeBrowse=browses
 await page.getByRole('dialog').getByRole('button',{name:'重命名',exact:true}).click()
 await expect(page.getByRole('dialog')).toHaveCount(0)
 await expect(page.getByRole('checkbox',{name:'选择新名称.txt',exact:true})).toBeVisible();await expect(page.getByRole('checkbox',{name:'选择原件.txt',exact:true})).toHaveCount(0)
 expect(executes).toBe(2);expect(browses).toBe(beforeBrowse)
 await page.screenshot({path:'/tmp/cms-source-rename-immediate.png',animations:'disabled'})
 await menu('新名称.txt','删除源文件');await page.getByRole('dialog').getByRole('button',{name:'删除',exact:true}).click()
 await expect(page.getByRole('dialog')).toHaveCount(0)
 await expect(page.getByRole('checkbox',{name:'选择新名称.txt',exact:true})).toHaveCount(0)
 await page.setViewportSize({width:390,height:844})
 for(const name of ['待删除甲.txt','待删除乙.bin','成果硬链接.txt'])await page.getByRole('checkbox',{name:'选择'+name,exact:true}).check()
 await expect(page.getByRole('button',{name:'整理所选（3）',exact:true})).toBeDisabled()
 await page.getByRole('button',{name:'删除所选（3）',exact:true}).click()
 await expect(page.getByText('该文件与受管成果共用地址或实体，不能从原件入口修改',{exact:true})).toHaveCount(0)
 await page.screenshot({path:'/tmp/cms-source-operations-confirm-390.png',fullPage:true,animations:'disabled'})
 await page.getByRole('dialog').getByRole('button',{name:'删除',exact:true}).click();await expect(page.getByText('已完成 2 / 3 个文件。',{exact:true})).toBeVisible();await expect(page.getByText('该文件与受管成果共用地址或实体，不能从原件入口修改',{exact:true})).toBeVisible()
 await page.screenshot({path:'/tmp/cms-source-operations-result-390.png',fullPage:true,animations:'disabled'})
 await page.getByRole('dialog').locator('.v-card-actions').getByRole('button',{name:'关闭',exact:true}).click()
 await expect(page.getByRole('checkbox',{name:'选择成果硬链接.txt',exact:true})).toBeChecked()
 await expect(page.getByRole('checkbox',{name:'选择保留.txt',exact:true})).not.toBeChecked()
 await page.reload();await expect(page.getByRole('checkbox',{name:'选择待删除甲.txt',exact:true})).toHaveCount(0)
 await expect(page.getByRole('checkbox',{name:'选择待删除乙.bin',exact:true})).toHaveCount(0)
 await expect(page.getByRole('checkbox',{name:'选择保留.txt',exact:true})).toBeVisible()
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);expect(executes).toBe(4);expect(checks).toBe(0)
})

test('真实模型测试：取消零请求，截断和空回答不能冒充成功，规格预算保留',async({page})=>{
 let calls=0;const budgets:number[]=[]
 const server=createServer((req,res)=>{res.setHeader('Content-Type','application/json')
  if(req.url==='/v1/models'){res.end(JSON.stringify({data:[{id:'thinking-fixture',max_output_tokens:393216}]}));return}
  if(req.url==='/v1/chat/completions'){
   let body='';req.on('data',part=>body+=part);req.on('end',()=>{budgets.push(JSON.parse(body).max_tokens);calls++
    res.end(JSON.stringify({choices:[{message:{content:calls===2?'':'OK',reasoning_content:'fixture-private-reasoning'},finish_reason:calls===1?'length':'stop'}]}))});return
  }res.writeHead(404);res.end('{}')
 });await new Promise<void>(resolve=>server.listen(0,'127.0.0.1',resolve));const address=server.address();if(!address||typeof address==='string')throw Error('fixture address')
 try{
  await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
  await page.goto('/settings/llm');await page.getByRole('button',{name:'添加服务',exact:true}).first().click()
  await page.getByRole('combobox',{name:'服务预设',exact:true}).fill('自定义');await page.getByRole('option',{name:'自定义',exact:true}).click()
  await page.getByRole('textbox',{name:'服务名称',exact:true}).fill('隔离推理探测')
  await page.getByRole('textbox',{name:'接口地址',exact:true}).fill('http://127.0.0.1:'+address.port+'/v1')
  await page.getByRole('button',{name:'刷新模型列表',exact:true}).click();await expect(page.getByText('连接正常，模型列表已更新',{exact:true})).toBeVisible()
  await page.getByRole('combobox',{name:'测试模型',exact:true}).click();await page.getByRole('option',{name:'thinking-fixture',exact:true}).click()
  await page.getByRole('button',{name:'测试回答',exact:true}).click();await page.getByRole('dialog').last().getByRole('button',{name:'取消',exact:true}).click();expect(calls).toBe(0)
  for(const expected of ['回答达到输出上限而被截断，不能判定测试成功；请核对模型容量或推理设置。','模型没有返回最终回答，不能判定测试成功；请核对模型及推理设置。']){
   await page.getByRole('button',{name:'测试回答',exact:true}).click();await page.getByRole('button',{name:'发送测试',exact:true}).click()
   await expect(page.getByText(expected,{exact:true})).toBeVisible();await expect(page.getByText('模型回答： OK',{exact:true})).toHaveCount(0)
   await expect(page.locator('body')).not.toContainText('fixture-private-reasoning')
  }
  await page.setViewportSize({width:390,height:844});await page.screenshot({path:'/tmp/cms-ai-probe-empty-390.png',fullPage:true,animations:'disabled'})
  await page.getByRole('button',{name:'测试回答',exact:true}).click();await page.getByRole('button',{name:'发送测试',exact:true}).click();await expect(page.getByText('模型回答： OK',{exact:true})).toBeVisible()
  expect(budgets).toEqual([32768,32768,32768]);expect(calls).toBe(3)
 }finally{server.closeAllConnections();await new Promise<void>(resolve=>server.close(()=>resolve()))}
})

test('真实多格式下载：实际任务、五种产物、缓存复用与原页PDF限制',async({page})=>{
 test.setTimeout(150000)
 const {readFile,mkdir}=await import('node:fs/promises')
 const evidence='../data/local-preview/evidence/book-formats-20261029'
 await mkdir(evidence,{recursive:true})
 let prepares=0,statuses:string[]=[]
 page.on('request',r=>{if(/\/formats\/[^/]+\/prepare$/.test(r.url()))prepares++;if(/\/formats\/[^/]+\/status/.test(r.url()))statuses.push(r.url())})
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 for(const [asset,version,formats,label] of [
  [process.env.CMS_BOOK_ASSET,process.env.CMS_BOOK_VERSION,['EPUB','TXT','AZW3','MOBI','PDF'],'text'],
  [process.env.CMS_PDF_ASSET,process.env.CMS_PDF_VERSION,['PDF','TXT'],'native-pdf'],
 ] as const){
  if(!asset||!version)throw Error('Requires disposable real book fixtures')
  await page.goto(`/asset/${asset}`)
  // C03/C06：原「版本管理」弹窗收进作品详情「文件与版本」页签，菜单项已去重，直接点页签。
  await page.locator('.tab-btn',{hasText:'文件与版本'}).first().click()
  await expect(page.locator('.version-item.selected')).toBeVisible()
  for(const format of [...formats,formats[0]]){
   await page.locator('.version-item.selected').getByRole('button',{name:/^下载 .+ 的指定格式$/}).click()
   const dialog=page.getByRole('dialog').last(),choice=dialog.getByRole('combobox',{name:'下载格式',exact:true})
   await expect(choice).toBeEnabled();await dialog.locator('.v-select .v-field').click()
   if(label==='native-pdf')await expect(page.getByRole('option',{name:'EPUB',exact:true})).toHaveCount(0)
   if(format===formats[0])await page.screenshot({path:`${evidence}/${label}-formats.png`,animations:'disabled'})
   await page.getByRole('option',{name:format,exact:true}).click()
   const next=page.waitForEvent('download',{timeout:60000});await dialog.getByRole('button',{name:'准备并下载',exact:true}).click()
   const file=await next;expect(file.suggestedFilename()).toMatch(new RegExp('\\.'+format.toLowerCase()+'$'))
   const path=`${evidence}/${label}.${format.toLowerCase()}`;await file.saveAs(path);const bytes=await readFile(path)
   expect(bytes.length).toBeGreaterThan(20)
   if(format==='PDF')expect(bytes.subarray(0,5).toString()).toBe('%PDF-')
   if(format==='EPUB')expect(bytes.subarray(0,2).toString()).toBe('PK')
   if(['MOBI','AZW3'].includes(format))expect(bytes.subarray(60,68).toString()).toBe('BOOKMOBI')
   if(format==='TXT')expect(bytes.toString('utf8')).toContain(label==='text'?'浏览器下载应保留中文':'月亮')
   await dialog.getByRole('button',{name:'关闭',exact:true}).click()
  }
  if(label==='native-pdf')await expect(page.locator('.version-item.selected')).toBeVisible()
  if(label==='native-pdf')await page.screenshot({path:`${evidence}/native-pdf-browser.png`,fullPage:true,animations:'disabled'})
 }
 expect(prepares).toBe(9);expect(statuses.some(url=>url.includes('/formats/PDF/status'))).toBe(true)
 expect(statuses.some(url=>url.includes('/formats/AZW3/status'))).toBe(true)
})
