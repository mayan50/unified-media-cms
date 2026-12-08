import {test,expect,type Page} from '@playwright/test'
const ALIAS='/books/目录别名',TOKEN='folder-token'
const descendants=[{path:ALIAS,name:'百部书架',directory:true},...Array.from({length:5},(_,i)=>({path:ALIAS+'/分类'+i,name:'分类'+i,directory:true})),...Array.from({length:100},(_,i)=>({path:`${ALIAS}/分类${i%5}/作品${i}.txt`,name:`作品${i}.txt`,directory:false,size:100}))]
async function setup(page:Page){
 const state={previews:[] as any[],executes:[] as any[],submits:[] as any[],browses:0,folderCap:true,fileCap:true,readonly:false,maintenance:false,mode:'ready',failExecute:false}
 await page.route('https://fonts.googleapis.com/**',r=>r.abort())
 await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.routeWebSocket('**/ws',s=>s.close())
 await page.route(url=>url.pathname.startsWith('/api/'),async route=>{
  const req=route.request(),url=new URL(req.url()),path=url.pathname
  const json=(body:unknown,status=200)=>route.fulfill({status,contentType:'application/json',body:JSON.stringify(body)})
  if(path==='/api/storage-nodes')return json([{id:'local',name:'源存储',providerType:'LOCAL',isReadonly:state.readonly,isMaintaining:state.maintenance,sourceFileOperationsSupported:state.fileCap,sourceDirectoryOperationsSupported:state.folderCap}])
  if(path.endsWith('/default-policy'))return json({inputFormats:['TXT']})
  if(path.endsWith('/browse')){state.browses++;return json([{name:'百部书架',path:'/books/canonical',sourcePath:ALIAS,is_dir:true},{name:'单本.txt',path:'/books/单本.txt',is_dir:false}])}
  if(path.endsWith('/operations/preview')){
   const body=req.postDataJSON();state.previews.push(body)
   if(state.mode==='slow')await new Promise(resolve=>setTimeout(resolve,800))
   if(state.mode==='error')return json({message:'同名文件夹已存在'},409)
   return json({token:state.mode==='no-token'?'':TOKEN,action:body.action,items:[{path:body.paths[0],name:'百部书架',destination:body.action==='RENAME'?'/books/'+body.newName:null,allowed:state.mode!=='blocked',reason:state.mode==='blocked'?'包含受保护的书库目录':null,directory:true,fileCount:100,directoryCount:6,entries:descendants}]})
  }
  if(path.endsWith('/operations/execute')){state.executes.push(req.postDataJSON());const rename=state.previews.at(-1)?.action==='RENAME';return json({items:[{path:ALIAS,completed:!state.failExecute,reason:state.failExecute?'部分内容删除失败，请刷新核对':null,destination:rename?'/books/'+state.previews.at(-1).newName:null,name:rename?state.previews.at(-1).newName:null}]})}
  if(path.endsWith('/operations/submit')){state.submits.push(req.postDataJSON());return json({items:[{path:'/books/单本.txt',completed:true,name:null,destination:null,reason:null}]})}
  return json([])
 })
 await page.goto('/workshop/files?node=local&path=/books')
 await expect(page.getByRole('button',{name:'文件夹操作：百部书架',exact:true})).toBeVisible()
 return state
}
const action=(page:Page,text:string)=>page.locator('.v-menu.v-overlay--active .v-list-item').filter({has:page.getByText(text,{exact:true})})
async function folderMenu(page:Page){await page.getByRole('button',{name:'文件夹操作：百部书架',exact:true}).click()}
async function operate(page:Page,text:string){await folderMenu(page);await expect(action(page,text)).not.toHaveClass(/v-list-item--disabled/);await action(page,text).click()}
const dialog=(page:Page)=>page.getByRole('dialog')
const confirmDelete=(page:Page)=>dialog(page).getByRole('button',{name:'删除',exact:true})

test('文件夹和文件共用整理、重命名、删除菜单；文件夹名仍供浏览且不新增checkbox',async({page})=>{
 await setup(page)
 await folderMenu(page)
 for(const text of ['整理','重命名','删除文件夹'])await expect(action(page,text)).toBeVisible()
 await expect(action(page,'识别')).toHaveCount(0)
 await page.keyboard.press('Escape')
 await page.getByRole('button',{name:'文件操作：单本.txt',exact:true}).click()
 for(const text of ['整理','重命名','删除源文件','识别'])await expect(action(page,text)).toBeVisible()
 await page.keyboard.press('Escape')
 await expect(page.getByRole('checkbox',{name:'选择百部书架',exact:true})).toHaveCount(0)
 await page.getByRole('button',{name:'百部书架',exact:true}).click()
 await expect.poll(()=>new URL(page.url()).searchParams.get('path')).toBe('/books/canonical')
})

