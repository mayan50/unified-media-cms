/**
 * A06 作品维护全库动作 + A07 书库筛选外层可见可清除（全模拟 API，独立端口 5234）。
 * 不触碰主预览 5297、真实库与真实任务。
 */
import {test, expect, type Page} from '@playwright/test'

const json = (route: any, body: unknown, status = 200) => route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})

function basics(page: Page) {
  return Promise.all([
    page.route('https://fonts.googleapis.com/**', r => r.abort()),
    page.route('https://fonts.gstatic.com/**', r => r.abort()),
    page.routeWebSocket('**/ws', s => s.close()),
  ])
}

/** A06：维护页数据。total 是当前搜索命中数；pending/unconfirmed/libraryIssues/libraryUnconfirmed/libraryCleanup 都是全库计数。 */
async function mockMaintenance(page: Page, data: {total: number; pending: number; unconfirmed: number; libraryIssues: number; libraryUnconfirmed?: number; libraryCleanup?: number; rows?: unknown[]}, requests: any[], previews: any[] = []) {
  await basics(page)
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/works/maintenance') {
      return json(route, {items: data.rows ?? [], total: data.total, pending: data.pending, unconfirmed: data.unconfirmed, libraryIssues: data.libraryIssues, libraryUnconfirmed: data.libraryUnconfirmed ?? 0, libraryCleanup: data.libraryCleanup ?? 0, page: 0, size: 20})
    }
    if (path === '/api/works/maintenance/request') {
      requests.push(JSON.parse(route.request().postData() ?? '{}'))
      return json(route, {queued: 3})
    }
    if (path === '/api/works/maintenance/delete-preview') {
      previews.push(JSON.parse(route.request().postData() ?? '{}'))
      return json(route, [])
    }
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })
}

const work = (id: string, title: string, state = 'INCOMPLETE', message = '缺少作者') => ({assetId: id, title, state, message, cleanupEligible: false, checkedAt: null, pending: false})

test('A06 当前搜索 0 命中、无排队也无未检查项，但全库有已检查的问题作品时全库动作仍可用', async ({page}) => {
  // 旧口径三个数全为零，修复与清理被误禁用；libraryIssues 才是全库真实状态。
  const requests: any[] = []
  await mockMaintenance(page, {total: 0, pending: 0, unconfirmed: 0, libraryIssues: 3}, requests)
  await page.goto('/workshop/resources?q=不存在的书名')
  await expect(page.getByTestId('maintenance-scope')).toContainText('全库已检查问题 3 部')
  const repair = page.getByRole('button', {name: '尝试修复'})
  const cleanup = page.getByRole('button', {name: '清理无法恢复的作品'})
  await expect(repair).toBeEnabled()
  // 清理入口只看「真的能清」的数量：只有待补全/暂时无法确认时不应可点。
  await expect(cleanup).toBeDisabled()
  await expect(page.getByTestId('cleanup-scope')).toContainText('暂无可清理的作品')
  await repair.click()
  expect(requests).toEqual([{ids: [], all: true, repair: true}])
})

test('A06 清理入口按全库可清理数量判断，点开仍是全库预览', async ({page}) => {
  const requests: any[] = [], previews: any[] = []
  await mockMaintenance(page, {total: 0, pending: 0, unconfirmed: 0, libraryIssues: 4, libraryUnconfirmed: 1, libraryCleanup: 2}, requests, previews)
  await page.goto('/workshop/resources?q=不存在的书名')
  // 当前页就能看出有没有清理目标，不必先清搜索或翻页。
  await expect(page.getByTestId('cleanup-scope')).toContainText('可清理：全库 2 部')
  const cleanup = page.getByRole('button', {name: '清理无法恢复的作品'})
  await expect(cleanup).toBeEnabled()
  await cleanup.click()
  expect(previews).toEqual([{ids: [], cleanupAll: true}])
})

test('A06 全库只剩「暂时无法确认」且搜索零命中时，全库重试仍可用', async ({page}) => {
  // 这类作品既不是 INCOMPLETE/UNUSABLE，也不是「尚未检查」；旧口径三个数全为零，用户得先清搜索才能重试。
  const requests: any[] = []
  await mockMaintenance(page, {total: 0, pending: 0, unconfirmed: 0, libraryIssues: 2, libraryUnconfirmed: 2}, requests)
  await page.goto('/workshop/resources?q=不存在的书名')
  const scope = page.getByTestId('maintenance-scope')
  await expect(scope).toContainText('全库已检查问题 2 部')
  await expect(scope).toContainText('其中 2 部暂时无法确认')
  await expect(scope).toContainText('不会进入清理建议')
  const repair = page.locator('.main-actions').getByRole('button', {name: '尝试修复', exact: true})
  await expect(repair).toBeEnabled()
  // 重试包含这类作品，但清理入口不因此变可用。
  await expect(page.getByRole('button', {name: '清理无法恢复的作品'})).toBeDisabled()
  await expect(page.getByTestId('cleanup-scope')).toContainText('暂无可清理的作品')
  await repair.click()
  expect(requests).toEqual([{ids: [], all: true, repair: true}])
})

