import { test, expect, type Page } from '@playwright/test'
import type { FileCachePolicy, FileCacheRecord, MetadataCacheRecord } from '../src/api/types'

/**
 * A08 缓存入口合并后的五项收尾：
 * ① 清理入口写明当前来源或全库；② 清理后刷新统计和列表；③ 切页签保留未保存草稿；
 * ④ 窄屏能看到最近使用时间；⑤ 失用页面与导航说明收口。
 */
function state() {
  return {
    policy: { enabled: true, maxBytes: 1073741824, weeklyCleanupEnabled: true } as FileCachePolicy,
    rows: [
      { id: '11111111-1111-4111-8111-111111111111', displayName: '青山.txt', byteSize: 4096, lastUsedAt: 1790870400000, inUse: false, invalidated: false },
      { id: '22222222-2222-4222-8222-222222222222', displayName: '远行.txt', byteSize: 8192, lastUsedAt: 1790870401000, inUse: false, invalidated: false },
      { id: '33333333-3333-4333-8333-333333333333', displayName: '正在读取.txt', byteSize: 16384, lastUsedAt: 1790870402000, inUse: true, invalidated: false },
    ] as FileCacheRecord[],
    metadataRows: [
      { id: 'm-1', source: 'jjwxc', kind: 'search', label: '青山', byteSize: 2048, createdAt: 1790870400000, expiresAt: 1790956800000 },
      { id: 'm-2', source: 'douban', kind: 'detail', label: '远行', byteSize: 4096, createdAt: 1790870401000, expiresAt: 1790956800000 },
    ] as MetadataCacheRecord[],
    metaPolicy: { enabled: true, ttlSeconds: 86400 },
    internetCount: 7,
    fileClears: [] as Array<{ all: boolean; ids?: string[] }>,
    metadataClears: [] as Array<{ all: boolean; source?: string; ids?: string[] }>,
    metadataWrites: [] as Array<{ enabled: boolean; ttlSeconds: number }>,
    paths: [] as string[],
  }
}

async function mock(page: Page, st: ReturnType<typeof state>) {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('**/api/**', async route => {
    const req = route.request(), url = new URL(req.url()), path = url.pathname
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
    st.paths.push(path)
    if (path === '/api/settings/cache/metadata') {
      if (req.method() === 'PUT') {
        st.metaPolicy = req.postDataJSON() as typeof st.metaPolicy
        st.metadataWrites.push(st.metaPolicy)
      }
      return json({ policy: st.metaPolicy, connectionStatus: 'available' })
    }
    if (path === '/api/settings/cache/internet') return json({ enabled: true, ttlSeconds: 86400, count: st.internetCount })
    if (path === '/api/cache/metadata/clear') {
      const body = req.postDataJSON() as { all: boolean; source?: string; ids?: string[] }
      st.metadataClears.push(body)
      const chosen = st.metadataRows.filter(row => body.all ? (!body.source || row.source === body.source) : body.ids?.includes(row.id))
      st.metadataRows = st.metadataRows.filter(row => !chosen.includes(row))
      st.internetCount = st.metadataRows.length
      return json({ deleted: chosen.length, failed: 0, ignored: 0 })
    }
    if (path === '/api/cache/metadata') {
      const search = url.searchParams.get('search') ?? '', source = url.searchParams.get('source') ?? ''
      let rows = st.metadataRows.filter(row => row.label.includes(search))
      if (source) rows = rows.filter(row => row.source === source)
      return json({ connectionStatus: 'available', items: rows, total: rows.length, page: 1, pageSize: 20, sources: ['jjwxc', 'douban'] })
    }
    if (path === '/api/settings/cache/files') {
      if (req.method() === 'PUT') st.policy = req.postDataJSON() as FileCachePolicy
      return json(st.policy)
    }
    if (path === '/api/cache/files/clear') {
      const body = req.postDataJSON() as { all: boolean; ids?: string[] }
      st.fileClears.push(body)
      const chosen = st.rows.filter(row => body.all || body.ids?.includes(row.id))
      chosen.filter(row => row.inUse).forEach(row => { row.invalidated = true })
      st.rows = st.rows.filter(row => !chosen.includes(row) || row.inUse)
      return json({ deleted: chosen.filter(row => !row.inUse).length, failed: 0, ignored: chosen.filter(row => row.inUse).length })
    }
    if (path === '/api/cache/files') {
      const search = url.searchParams.get('search') ?? '', status = url.searchParams.get('status') ?? 'all'
      let rows = st.rows.filter(row => row.displayName.includes(search))
      if (status === 'inUse') rows = rows.filter(row => row.inUse)
      if (status === 'pending') rows = rows.filter(row => row.invalidated)
      if (status === 'available') rows = rows.filter(row => !row.inUse && !row.invalidated)
      const page = Number(url.searchParams.get('page') || 1), pageSize = Number(url.searchParams.get('pageSize') || 20)
      return json({ items: rows.slice((page - 1) * pageSize, page * pageSize), total: rows.length, page, pageSize,
        summary: { count: st.rows.length, byteSize: st.rows.reduce((sum, row) => sum + row.byteSize, 0), inUse: st.rows.filter(row => row.inUse).length, pending: st.rows.filter(row => row.invalidated).length } })
    }
    if (path === '/api/products/novel-organizer/capabilities') return json([])
    if (path === '/api/pipeline/jobs/count') return json({ total: 0 })
    if (path === '/api/system/dictionaries') return json({})
    return json({ message: 'unexpected business API' }, 404)
  })
}

