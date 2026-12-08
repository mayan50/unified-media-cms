import {libraryApiResponse} from './library-api-fixture'
import { test, expect, type Page } from '@playwright/test'
import type { FileCachePolicy, FileCacheRecord } from '../src/api/types'
test('资料缓存刷新连接与失败重试都保留未保存的开关和时长',async({page})=>{
 let fail=false;const writes:any[]=[]
 await page.routeWebSocket('**/ws',s=>s.close());await page.route('https://fonts.googleapis.com/**',r=>r.abort());await page.route('https://fonts.gstatic.com/**',r=>r.abort())
 await page.route('**/api/**',r=>{const p=new URL(r.request().url()).pathname
  if(p==='/api/settings/cache/metadata'){
   if(r.request().method()==='PUT'){writes.push(r.request().postDataJSON());return r.fulfill({json:{policy:writes.at(-1),connectionStatus:'available'}})}
   return fail?r.fulfill({status:503,json:{}}):r.fulfill({json:{policy:{enabled:true,ttlSeconds:86400},connectionStatus:'available'}})
  }
  if(p==='/api/settings/cache/files')return r.fulfill({json:{enabled:true,maxBytes:1048576,weeklyCleanupEnabled:true}})
  if(p==='/api/cache/metadata')return r.fulfill({json:{connectionStatus:'available',items:[],total:0}})
  return r.fulfill({json:[]})
 })
 await page.goto('/settings/cache?tab=metadata');const panel=page.getByTestId('metadata-cache-settings')
 await panel.getByTestId('metadata-cache-hours').locator('input').fill('2')
 await panel.getByTestId('metadata-cache-enabled').locator('input').uncheck()
 await panel.getByTestId('metadata-cache-connection').getByRole('button',{name:'刷新',exact:true}).click()
 await expect(panel.getByTestId('metadata-cache-hours').locator('input')).toHaveValue('2')
 await expect(panel.getByTestId('metadata-cache-enabled').locator('input')).not.toBeChecked()
 fail=true;await panel.getByTestId('metadata-cache-connection').getByRole('button',{name:'刷新',exact:true}).click()
 await expect(panel.getByRole('alert').filter({hasText:'元数据缓存读取失败'})).toBeVisible()
 fail=false;await panel.getByRole('alert').filter({hasText:'元数据缓存读取失败'}).getByRole('button',{name:'读取当前设置',exact:true}).click()
 await expect(panel.getByTestId('metadata-cache-hours').locator('input')).toHaveValue('2')
 expect(writes).toEqual([])
 await panel.getByRole('button',{name:'保存元数据缓存设置',exact:true}).click();await expect.poll(()=>writes.length).toBe(1)
 expect(writes[0]).toEqual({enabled:false,ttlSeconds:7200})
})
test('资料缓存不可用不报零匹配，恢复连接后才显示真实空态',async({page})=>{
 let available=false
 await page.route('https://fonts.googleapis.com/**',route=>route.abort());await page.route('https://fonts.gstatic.com/**',route=>route.abort());await page.routeWebSocket('**/ws',socket=>socket.close())
 await page.route('**/api/**',route=>route.fulfill({json:new URL(route.request().url()).pathname==='/api/cache/metadata'?{connectionStatus:available?'available':'unavailable',items:[],total:0}:[]}))
 await page.goto('/settings/cache-management?tab=metadata')
 await expect(page.getByText('缓存暂不可用，仍可正常搜索和整理。',{exact:true})).toBeVisible()
 await expect(page.getByRole('heading',{name:'暂无匹配的元数据缓存',exact:true})).toHaveCount(0)
 await expect(page.getByText('匹配 0 项',{exact:true})).toHaveCount(0)
 await page.screenshot({path:'/tmp/cms-audit-metadata-unavailable.png'})
 available=true;await page.getByRole('button',{name:'刷新',exact:true}).last().click()
 await expect(page.getByRole('heading',{name:'暂无匹配的元数据缓存',exact:true})).toBeVisible()
 await expect(page.getByText('匹配 0 项',{exact:true})).toBeVisible()
})