test('A06 无搜索时「暂时无法确认」单独标注，并可从当前页直接重试该部', async ({page}) => {
  const requests: any[] = []
  await mockMaintenance(page, {
    total: 2, pending: 0, unconfirmed: 0, libraryIssues: 2, libraryUnconfirmed: 2,
    rows: [work('asset-u1', '离线作品', 'UNCONFIRMED', '暂时无法读取内容，请检查存储连接或权限'), work('asset-u2', '另一部离线作品', 'UNCONFIRMED', '正文可用，封面暂无法确认')],
  }, requests)
  await page.goto('/workshop/resources')
  const rows = page.getByTestId('resource-work')
  await expect(rows).toHaveCount(2)
  // 与「已确认不可用」分开写，不能读成同一状态。
  await expect(rows.first()).toContainText('暂时无法确认')
  await expect(rows.first()).not.toContainText('已确认不可用')
  await expect(page.locator('.main-actions').getByRole('button', {name: '尝试修复', exact: true})).toBeEnabled()
  await rows.first().getByRole('button', {name: '尝试修复', exact: true}).click()
  // 逐部重试只提交这一部，不需要先清搜索、翻页或重新选择。
  expect(requests).toEqual([{ids: ['asset-u1'], all: false, repair: true}])
})

test('A06 搜索有命中时范围同时给出当前匹配数与全库问题数', async ({page}) => {
  const requests: any[] = []
  await mockMaintenance(page, {total: 1, pending: 0, unconfirmed: 0, libraryIssues: 4, rows: [work('asset-1', '三体')]}, requests)
  await page.goto('/workshop/resources?q=三体')
  const scope = page.getByTestId('maintenance-scope')
  await expect(scope).toContainText('当前搜索匹配 1 部')
  await expect(scope).toContainText('全库已检查问题 4 部')
  await page.locator('.main-actions').getByRole('button', {name: '尝试修复'}).click()
  expect(requests).toEqual([{ids: [], all: true, repair: true}])
})

test('A06 全库确实没有待处理项时才禁用全库动作', async ({page}) => {
  await mockMaintenance(page, {total: 0, pending: 0, unconfirmed: 0, libraryIssues: 0}, [])
  await page.goto('/workshop/resources?q=不存在的书名')
  await expect(page.getByTestId('maintenance-scope')).toContainText('全库已检查问题 0 部')
  await expect(page.getByRole('button', {name: '尝试修复'})).toBeDisabled()
  await expect(page.getByRole('button', {name: '清理无法恢复的作品'})).toBeDisabled()
})

test('A06 选中条目时范围写成所选，而不是全库', async ({page}) => {
  const requests: any[] = []
  await mockMaintenance(page, {total: 1, pending: 0, unconfirmed: 0, libraryIssues: 0, rows: [work('asset-1', '三体')]}, requests)
  await page.goto('/workshop/resources')
  await page.getByRole('checkbox', {name: '三体'}).check()
  await expect(page.getByTestId('maintenance-scope')).toContainText('只处理所选 1 部')
  await page.getByRole('button', {name: '尝试修复已选 1 部'}).click()
  expect(requests).toEqual([{ids: ['asset-1'], all: false, repair: true}])
})

/** A07：书库列表与筛选项。 */
async function mockLibrary(page: Page, query: string[] = []) {
  await basics(page)
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const url = new URL(route.request().url())
    query.push(url.search)
    if (url.pathname === '/api/assets/facets') {
      return json(route, {categories: ['科幻'], completionStatuses: ['COMPLETED'], mediaTypes: ['BOOK'], libraries: []})
    }
    if (url.pathname === '/api/assets/query') {
      return json(route, {items: [{
        id: 'asset-1', title: '三体', mediaType: 'BOOK', coverUrl: null, authors: ['刘慈欣'],
        categories: ['科幻'], readingStatus: 'want', wordCount: 1000, completionStatus: 'COMPLETED', updatedAt: '2026-11-29T02:00:00Z',
      }], total: 1, page: 0, size: 30})
    }
    if (url.pathname === '/api/library/navigation' || url.pathname === '/api/libraries') return json(route, [])
    if (url.pathname.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })
}

test('A07 只选阅读标记时外层可见该条件并可一键清除', async ({page}) => {
  const query: string[] = []
  await mockLibrary(page, query)
  await page.goto('/?reading=want')
  const chip = page.getByTestId('library-filter-chip-reading')
  await expect(chip).toContainText('想读')
  await expect(page.getByTestId('library-clear-filters')).toBeVisible()
  await chip.locator('.v-chip__close').click()
  await expect(page.getByTestId('library-filter-chip-reading')).toHaveCount(0)
  // 清掉唯一条件后地址同步归零，外层不再显示清除入口。
  await expect(page).not.toHaveURL(/reading=/)
  await expect(page.getByTestId('library-clear-filters')).toHaveCount(0)
})

test('A07 工具栏、筛选弹窗与空态使用同一清除范围', async ({page}) => {
  await mockLibrary(page)
  await page.goto('/?q=三体&category=科幻&status=已完结&reading=done')
  await expect(page.getByTestId('library-filter-chip-reading')).toContainText('已读')
  await expect(page.getByTestId('library-filter-chip-category')).toContainText('科幻')

  // 工具栏清除：四条条件一起清掉，和弹窗、空态一致。
  await page.getByTestId('library-clear-filters').click()
  await expect(page).not.toHaveURL(/reading=/)
  await expect(page).not.toHaveURL(/category=/)
  await expect(page).not.toHaveURL(/status=/)
  await expect(page).not.toHaveURL(/q=/)
  await expect(page.getByTestId('library-clear-filters')).toHaveCount(0)
})