const dialog = (page: Page) => page.getByTestId('cache-clear-dialog')
const goto = (page: Page, path: string) => page.goto(path, { waitUntil: 'domcontentloaded' })

test('① 清理入口写明当前来源或全库，提交范围与文案一致', async ({ page }) => {
  const st = state(); await mock(page, st)
  await goto(page, '/settings/cache?tab=metadata&msrc=jjwxc')
  const clear = page.getByTestId('metadata-cache-clear-all')
  await expect(clear).toHaveText('清理「晋江文学城」来源缓存')
  await clear.click()
  await expect(dialog(page)).toContainText('清理来源 晋江文学城 的全部元数据缓存')
  await expect(dialog(page)).toContainText('其他来源不受影响')
  await dialog(page).getByRole('button', { name: '确认清理', exact: true }).click()
  await expect.poll(() => st.metadataClears.length).toBe(1)
  expect(st.metadataClears[0]).toEqual({ all: true, source: 'jjwxc' })
  // 只清掉了晋江的一条：当前来源视图变空，豆瓣那条仍在库里。
  await expect(page.getByText('匹配 0 项', { exact: true })).toBeVisible()
  expect(st.metadataRows.map(row => row.id)).toEqual(['m-2'])

  await page.getByTestId('metadata-cache-source-filter').click()
  await page.getByRole('option', { name: '全部来源', exact: true }).click()
  await expect(page.getByText('远行', { exact: true })).toBeVisible()
  await expect(clear).toHaveText('清理全部元数据缓存')
  await clear.click()
  await expect(dialog(page)).toContainText('清理本项目全部元数据缓存')
  await dialog(page).getByRole('button', { name: '确认清理', exact: true }).click()
  await expect.poll(() => st.metadataClears.length).toBe(2)
  expect(st.metadataClears[1]).toEqual({ all: true })
})

test('① 文件缓存入口标明清理范围不受搜索和筛选限制', async ({ page }) => {
  const st = state(); await mock(page, st)
  await goto(page, '/settings/cache?q=青山')
  await expect(page.getByTestId('cache-clear-scope')).toContainText('全部文件缓存')
  await expect(page.getByTestId('cache-clear-scope')).toContainText('不受搜索、状态筛选或页码限制')
  await page.getByRole('button', { name: '清理文件缓存', exact: true }).click()
  await expect(dialog(page)).toContainText('范围不限当前页或筛选结果')
  await dialog(page).getByRole('button', { name: '确认清理', exact: true }).click()
  await expect.poll(() => st.fileClears.length).toBe(1)
  expect(st.fileClears[0]).toEqual({ all: true })
})

test('② 清理后统计与列表同步刷新，不停在清理前的数字', async ({ page }) => {
  const st = state(); await mock(page, st)
  await goto(page, '/settings/cache')
  await expect(page.getByTestId('cache-summary')).toContainText('3')
  await page.getByRole('button', { name: '清理文件缓存', exact: true }).click()
  await dialog(page).getByRole('button', { name: '确认清理', exact: true }).click()
  await expect(page.getByTestId('cache-cleanup-feedback')).toContainText('已删除 2 项')
  // 统计卡片回到 1 项（仅剩使用中），列表也只剩这一行。
  await expect(page.getByTestId('cache-summary')).toContainText('1 项')
  await expect(page.getByText('正在读取.txt', { exact: true })).toBeVisible()
  await expect(page.getByText('青山.txt', { exact: true })).toHaveCount(0)
  const listReads = st.paths.filter(path => path === '/api/cache/files').length
  expect(listReads).toBeGreaterThanOrEqual(2)
})