function state() {
  return {
    policy: { enabled: true, maxBytes: 1073741824, weeklyCleanupEnabled: true } as FileCachePolicy,
    rows: [
      { id: '11111111-1111-4111-8111-111111111111', displayName: '青山.txt', byteSize: 4096, lastUsedAt: 1790870400000, inUse: false, invalidated: false },
      { id: '22222222-2222-4222-8222-222222222222', displayName: '远行.txt', byteSize: 8192, lastUsedAt: 1790870401000, inUse: false, invalidated: false },
      { id: '33333333-3333-4333-8333-333333333333', displayName: '正在读取.txt', byteSize: 16384, lastUsedAt: 1790870402000, inUse: true, invalidated: false },
    ] as FileCacheRecord[],
    clears: [] as Array<{ all: boolean; ids?: string[] }>, saves: [] as FileCachePolicy[], requests: [] as URL[],
    listFail: false, policyFail: false, saveFail: false, clearFail: false, slowQuery: false,
  }
}
async function mock(page: Page, st: ReturnType<typeof state>) {
  // 缓存契约测试不依赖公网字体；仍等待并断言实际控件状态。
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('**/api/**', async route => {
    const req = route.request(), url = new URL(req.url()), path = url.pathname
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
    st.requests.push(url)
    if (path === '/api/settings/cache/metadata') return json({ policy: { enabled: true, ttlSeconds: 86400 }, connectionStatus: 'available' })
    if (path === '/api/settings/cache/files') {
      if (st.policyFail) return json({ message: 'fixture settings unavailable' }, 503)
      if (req.method() === 'PUT') {
        st.saves.push(req.postDataJSON() as FileCachePolicy)
        if (st.saveFail) return json({ message: 'managed:11111111-1111-4111-8111-111111111111' }, 503)
        st.policy = req.postDataJSON() as FileCachePolicy
      }
      return json(st.policy)
    }
    if (path === '/api/cache/files/clear') {
      const body = req.postDataJSON() as { all: boolean; ids?: string[] }; st.clears.push(body)
      if (st.clearFail) return json({ message: 'fixture unsafe backend detail' }, 503)
      const chosen = st.rows.filter(r => body.all || body.ids?.includes(r.id))
      chosen.filter(r => r.inUse).forEach(r => { r.invalidated = true })
      st.rows = st.rows.filter(r => !chosen.includes(r) || r.inUse)
      return json({ deleted: chosen.filter(r => !r.inUse).length, failed: 0, ignored: chosen.filter(r => r.inUse).length })
    }
    if (path === '/api/cache/files') {
      if (st.listFail) return json({ message: 'fixture failure' }, 503)
      const search = url.searchParams.get('search') ?? '', status = url.searchParams.get('status'), sort = url.searchParams.get('sort')
      let rows = st.rows.filter(r => r.displayName.includes(search))
      if (status === 'inUse') rows = rows.filter(r => r.inUse)
      if (status === 'pending') rows = rows.filter(r => r.invalidated)
      if (status === 'available') rows = rows.filter(r => !r.inUse && !r.invalidated)
      rows.sort((a, b) => sort === 'name' ? a.displayName.localeCompare(b.displayName) : sort === 'size' ? b.byteSize - a.byteSize : sort === 'oldest' ? a.lastUsedAt - b.lastUsedAt : b.lastUsedAt - a.lastUsedAt)
      const pageNumber = Number(url.searchParams.get('page') || 1), pageSize = Number(url.searchParams.get('pageSize') || 20)
      const response = { items: rows.slice((pageNumber - 1) * pageSize, pageNumber * pageSize), total: rows.length, page: pageNumber, pageSize,
        summary: { count: st.rows.length, byteSize: st.rows.reduce((sum, r) => sum + r.byteSize, 0), inUse: st.rows.filter(r => r.inUse).length, pending: st.rows.filter(r => r.invalidated).length } }
      if (st.slowQuery && search === '青') {
        // 有界等待请求 B 到达，不用固定 sleep 猜时序。
        await expect.poll(() => st.requests.some(u => u.pathname === path && u.searchParams.get('search') === '远')).toBe(true)
      }
      return json(response)
    }
    if (path === '/api/pipeline/jobs/count') return json({ total: 0 })
    if (path === '/api/system/dictionaries') return json({})
    return json({ message: 'unexpected business API' }, 404)
  })
}
const dialog = (page: Page) => page.getByTestId('cache-clear-dialog')
const goto = (page: Page, path: string) => page.goto(path, { waitUntil: 'domcontentloaded' })