test('100嵌套文件夹只显示普通删除确认；后台核对范围、取消0execute、确认token后刷新父目录和树',async({page})=>{
 const state=await setup(page)
 await page.getByRole('button',{name:'目录树',exact:true}).click()
 await page.getByRole('button',{name:'展开或收起根目录',exact:true}).click()
 await expect(page.getByRole('button',{name:'展开或收起百部书架',exact:true})).toBeVisible()
 await operate(page,'删除文件夹')
 await expect(dialog(page)).toContainText('确认删除文件夹「百部书架」及其中全部内容吗？')
 await expect(page.getByTestId('directory-operation-preview')).toHaveCount(0)
 await expect(dialog(page)).not.toContainText('作品99.txt')
 await expect(dialog(page)).not.toContainText(ALIAS)
 await expect(confirmDelete(page)).toBeEnabled()
 expect(state.previews[0]).toEqual({storageNodeId:'local',directory:'/books',paths:[ALIAS],action:'DELETE',newName:null})
 expect(state.executes).toHaveLength(0)
 await dialog(page).getByRole('button',{name:'取消',exact:true}).click()
 expect(state.executes).toHaveLength(0)
 await operate(page,'删除文件夹')
 await expect(confirmDelete(page)).toBeEnabled()
 const browses=state.browses
 await confirmDelete(page).click()
 await expect.poll(()=>state.executes.length).toBe(1)
 expect(state.executes[0]).toEqual({token:TOKEN})
 expect(state.submits).toHaveLength(0)
 await expect.poll(()=>state.browses).toBeGreaterThan(browses)
 await expect(page.getByRole('button',{name:'展开或收起根目录',exact:true})).toHaveAttribute('aria-expanded','false')
})

test('目录重命名仅有效新名称触发预览；碰撞失败和改名使旧token失效',async({page})=>{
 const state=await setup(page)
 await operate(page,'重命名')
 const input=page.getByLabel('新文件名',{exact:true}),confirm=dialog(page).getByRole('button',{name:'重命名',exact:true})
 await expect(confirm).toBeDisabled()
 expect(state.previews).toHaveLength(0)
 await input.fill('非法/名称')
 await expect(confirm).toBeDisabled()
 expect(state.previews).toHaveLength(0)
 state.mode='error'
 await input.fill('冲突目录')
 await expect(page.getByTestId('directory-operation-preview')).toContainText('同名文件夹已存在')
 await expect(confirm).toBeDisabled()
 expect(state.executes).toHaveLength(0)
 state.mode='ready'
 await input.fill('新书架')
 await expect(confirm).toBeEnabled()
 state.mode='slow'
 await input.fill('最终书架')
 await expect(confirm).toBeDisabled()
 await expect(page.getByTestId('directory-operation-preview')).toContainText('正在检查文件夹')
 await expect(confirm).toBeEnabled()
 expect(state.executes).toHaveLength(0)
 await confirm.click()
 await expect.poll(()=>state.executes.length).toBe(1)
 expect(state.previews.at(-1)).toMatchObject({paths:[ALIAS],newName:'最终书架'})
 expect(state.executes[0]).toEqual({token:TOKEN})
})

test('目录不支持/只读原因可见，文件能力保持独立',async({page})=>{
 const state=await setup(page);state.folderCap=false
 await folderMenu(page)
 await expect(action(page,'重命名')).toHaveClass(/v-list-item--disabled/)
 await expect(page.getByText(/此连接暂不支持安全的文件夹重命名或递归删除/)).toBeVisible()
 await page.keyboard.press('Escape')
 await page.getByRole('button',{name:'文件操作：单本.txt',exact:true}).click()
 await expect(action(page,'重命名')).not.toHaveClass(/v-list-item--disabled/)
 await page.keyboard.press('Escape')
 state.folderCap=true;state.readonly=true
 await folderMenu(page)
 await expect(action(page,'重命名')).toHaveClass(/v-list-item--disabled/)
 await expect(page.locator('.v-menu.v-overlay--active').getByText('此连接只读或正在维护，不能重命名或删除源文件。',{exact:true})).toBeVisible()
 expect(state.previews).toHaveLength(0);expect(state.executes).toHaveLength(0)
})

test('目录空凭证、受保护项和预览失败禁止确认，390预览无横向溢出',async({page})=>{
 await page.setViewportSize({width:390,height:844})
 const state=await setup(page)
 for(const mode of ['no-token','blocked','error']){
  state.mode=mode
  await operate(page,'删除文件夹')
  await expect(page.getByTestId('directory-operation-error')).toContainText(mode==='no-token'?'无有效确认凭证':mode==='blocked'?'包含受保护的书库目录':'同名文件夹已存在')
  await expect(confirmDelete(page)).toBeDisabled()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1)).toBeFalsy()
  await dialog(page).getByRole('button',{name:'取消',exact:true}).click()
 }
 expect(state.executes).toHaveLength(0)
})

test('目录部分失败仍刷新父目录与树，不把失败结果当作无副作用',async({page})=>{
 const state=await setup(page);state.failExecute=true
 await page.getByRole('button',{name:'目录树',exact:true}).click()
 await page.getByRole('button',{name:'展开或收起根目录',exact:true}).click()
 await operate(page,'删除文件夹')
 await expect(confirmDelete(page)).toBeEnabled()
 const browses=state.browses
 await confirmDelete(page).click()
 await expect(dialog(page)).toContainText('部分内容删除失败，请刷新核对')
 await expect.poll(()=>state.browses).toBeGreaterThan(browses)
 await expect(confirmDelete(page)).toBeDisabled()
 await expect(page.getByRole('button',{name:'展开或收起根目录',exact:true})).toHaveAttribute('aria-expanded','false')
})
