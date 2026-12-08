/**
 * 书库工具栏与缓存管理内容列（2026-11-30 第一、二项）
 *
 * 第一项：普通模式下「筛选」「显示设置」「批量操作」不再靠图标猜——
 *   每个按钮都有可见文字，筛选与排序能一眼区分，选中后能看清数量与操作范围；
 *   窄屏不溢出，键盘可到达并能看懂当前状态。
 * 第二项：宽屏上标题、刷新、页签与正文面板在同一条内容列（原来三条左边缘不一致），
 *   390px 同样对齐，各页签操作范围与草稿行为不变。
 *
 * 全部使用 page.route() 模拟后端。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const BOOKS = [
  { id: 'book-1', title: '筛选样本', authors: '蓝汐', mediaType: 'BOOK', categoryNames: ['小说'], tagNames: [], readingStatus: 'want' },
  { id: 'book-2', title: '另一本', authors: '闵然', mediaType: 'BOOK', categoryNames: ['原创'], tagNames: [], readingStatus: 'none' },
]

function installLibrary(pg: Page) {
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname
    if (path === '/api/assets/facets') {
      return json(route, { categories: ['小说', '原创'], tags: [], mediaTypes: ['BOOK'],
        completionStatuses: [], formats: ['TXT', 'EPUB'] })
    }
    if (path === '/api/assets/query') {
      const q = (url.searchParams.get('q') || '').toLowerCase()
      const items = BOOKS.filter(b => !q || b.title.toLowerCase().includes(q))
      return json(route, { items, total: items.length })
    }
    if (path.startsWith('/api/resource-libraries')) return json(route, [])
    return json(route, {})
  })
}

function installCache(pg: Page) {
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname
    if (path === '/api/settings/cache/files') return json(route, { enabled: true, maxBytes: 1073741824, weeklyCleanupEnabled: true })
    if (path === '/api/settings/cache/metadata') return json(route, { policy: { enabled: true, ttlSeconds: 86400 }, connectionStatus: 'available' })
    if (path === '/api/cache/files') return json(route, {
      items: [{ id: 'f1', displayName: '书.txt', byteSize: 4096, lastUsedAt: 1790870400000, inUse: false, invalidated: false }],
      total: 1, summary: { count: 1, byteSize: 4096, inUse: 0, pending: 0 },
    })
    if (path === '/api/cache/metadata') return json(route, { connectionStatus: 'available', items: [], total: 0 })
    return json(route, {})
  })
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('书库：筛选、显示设置、批量操作都有可见文字，筛选与排序分开标注', async ({ page }) => {
  installLibrary(page)
  await page.goto('/?type=BOOK')
  await expect(page.getByTestId('lib-card')).toHaveCount(2, { timeout: 20000 })

  // 三个入口都带可见文字，不只靠图标
  await expect(page.getByTestId('library-filter-button')).toContainText('筛选')
  await expect(page.getByTestId('library-display-button')).toContainText('显示设置')
  // 排序写明「排序 + 当前顺序」，与筛选可一眼区分
  await expect(page.getByTestId('library-sort-button')).toContainText('排序')
  await expect(page.getByTestId('library-sort-button')).toContainText('默认顺序')
  await expect(page.getByTestId('library-filter-button')).not.toContainText('默认顺序')

  // 有生效条件时筛选入口带数量，且可达名称仍包含「筛选资料库」
  await page.getByTestId('library-filter-button').click()
  await page.getByTestId('library-format-filter').click()
  await page.getByRole('option', { name: 'TXT', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: '关闭', exact: true }).first().click()
  await expect(page.getByTestId('library-filter-chip-format')).toHaveText('TXT')
  await expect(page.getByTestId('library-filter-button')).toContainText('1')
  await expect(page.getByTestId('library-filter-button')).toHaveAccessibleName(/筛选资料库/)
  await page.screenshot({ path: '/tmp/cms-library-toolbar-1440.png' })
})

test('书库：选中后看清当前数量与操作范围，批量操作有可见文字', async ({ page }) => {
  installLibrary(page)
  await page.goto('/?type=BOOK')
  await expect(page.getByTestId('lib-card')).toHaveCount(2, { timeout: 20000 })

  const card = page.getByTestId('lib-card').first()
  await card.hover()
  await card.locator('.lib-card-check').click()
  await expect(page.getByTestId('library-selection-count')).toHaveText('已选 1')
  await expect(page.getByTestId('library-selection-scope')).toHaveText('范围：当前页 1 本')

  const batch = page.getByTestId('library-batch-button')
  await expect(batch).toContainText('批量操作')
  await expect(batch).toHaveAccessibleName(/批量操作：已选 1 本/)

  // 菜单里同样先声明操作范围
  await batch.click()
  const menu = page.locator('.v-overlay__content .lib-action-menu').last()
  await expect(menu).toContainText('范围')
  await expect(menu).toContainText('批量移除作品')
  await page.screenshot({ path: '/tmp/cms-library-batch-1440.png' })
})

test('书库：390px 不溢出，键盘可到达筛选与批量入口', async ({ page }) => {
  installLibrary(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/?type=BOOK')
  await expect(page.getByTestId('lib-card')).toHaveCount(2, { timeout: 20000 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)

  // 键盘：排序入口之后依次是方向、筛选、显示设置，两个入口都能按 Enter 打开
  await page.getByTestId('library-sort-button').focus()
  await page.keyboard.press('Tab')
  await page.keyboard.press('Tab')
  const focused = await page.evaluate(() => document.activeElement?.getAttribute('data-testid'))
  expect(focused).toBe('library-filter-button')
  await page.keyboard.press('Enter')
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.keyboard.press('Escape')
  // 等弹层完全关闭再继续，避免关闭动画期间的空格被遮罩吃掉
  await expect(page.getByRole('dialog')).toBeHidden()

  const card = page.getByTestId('lib-card').first()
  await card.focus()
  await page.keyboard.press('Space')
  await expect(page.getByTestId('library-selection-count')).toHaveText('已选 1')
  await expect(page.getByTestId('library-batch-button')).toContainText('批量操作')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  await page.screenshot({ path: '/tmp/cms-library-toolbar-390.png' })
})

test('缓存管理：宽屏标题、刷新、页签与正文同一条内容列', async ({ page }) => {
  installCache(page)
  for (const width of [1920, 1440, 1024]) {
    await page.setViewportSize({ width, height: 1000 })
    await page.goto('/settings/cache')
    await expect(page.getByTestId('file-cache-policy')).toBeVisible({ timeout: 20000 })
    const m = await page.evaluate(() => {
      const left = (sel: string) => {
        const el = document.querySelector(sel)
        return el ? Math.round(el.getBoundingClientRect().left) : null
      }
      const right = (sel: string) => {
        const el = document.querySelector(sel)
        return el ? Math.round(el.getBoundingClientRect().right) : null
      }
      return {
        h1: left('.cache-management h1'),
        tabs: left('.cache-tabs'),
        policy: left('[data-testid="file-cache-policy"]'),
        stats: left('.cache-stats'),
        contentRight: right('[data-testid="file-cache-policy"]'),
        refreshRight: right('.cache-management .page-toolbar > .v-btn'),
      }
    })
    expect(m.h1, `${width}: 标题左边缘`).toBe(m.tabs)
    expect(m.tabs, `${width}: 页签左边缘`).toBe(m.policy)
    expect(m.policy, `${width}: 正文面板左边缘`).toBe(m.stats)
    // 刷新按钮贴住同一条内容列的右边缘
    expect(Math.abs((m.refreshRight ?? 0) - (m.contentRight ?? 0)), `${width}: 刷新右边缘`).toBeLessThanOrEqual(1)
    await page.screenshot({ path: `/tmp/cms-cache-column-${width}.png` })
  }
})

test('缓存管理：390px 对齐不溢出，页签范围与草稿行为不变', async ({ page }) => {
  installCache(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/settings/cache')
  await expect(page.getByTestId('file-cache-policy')).toBeVisible({ timeout: 20000 })
  const m = await page.evaluate(() => {
    const left = (sel: string) => Math.round(document.querySelector(sel)?.getBoundingClientRect().left ?? -1)
    return {
      docW: document.documentElement.scrollWidth,
      h1: left('.cache-management h1'),
      policy: left('[data-testid="file-cache-policy"]'),
      records: left('.records-panel'),
    }
  })
  expect(m.docW).toBe(390)
  expect(m.h1).toBe(m.policy)
  expect(m.records).toBe(m.policy)

  // 页头的「刷新」只属于文件页签；元数据页签只保留各自面板内的刷新
  const headerRefresh = page.locator('.cache-management .page-toolbar > .v-btn')
  await expect(headerRefresh).toHaveCount(1)
  await page.getByTestId('cache-search').locator('input').fill('书')
  await page.waitForTimeout(700)
  await page.getByRole('tab', { name: '元数据站点缓存' }).click()
  await expect(page.getByTestId('metadata-cache-settings')).toBeVisible({ timeout: 20000 })
  await expect(headerRefresh).toHaveCount(0)
  await page.getByRole('tab', { name: '文件缓存' }).click()
  await expect(page.getByTestId('cache-search').locator('input')).toHaveValue('书')
  await page.screenshot({ path: '/tmp/cms-cache-390.png' })
})