test('统一缓存管理页：页签、筛选与刷新保持状态', async ({ page }) => {
  await mock(page, state()); await goto(page, '/settings/cache')
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('1024')
  await page.getByTestId('cache-search').locator('input').fill('青山')
  await expect(page).toHaveURL(/q=/)
  await page.getByRole('tab', { name: '元数据站点缓存', exact: true }).click()
  await expect(page).toHaveURL(/tab=metadata/)
  await page.reload({ waitUntil: 'domcontentloaded' })
  await expect(page.getByTestId('metadata-cache-settings')).toBeVisible()
  await page.getByRole('tab', { name: '文件缓存', exact: true }).click()
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('1024')
})

test('缓存管理只在后台导航出现；旧地址保留页签并统一重定向', async ({ page }) => {
  await mock(page, state()); await goto(page, '/')
  const nav = page.getByRole('navigation', { name: '管理后台导航' })
  const cacheLink = nav.getByRole('link', { name: '缓存管理', exact: true })
  await expect(page.getByRole('navigation', { name: '资料库导航' })).toBeVisible()
  await expect(page.getByRole('link', { name: '缓存管理', exact: true })).toHaveCount(0)
  await goto(page, '/cache?tab=metadata')
  await expect(page).toHaveURL(/\/settings\/cache\?tab=metadata$/)
  await expect(cacheLink).toHaveCount(1)
  await expect(cacheLink).toHaveAttribute('aria-current', 'page')
  await expect(nav.getByRole('link', { name: '缓存设置', exact: true })).toHaveCount(0)
  await goto(page, '/settings/cache-management?tab=libraries')
  await expect(page).toHaveURL(/\/settings\/cache\?tab=libraries$/)
})

test('返回：搜索进入作品，刷新后保留搜索词；面包屑仍固定回资料库', async ({ page }) => {
  await mock(page, state())
  const asset = { id: 'return-book', title: '返回测试书', mediaType: 'BOOK', authors: '测试作者', categoryNames: [], tagNames: [], coverUrl: null }
  await page.route('**/api/assets/**', route => {
    const path = new URL(route.request().url()).pathname
    const listing=libraryApiResponse(new URL(route.request().url()),[asset]);if(listing)return route.fulfill({json:listing})
    const body = path.endsWith('/summaries') ? [asset] : path.endsWith('/detail') ? { asset, mediaTracks: [], files: [] } : []
    return route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) })
  })
  await goto(page, '/search?q=返回')
  const input = page.locator('.search-input input')
  await input.fill('返回测试'); await input.press('Enter')
  await expect(page).toHaveURL(/q=/)
  await page.locator('.result-card').click()
  await expect(page).toHaveURL(/\/asset\/return-book$/)
  await page.reload({ waitUntil: 'domcontentloaded' })
  await page.getByTestId('page-return').click()
  await expect(page).toHaveURL(/\/search\?q=/)
  await expect(input).toHaveValue('返回测试')
  await page.locator('.breadcrumb-item').filter({ hasText: '资料库' }).click()
  await expect(page).toHaveURL(/\/$/)
})

test('返回：直接打开搜索不会退出站点；不接受外部或未注册来源', async ({ page }) => {
  await mock(page, state()); await goto(page, '/search?q=不存在')
  await page.evaluate(() => history.replaceState({ ...history.state, pageReturnTo: '//evil.example/' }, ''))
  await page.getByTestId('page-return').click()
  await expect(page).toHaveURL(/\/search$/)
  await goto(page, '/search?q=不存在')
  await page.evaluate(() => history.replaceState({ ...history.state, pageReturnTo: '/missing-page' }, ''))
  await page.getByTestId('page-return').click()
  await expect(page).toHaveURL(/\/search$/)
})

test('返回：浏览器前进后退恢复设置页上下文', async ({ page }) => {
  await mock(page, state()); await goto(page, '/settings/storage')
  await page.getByRole('navigation', { name: '管理后台导航' }).getByRole('link', { name: '缓存管理', exact: true }).click()
  await expect(page).toHaveURL(/\/settings\/cache$/)
  await page.goBack(); await expect(page).toHaveURL(/\/settings\/storage$/)
  await page.goForward(); await expect(page).toHaveURL(/\/settings\/cache$/)
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('1024')
})
async function confirm(page: Page) { await dialog(page).getByRole('button', { name: '确认清理', exact: true }).click() }

