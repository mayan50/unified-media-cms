import {test,expect,type Page} from '@playwright/test'
async function files(page:Page,directory:string){
 const requests:string[]=[],errors:string[]=[]
 page.on('pageerror',error=>errors.push(error.message))
 await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route('**/api/**',route=>{
  const url=new URL(route.request().url())
  if(url.pathname==='/api/storage-nodes')return route.fulfill({json:[{id:'local',name:'本地测试',providerType:'LOCAL',isMaintaining:false}]})
  if(url.pathname.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(url.pathname.endsWith('/browse')){requests.push(url.searchParams.get('path')!);return route.fulfill({json:[]})}
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?'+new URLSearchParams({node:'local',path:directory}))
 const nav=page.getByRole('navigation',{name:'路径',exact:true})
 await expect(nav.locator('[aria-current="location"]')).toHaveAttribute('title',directory)
 return {nav,requests,errors}
}


for(const width of [320,390,1280,1920])test('当前目录优先，所有折叠上级可跳转 '+width,async({page})=>{
  const directory='/Users/my/Documents/Project/Java/unified-media-cms/backend/media-storage/ORIGINAL_SOURCE'
  await page.setViewportSize({width,height:900})
  const {nav,requests,errors}=await files(page,directory)
  const current=nav.locator('.current-crumb')
  await expect(current).toHaveText('ORIGINAL_SOURCE')
  await expect.poll(()=>current.evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
  expect(await nav.evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  expect(await nav.evaluate(el=>getComputedStyle(el).flexWrap)).toBe('nowrap')
  const more=nav.getByRole('button',{name:'选择上级目录',exact:true})
  if(await more.count()){
    await more.click();const menu=page.locator('.ancestor-menu')
    await expect(menu).toBeVisible()
    await menu.getByRole('listitem').filter({hasText:'/Users'}).first().click()
    await expect.poll(()=>requests.length).toBeGreaterThan(1)
  }
  expect(errors).toEqual([])
})
test('长当前名称只在余下空间内省略，重新变宽恢复祖先',async({page})=>{
  const current='当前名称很长'.repeat(10),directory='/Users/my/Documents/'+current
  await page.setViewportSize({width:390,height:900})
  const {nav}=await files(page,directory)
  await expect(nav.locator('.current-crumb')).toHaveAttribute('title',directory)
  expect(await nav.evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
  await page.setViewportSize({width:1920,height:900})
  await expect(nav.locator('.current-crumb')).toBeVisible()
  await expect(nav.locator('.directory-crumb')).toHaveCount(4)
})
test('短路径与根目录导航保留',async({page})=>{
  await page.setViewportSize({width:1280,height:900})
  const {nav,requests}=await files(page,'/books/author/title')
  await nav.getByRole('button',{name:'author',exact:true}).click()
  await expect.poll(()=>requests.at(-1)).toBe('/books/author')
  await nav.getByRole('button',{name:'根目录',exact:true}).click()
  await expect.poll(()=>requests.at(-1)).toBe('/')
  await expect(nav.locator('[aria-current="location"]')).toHaveText('根目录')
})


for(const width of [390,1280])test('云盘目录显示名称，刷新和同名目录仍使用各自ID '+width,async({page})=>{
 const paths:string[]=[];await page.setViewportSize({width,height:900});await page.routeWebSocket('**/ws',s=>s.close());await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route('**/api/**',route=>{
  const url=new URL(route.request().url())
  if(url.pathname==='/api/storage-nodes')return route.fulfill({json:[{id:'cloud',name:'云盘测试',providerType:'CLOUD115',isReadonly:true,isMaintaining:false}]})
  if(url.pathname.endsWith('/default-policy'))return route.fulfill({json:{inputFormats:['TXT']}})
  if(url.pathname.endsWith('/browse')){
   expect(url.searchParams.get('location')).toBe('true');const path=url.searchParams.get('path')!;paths.push(path)
   const breadcrumbs=path==='/'?[]:path==='/222'?[{path:'/222',name:'Other'}]:[{path:'/111',name:'Other'},...(path==='/111/333'?[{path:'/111/333',name:'临时文件'}]:[])]
   const entries=path==='/'?[{name:'Other',path:'/111',is_dir:true},{name:'Other',path:'/222',is_dir:true}]:path==='/111'?[{name:'临时文件',path:'/111/333',is_dir:true}]:[]
   return route.fulfill({json:{entries,breadcrumbs}})
  }
  return route.fulfill({json:[]})
 })
 await page.goto('/workshop/files?node=cloud&path=/111/333');const nav=page.getByRole('navigation',{name:'路径',exact:true})
 await expect(nav.locator('.current-crumb')).toHaveText('临时文件');await expect(nav).toHaveAttribute('title','/Other/临时文件');await expect(nav).not.toContainText('111')
 await page.reload();await expect(nav.locator('.current-crumb')).toHaveText('临时文件')
 await nav.getByRole('button',{name:'Other',exact:true}).click();await expect.poll(()=>paths.at(-1)).toBe('/111')
 await nav.getByRole('button',{name:'根目录',exact:true}).click();await page.getByRole('button',{name:'Other',exact:true}).nth(1).click();await expect.poll(()=>paths.at(-1)).toBe('/222')
 await expect(nav.locator('.current-crumb')).toHaveText('Other')
})