test('② 元数据只留一个清理入口，未选来源时就是全量清理', async ({ page }) => {
  const st = state(); await mock(page, st)
  await goto(page, '/settings/cache?tab=metadata')
  const settings = page.getByTestId('metadata-cache-settings')
  // 策略面板不再有清理按钮；全页只有一个「清理全部元数据缓存」。
  await expect(settings.getByRole('button', { name: /清理/ })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '清理全部元数据缓存', exact: true })).toHaveCount(1)
  await expect(page.getByTestId('metadata-cache-clear-all')).toBeVisible()
  await expect(settings.getByTestId('internet-cache-status')).toContainText('7 项')

  const internetReads = () => st.paths.filter(path => path === '/api/settings/cache/internet').length
  const listReads = () => st.paths.filter(path => path === '/api/cache/metadata').length
  const beforeInternet = internetReads(), beforeList = listReads()
  await page.getByTestId('metadata-cache-clear-all').click()
  await dialog(page).getByRole('button', { name: '确认清理', exact: true }).click()
  await expect(page.getByTestId('cache-cleanup-feedback')).toContainText('已删除 2 项')
  expect(st.metadataClears).toEqual([{ all: true }])
  // 列表、计数、上方摘要一起刷新。
  await expect(page.getByText('匹配 0 项', { exact: true })).toBeVisible()
  await expect.poll(listReads).toBeGreaterThan(beforeList)
  await expect.poll(internetReads).toBeGreaterThan(beforeInternet)
  await expect(settings.getByTestId('internet-cache-status')).toContainText('0 项')
})

test('② 选中条目后入口改称「清理所选」，只提交所选（清理后的摘要同步）', async ({ page }) => {
  const st = state(); await mock(page, st)
  await goto(page, '/settings/cache?tab=metadata')
  await page.getByRole('checkbox', { name: '选择 青山', exact: true }).check()
  const entry = page.getByTestId('metadata-cache-clear-all')
  await expect(entry).toHaveText('清理所选 1 项')
  await entry.click()
  await expect(dialog(page)).toContainText('清理选中的 1 项元数据缓存')
  await dialog(page).getByRole('button', { name: '确认清理', exact: true }).click()
  await expect.poll(() => st.metadataClears.length).toBe(1)
  expect(st.metadataClears[0]).toEqual({ all: false, ids: ['m-1'] })
  await expect(page.getByTestId('metadata-cache-selection')).toHaveCount(0)
  await expect(page.getByText('远行', { exact: true })).toBeVisible()
  await expect(page.getByText('青山', { exact: true })).toHaveCount(0)
})

test('③ 切页签保留未保存的资料缓存配置，刷新后才回到服务端值', async ({ page }) => {
  const st = state(); await mock(page, st)
  await goto(page, '/settings/cache?tab=metadata')
  const panel = page.getByTestId('metadata-cache-settings')
  const hours = panel.getByTestId('metadata-cache-hours').locator('input')
  await expect(hours).toHaveValue('24')
  await hours.fill('2')
  await panel.getByTestId('metadata-cache-enabled').locator('input').uncheck()
  await page.getByRole('tab', { name: '文件缓存', exact: true }).click()
  await expect(page.getByTestId('file-cache-capacity').locator('input')).toHaveValue('1024')
  await page.getByRole('tab', { name: '元数据站点缓存', exact: true }).click()
  await expect(page.getByTestId('metadata-cache-hours').locator('input')).toHaveValue('2')
  await expect(page.getByTestId('metadata-cache-enabled').locator('input')).not.toBeChecked()
  expect(st.metadataWrites).toHaveLength(0)
  // 保存仍是用户确认的动作，保存后草稿才消失。
  await panel.getByRole('button', { name: '保存元数据缓存设置', exact: true }).click()
  await expect.poll(() => st.metadataWrites.length).toBe(1)
  expect(st.metadataWrites[0]).toEqual({ enabled: false, ttlSeconds: 7200 })
  // 重新加载页面不再保留内存草稿。
  await page.reload({ waitUntil: 'domcontentloaded' })
  await expect(page.getByTestId('metadata-cache-hours').locator('input')).toHaveValue('2')
})