test('设置默认值、显式保存及真实响应回填', async ({ page }) => {
  const st = state(); await mock(page, st); await goto(page, '/settings/cache')
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('1024')
  await expect(page.getByTestId('file-cache-enabled').locator('input')).toBeChecked()
  await expect(page.getByRole('button', { name: '保存缓存设置' })).toBeDisabled()
  await page.getByTestId('file-cache-capacity').locator('input').fill('512')
  await page.getByTestId('file-cache-weekly').locator('input').uncheck()
  expect(st.saves).toHaveLength(0)
  await page.getByRole('button', { name: '保存缓存设置' }).click()
  await expect(page.getByText('缓存设置已保存')).toBeVisible()
  expect(st.saves).toEqual([{ enabled: true, maxBytes: 536870912, weeklyCleanupEnabled: false }])
  await page.reload({ waitUntil: 'domcontentloaded' }); await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('512')
})
test('非法容量阻止保存，停用要保存才生效', async ({ page }) => {
  const st = state(); await mock(page, st); await goto(page, '/settings/cache')
  await page.getByTestId('file-cache-capacity').locator('input').fill('0')
  await expect(page.getByRole('button', { name: '保存缓存设置' })).toBeDisabled()
  await page.getByTestId('file-cache-capacity').locator('input').fill('1048577')
  await expect(page.getByRole('button', { name: '保存缓存设置' })).toBeDisabled()
  await page.getByTestId('file-cache-capacity').locator('input').fill('1024')
  await page.getByTestId('file-cache-enabled').locator('input').uncheck()
  await expect(page.getByText('保存后停止复用缓存', { exact: false })).toBeVisible()
  expect(st.policy.enabled).toBe(true)
  await page.getByRole('button', { name: '保存缓存设置' }).click()
  await expect.poll(() => st.policy.enabled).toBe(false)
})
test('设置保存失败保留编辑、不泄漏后端原文', async ({ page }) => {
  const st = state(); st.saveFail = true; await mock(page, st); await goto(page, '/settings/cache')
  await page.getByTestId('file-cache-capacity').locator('input').fill('256')
  await page.getByRole('button', { name: '保存缓存设置' }).click()
  await expect(page.getByRole('alert').filter({ hasText: '缓存设置保存失败' })).toBeVisible()
  await expect(page.locator('body')).not.toContainText('managed:')
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('256')
  expect(st.policy.maxBytes).toBe(1073741824)
})
test('设置清理取消零请求、连点只执行一次、活动项正确反馈', async ({ page }) => {
  const st = state(); await mock(page, st); await goto(page, '/settings/cache')
  await page.getByRole('button', { name: '清理文件缓存', exact: true }).click()
  await dialog(page).getByRole('button', { name: '取消', exact: true }).click(); expect(st.clears).toHaveLength(0)
  await page.getByRole('button', { name: '清理文件缓存', exact: true }).click()
  await dialog(page).getByRole('button', { name: '确认清理', exact: true }).evaluate(button => {
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }))
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }))
  })
  await expect(page.getByTestId('cache-cleanup-feedback')).toContainText('已删除 2 项')
  await expect(page.getByTestId('cache-cleanup-feedback')).toContainText('使用中或已不存在 1 项')
  expect(st.clears).toEqual([{ all: true }])
  expect(st.rows[0]?.invalidated).toBe(true)
})
test('统一管理页同页展示策略与安全摘要，无外部搜索请求', async ({ page }) => {
  const st = state(); await mock(page, st); await goto(page, '/settings/cache')
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('1024')
  await expect(page.getByText('青山.txt', { exact: true })).toBeVisible()
  await expect(page.locator('body')).not.toContainText(st.rows[0]!.id)
  await expect(page.getByTestId('cache-selection-bar')).toHaveCount(0)
  expect(st.requests.filter(u => u.pathname.includes('/scrape/'))).toHaveLength(0)
})
test('单项清理只提交目标 ID，批量只含选中行', async ({ page }) => {
  const st = state(); await mock(page, st); await goto(page, '/cache')
  await page.getByRole('button', { name: '清理 青山.txt', exact: true }).click(); await confirm(page)
  await expect(page.getByText('青山.txt', { exact: true })).toHaveCount(0)
  expect(st.clears[0]).toEqual({ all: false, ids: ['11111111-1111-4111-8111-111111111111'] })
  await page.getByRole('checkbox', { name: '选择 远行.txt', exact: true }).check()
  await page.getByRole('checkbox', { name: '选择 正在读取.txt', exact: true }).check()
  await page.getByRole('button', { name: '清理所选' }).click(); await confirm(page)
  await expect(page.getByText('远行.txt', { exact: true })).toHaveCount(0)
  expect(st.clears[1]?.all).toBe(false)
  expect(st.clears[1]?.ids).toEqual(expect.arrayContaining(['22222222-2222-4222-8222-222222222222', '33333333-3333-4333-8333-333333333333']))
  expect(st.clears[1]?.ids).toHaveLength(2)
})
test('搜索已有缓存；筛选状态数字可追溯；全部清理不受搜索范围限制', async ({ page }) => {
  const st = state(); await mock(page, st); await goto(page, '/cache')
  await page.getByTestId('cache-search').locator('input').fill('青山')
  await expect(page.getByText('匹配 1 项')).toBeVisible()
  await page.getByRole('button', { name: '清理文件缓存', exact: true }).click()
  await expect(dialog(page)).toContainText('范围不限当前页或筛选结果'); await confirm(page)
  await expect(page.getByTestId('cache-cleanup-feedback')).toContainText('已删除 2 项')
  await page.getByTestId('cache-search').locator('input').fill('')
  await page.getByTestId('cache-summary').getByRole('button', { name: /使用中/ }).click()
  await expect(page).toHaveURL(/status=inUse/)
  await expect(page.getByText('正在读取.txt', { exact: true })).toBeVisible()
  expect(st.requests.some(u => u.pathname === '/api/cache/files' && u.searchParams.get('search') === '青山')).toBe(true)
})
test('清理失败保持对话框和范围，不误报成功', async ({ page }) => {
  const st = state(); st.clearFail = true; await mock(page, st); await goto(page, '/cache')
  await page.getByRole('button', { name: '清理 青山.txt', exact: true }).click(); await confirm(page)
  await expect(dialog(page)).toBeVisible(); await expect(dialog(page)).toContainText('缓存清理失败')
  await expect(page.getByTestId('cache-cleanup-feedback')).toHaveCount(0)
  await expect(page.locator('body')).not.toContainText('fixture unsafe')
  st.clearFail = false; await confirm(page)
  await expect(dialog(page)).toBeHidden(); await expect(page.getByText('青山.txt', { exact: true })).toHaveCount(0)
})
test('空态、列表故障可刷新恢复', async ({ page }) => {
  const st = state(); st.rows = []; await mock(page, st); await goto(page, '/cache')
  await expect(page.getByText('暂时没有文件缓存')).toBeVisible()
  st.listFail = true; await page.getByRole('button', { name: '刷新', exact: true }).click()
  const alert = page.getByRole('alert').filter({ hasText: '缓存列表加载失败' })
  await expect(alert).toBeVisible()
  st.listFail = false; await alert.getByRole('button', { name: '刷新' }).click()
  await expect(page.getByText('暂时没有文件缓存')).toBeVisible()
})
test('分页、排序、偏好及返回上下文，删除最后一页自动回退', async ({ page }) => {
  const st = state(); st.rows = Array.from({ length: 21 }, (_, i) => ({ ...st.rows[0]!, id: `id-${i}`, displayName: `样本${i}.txt`, lastUsedAt: i + 1 }))
  await mock(page, st); await goto(page, '/cache?page=2&size=20&sort=oldest&q=样本')
  await expect(page.getByText('样本20.txt', { exact: true })).toBeVisible()
  await goto(page, '/settings/storage'); await page.goBack({ waitUntil: 'domcontentloaded' })
  await expect(page.getByTestId('cache-search').locator('input')).toHaveValue('样本')
  await expect(page.getByText('样本20.txt', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '清理 样本20.txt', exact: true }).click(); await confirm(page)
  await expect(page).toHaveURL(/page=1/); await expect(page.getByText('样本0.txt', { exact: true })).toBeVisible()
  await page.getByTestId('cache-page-size').click(); await page.getByRole('option', { name: '50', exact: true }).click()
  await expect(page).toHaveURL(/size=50/); await goto(page, '/cache')
  await expect(page.getByTestId('cache-page-size')).toContainText('50')
})
test('迟到搜索响应不覆盖新的筛选结果', async ({ page }) => {
  const st = state(); st.slowQuery = true; await mock(page, st); await goto(page, '/cache')
  await page.getByTestId('cache-search').locator('input').fill('青')
  await expect.poll(() => st.requests.some(u => u.searchParams.get('search') === '青')).toBe(true)
  await page.getByTestId('cache-search').locator('input').fill('远')
  await expect(page.getByText('远行.txt', { exact: true })).toBeVisible()
  await expect(page.getByText('青山.txt', { exact: true })).toHaveCount(0)
})
test('窄屏可操作、英文及亮色布局不溢出主要内容', async ({ page }) => {
  const st = state(); await mock(page, st); await page.setViewportSize({ width: 390, height: 844 }); await goto(page, '/settings/cache')
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toBeVisible()
  await expect(page.getByText('青山.txt', { exact: true })).toBeVisible()
  // 抽屉收起后，缓存页面使用整个窄屏宽度。
  await expect.poll(() => page.locator('.app-main').evaluate(el => getComputedStyle(el).paddingLeft)).toBe('0px')
  const panelWidth = await page.locator('.records-panel').evaluate(el => el.getBoundingClientRect().width)
  expect(panelWidth).toBeGreaterThan(330)
  expect(panelWidth).toBeLessThanOrEqual(390)
  const docScrollWidth = await page.evaluate(() => document.documentElement.scrollWidth)
  expect(docScrollWidth).toBeLessThanOrEqual(390)
  await page.screenshot({ path: 'test-results/cache-mobile.png', fullPage: true })
  await page.setViewportSize({ width: 1280, height: 800 })
  await page.locator('.theme-toggle-btn').click()
  await page.locator('.locale-toggle-btn').click(); await page.getByText('English', { exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Cache management' })).toBeVisible()
  await expect(page.getByRole('tab', { name: 'Library metadata' })).toBeVisible()
  await expect(page.locator('.v-menu.v-overlay--active')).toHaveCount(0)
  await page.screenshot({ path: 'test-results/cache-desktop-light.png', fullPage: true })
})
test('设置读取失败不能保存默认猜测值，重读后恢复', async ({ page }) => {
  const st = state(); st.policyFail = true; await mock(page, st); await goto(page, '/settings/cache')
  await expect(page.getByRole('alert').filter({ hasText: '无法读取缓存设置' })).toBeVisible()
  await expect(page.getByRole('button', { name: '保存缓存设置' })).toBeDisabled()
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toBeDisabled()
  expect(st.saves).toHaveLength(0)
  st.policyFail = false; await page.getByRole('button', { name: '读取当前设置' }).click()
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toBeEnabled()
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('1024')
})
test('全局状态数字可追溯，点击时移除无关搜索限制', async ({ page }) => {
  const st = state(); await mock(page, st); await goto(page, '/cache?q=青山')
  await expect(page.getByText('匹配 1 项')).toBeVisible()
  await page.getByTestId('cache-summary').getByRole('button', { name: /使用中/ }).click()
  await expect(page.getByTestId('cache-search').locator('input')).toHaveValue('')
  await expect(page.getByText('正在读取.txt', { exact: true })).toBeVisible()
  await expect(page.getByText('青山.txt', { exact: true })).toHaveCount(0)
})

test('元数据站点缓存以已保存开关显示状态，互联网证据缓存独立计数',async({page})=>{
 await mock(page,state());await page.route('**/api/settings/cache/metadata',r=>r.fulfill({json:{policy:{enabled:false,ttlSeconds:86400},connectionStatus:'available'}}));await page.route('**/api/settings/cache/internet',r=>r.fulfill({json:{enabled:true,count:7,ttlSeconds:86400}}))
 await goto(page,'/settings/cache?tab=metadata');const panel=page.getByTestId('metadata-cache-settings')
 await expect(panel.getByTestId('metadata-cache-connection')).toContainText('已关闭元数据站点缓存')
 await expect(panel.getByTestId('internet-cache-status')).toContainText('7 项')
 await panel.getByTestId('metadata-cache-enabled').locator('input').check()
 await expect(panel.getByTestId('metadata-cache-connection')).toContainText('已关闭元数据站点缓存')
})
test('系统缓存策略保存：FAILED如实反馈中断，DONE/PARTIAL/SKIPPED各得其所', async ({ page }) => {
  // 旧实现把 FAILED 套用「回收完成」并丢弃 detail：本用例逐一核对四种状态的实际文案。
  let sweep: unknown = null
  const saves: any[] = []
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('**/api/**', async route => {
    const req = route.request(), path = new URL(req.url()).pathname
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
    if (path === '/api/settings/cache/libraries') {
      if (req.method() === 'PUT') {
        saves.push(req.postDataJSON())
        return json({ policy: { enabled: true, maxBytes: 268435456, retentionDays: 30, autoCleanupEnabled: true }, sweep })
      }
      return json({ enabled: true, maxBytes: 268435456, retentionDays: 30, autoCleanupEnabled: true })
    }
    if (path === '/api/libraries/cache-usage') return json([{
      libraryId: '11111111-1111-4111-8111-111111111111', name: '示例库', cachePath: '/var/cms/lib-cache/example',
      legacyCachePath: null, bytes: 1048576, files: 3, protectedBytes: 0, protectedFiles: 0,
      reclaimableBytes: 1048576, pendingGroups: 0, state: 'COMPLETE', detail: null,
    }])
    if (path === '/api/settings/cache/metadata') return json({ policy: { enabled: true, ttlSeconds: 86400 }, connectionStatus: 'available' })
    if (path === '/api/settings/cache/files') return json({ enabled: true, maxBytes: 1073741824, weeklyCleanupEnabled: true })
    if (path === '/api/cache/files') return json({ items: [], total: 0, page: 1, pageSize: 20, summary: { count: 0, byteSize: 0, inUse: 0, pending: 0 } })
    if (path === '/api/pipeline/jobs/count') return json({ total: 0 })
    if (path === '/api/system/dictionaries') return json({})
    return json([])
  })
  await page.goto('/settings/cache-management?tab=libraries')
  const panel = page.getByTestId('library-cache-panel')
  const result = panel.getByTestId('library-cache-policy-result')
  await expect(panel.getByTestId('library-cache-policy')).toBeVisible()
  const save = () => panel.getByTestId('library-cache-save').click()

  // FAILED：策略保存与即时回收分开说明；原因、已释放数量、剩余占用如实展示；仍超限保留提示。
  sweep = { libraries: 2, evictedGroups: 1, evictedBytes: 60, evictedFiles: 1, protectedGroups: 0,
    state: 'FAILED', detail: '整批回收中断：缓存淘汰失败: manifests/a/b.json；已删副本照常生效',
    budgetBytes: 30, remainingBytes: 40, overBudget: true, overBudgetBytes: 10 }
  await save()
  await expect(result).toContainText('策略已保存，但即时回收中断：整批回收中断：缓存淘汰失败: manifests/a/b.json；已删副本照常生效')
  await expect(result).toContainText('已释放 1 组 / 1 个文件（60 B），剩余占用 40 B')
  await expect(result).toContainText('仍超限 10 B')
  // 回收已中断且受保护组为 0：超额不冒充「已确认是受保护副本」。
  await expect(result).not.toContainText('超出部分是受保护副本')
  await expect(result).not.toContainText('回收完成')
  // 失败反馈按警告样式突出，不当普通完成提示。
  await expect(result).toHaveClass(/warning/)

  // DONE：回收完成如实汇总，不夹带中断或跳过字样。
  sweep = { libraries: 2, evictedGroups: 2, evictedBytes: 2048, evictedFiles: 3, protectedGroups: 1,
    state: 'DONE', detail: null, budgetBytes: 1048576, remainingBytes: 0, overBudget: false, overBudgetBytes: 0 }
  await save()
  await expect(result).toContainText('回收完成：释放 2 组 / 3 个文件（2.0 KiB），1 组受保护保留。')
  await expect(result).not.toContainText('中断')
  await expect(result).not.toContainText('未执行回收')
  await expect(result).not.toContainText('本轮未回收')

  // DONE＋仍超限：DONE 只代表本轮回收执行完毕，超额不归因受保护副本，只报占用/额度/超出量。
  sweep = { libraries: 2, evictedGroups: 2, evictedBytes: 2048, evictedFiles: 3, protectedGroups: 0,
    state: 'DONE', detail: null, budgetBytes: 1048576, remainingBytes: 2097152, overBudget: true, overBudgetBytes: 1048576 }
  await save()
  await expect(result).toContainText('仍超限 1.0 MiB')
  await expect(result).not.toContainText('超出部分是受保护副本')

  // PARTIAL：完成部分如实展示，跳过的库单独说明，不混成「全部完成」。
  sweep = { libraries: 2, evictedGroups: 1, evictedBytes: 1024, evictedFiles: 2, protectedGroups: 0,
    state: 'PARTIAL', detail: '示例库：缓存目录不可读', budgetBytes: 0, remainingBytes: 0, overBudget: false, overBudgetBytes: 0 }
  await save()
  await expect(result).toContainText('回收完成：释放 1 组 / 2 个文件（1.0 KiB），0 组受保护保留。')
  await expect(result).toContainText('部分库本轮未回收：示例库：缓存目录不可读')

  // SKIPPED：设置保存与未执行回收分开说明并给出原因。
  sweep = { libraries: 0, evictedGroups: 0, evictedBytes: 0, evictedFiles: 0, protectedGroups: 0,
    state: 'SKIPPED', detail: '系统缓存回收未启用' }
  await save()
  await expect(result).toContainText('设置已保存，但本次未执行回收：系统缓存回收未启用')
  await expect(result).not.toContainText('回收完成')
  expect(saves.length).toBeGreaterThanOrEqual(4)
})
test('DONE 仍超限不归因受保护副本：保存反馈与顶部警告同口径', async ({ page }) => {
  // 区分用例：额度 1 MiB、当前占用 2 MiB、受保护组与受保护字节均为 0——超额不可能来自受保护副本。
  // DONE 只代表本轮回收执行完毕；保存反馈与页面顶部占用警告都只报当前占用、系统额度和超出量。
  const policy = { enabled: true, maxBytes: 1048576, retentionDays: 30, autoCleanupEnabled: true }
  let sweep: unknown = null
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('**/api/**', async route => {
    const req = route.request(), path = new URL(req.url()).pathname
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
    if (path === '/api/settings/cache/libraries') {
      if (req.method() === 'PUT') return json({ policy, sweep })
      return json(policy)
    }
    if (path === '/api/libraries/cache-usage') return json([{
      libraryId: '11111111-1111-4111-8111-111111111111', name: '超限库', cachePath: '/var/cms/lib-cache/over',
      legacyCachePath: null, bytes: 2097152, files: 2, protectedBytes: 0, protectedFiles: 0,
      reclaimableBytes: 2097152, pendingGroups: 0, state: 'COMPLETE', detail: null,
    }])
    if (path === '/api/settings/cache/metadata') return json({ policy: { enabled: true, ttlSeconds: 86400 }, connectionStatus: 'available' })
    if (path === '/api/settings/cache/files') return json({ enabled: true, maxBytes: 1073741824, weeklyCleanupEnabled: true })
    if (path === '/api/cache/files') return json({ items: [], total: 0, page: 1, pageSize: 20, summary: { count: 0, byteSize: 0, inUse: 0, pending: 0 } })
    if (path === '/api/pipeline/jobs/count') return json({ total: 0 })
    if (path === '/api/system/dictionaries') return json({})
    return json([])
  })
  await page.goto('/settings/cache-management?tab=libraries')
  const panel = page.getByTestId('library-cache-panel')
  await expect(panel.getByTestId('library-cache-policy')).toBeVisible()
  // 保存返回 DONE 且仍超限：本轮释放 1 MiB 后仍超额度，受保护统计为 0。
  sweep = { libraries: 1, evictedGroups: 1, evictedBytes: 1048576, evictedFiles: 2, protectedGroups: 0,
    state: 'DONE', detail: null, budgetBytes: 1048576, remainingBytes: 2097152, overBudget: true, overBudgetBytes: 1048576 }
  await panel.getByTestId('library-cache-save').click()
  const result = panel.getByTestId('library-cache-policy-result')
  await expect(result).toContainText('回收完成：释放 1 组 / 2 个文件（1.0 MiB），0 组受保护保留。')
  await expect(result).toContainText('仍超限 1.0 MiB：实测占用 2.0 MiB，系统统一额度 1.0 MiB。')
  await expect(result).not.toContainText('超出部分是受保护副本')
  // 页面顶部占用警告同口径：也只报当前占用、系统额度与超出量，不归因受保护副本。
  const warning = panel.getByTestId('library-cache-over-budget')
  await expect(warning).toBeVisible()
  await expect(warning).toContainText('仍超限 1.0 MiB：实测占用 2.0 MiB，系统统一额度 1.0 MiB。')
  await expect(warning).not.toContainText('超出部分是受保护副本')
})