for (const cache of [
  { tab: 'files', panel: 'file-cache-policy', field: 'file-cache-capacity', save: '保存缓存设置', body: { enabled: true, maxBytes: 512 * 1024 * 1024, weeklyCleanupEnabled: true } },
  { tab: 'metadata', panel: 'metadata-cache-settings', field: 'metadata-cache-hours', save: '保存元数据缓存设置', body: { enabled: true, ttlSeconds: 512 * 3600 } },
]) {
  test(`C06 ${cache.tab} 缓存读取可单独重试，保存失败保留草稿并原地重试`, async ({ page }) => {
    await mock(page, state())
    let reads = 0
    const writes: unknown[] = []
    await page.route(`**/api/settings/cache/${cache.tab}`, async route => {
      const request = route.request()
      if (request.method() === 'GET') {
        if (++reads === 1) return route.fulfill({ status: 409, json: { message: '设置暂时无法读取' } })
      } else {
        writes.push(request.postDataJSON())
        if (writes.length === 1) return route.fulfill({ status: 409, json: { message: '设置暂时无法保存' } })
      }
      return route.fallback()
    })
    await goto(page, `/settings/cache?tab=${cache.tab}`)
    const panel = page.getByTestId(cache.panel)
    const retryRead = panel.getByRole('button', { name: '读取当前设置', exact: true })
    await expect(panel.getByRole('alert').filter({ hasText: '设置暂时无法读取' })).toBeVisible()
    await retryRead.click()
    const field = panel.getByTestId(cache.field).locator('input')
    await field.fill('512')
    await panel.getByRole('button', { name: cache.save, exact: true }).click()
    await expect(panel.getByRole('alert').filter({ hasText: '设置暂时无法保存' })).toBeVisible()
    await expect(retryRead).toHaveCount(0)
    await expect(field).toHaveValue('512')
    await panel.getByRole('button', { name: '重试保存', exact: true }).click()
    await expect(panel.getByRole('button', { name: cache.save, exact: true })).toBeDisabled()
    expect(reads).toBe(2)
    expect(writes).toEqual([cache.body, cache.body])
  })
}

test('④ 窄屏能看到最近使用时间，不靠缺席的表格列', async ({ page }) => {
  const st = state(); await mock(page, st)
  await page.setViewportSize({ width: 390, height: 844 })
  await goto(page, '/settings/cache')
  await expect(page.getByText('青山.txt', { exact: true })).toBeVisible()
  // 表格的「最近使用」列在窄屏收起，改用文件名下方的短格式。
  await expect(page.locator('th.col-used')).toBeHidden()
  const used = page.getByTestId('cache-mobile-used').first()
  await expect(used).toBeVisible()
  await expect(used).toContainText('最近使用')
  await expect(used).toContainText(/\d{4}-\d{2}-\d{2} \d{2}:\d{2}/)
  await expect.poll(() => page.locator('.app-main').evaluate(el => getComputedStyle(el).paddingLeft)).toBe('0px')
  const panelWidth = await page.locator('.records-panel').evaluate(el => el.getBoundingClientRect().width)
  expect(panelWidth).toBeLessThanOrEqual(390)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
})

test('⑤ 失用缓存设置页已撤，导航只留一个缓存入口，旧地址续接页签', async ({ page }) => {
  const st = state(); await mock(page, st)
  await goto(page, '/settings/cache')
  const nav = page.getByRole('navigation', { name: '管理后台导航' })
  await expect(nav.getByRole('link', { name: '缓存管理', exact: true })).toHaveCount(1)
  await expect(nav.getByRole('link', { name: '缓存设置', exact: true })).toHaveCount(0)
  await expect(page.getByRole('heading', { level: 1, name: '缓存管理', exact: true })).toHaveCount(1)
  await goto(page, '/settings/cache-management?tab=capacity')
  await expect(page).toHaveURL(/\/settings\/cache\?tab=capacity$/)
  await expect(page.getByTestId('capacity-cache-panel')).toBeVisible()
  await goto(page, '/cache?tab=libraries')
  await expect(page).toHaveURL(/\/settings\/cache\?tab=libraries$/)
  // 旧设置页不再作为页面存在：没有重复的缓存页头。
  await expect(page.getByRole('heading', { name: '缓存设置', exact: true })).toHaveCount(0)
})
