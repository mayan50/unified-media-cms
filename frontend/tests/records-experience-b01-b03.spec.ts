/**
 * 整理记录的滚动、状态与返回，以及跨页面导航和书架快捷操作。
 * 全部使用 page.route() 模拟后端，不依赖真实库、真实任务与主预览 5297。
 */
import {test, expect, type Page, type Route} from '@playwright/test'

const json = (route: Route, body: unknown, status = 200) => route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})
const iso = (min = 0) => new Date(Date.UTC(2026, 10, 29, 10, min)).toISOString()

interface Flags {
  records: any[]
  tasks: any[]
  jobFail: boolean
  jobMissing: boolean
  runFail: boolean
  attemptsFail: boolean
  reads: {records: number; attempts: number}
}

function record(i: number, overrides: Record<string, unknown> = {}) {
  return {
    id: `run-${i}`, jobId: `job-${i}`, name: `批次 ${i}`, status: 'SUCCESS', displayStatus: 'SUCCESS',
    inputPath: `/books/${i}/来源.txt`, storageName: '本地存储', triggerType: 'MANUAL',
    createdAt: iso(i), finishedAt: iso(i + 1), errorMessage: null, counts: {SUCCESS: 2}, ...overrides,
  }
}

function presentedStatus(task: any) {
  if (task.resumeQueued && ['PENDING_ARBITRATION', 'FAILED'].includes(task.status)) return 'QUEUED_RESUME'
  return task.status === 'WARN' && task.warning?.acknowledgedAt ? 'SUCCESS' : task.status
}

const countsOf = (tasks: any[]) => {
  const counts: Record<string, number> = {}
  for (const task of tasks) {
    const status = presentedStatus(task)
    counts[status] = (counts[status] ?? 0) + 1
  }
  return counts
}

function jobIdOf(runId: string) {
  const suffix = /^run-(.+)$/.exec(runId)?.[1] ?? runId
  return suffix === 'latest' ? 'job-1' : `job-${suffix}`
}

async function install(page: Page, flags: Flags) {
  await Promise.all([
    page.route('https://fonts.googleapis.com/**', r => r.abort()),
    page.route('https://fonts.gstatic.com/**', r => r.abort()),
    page.routeWebSocket('**/ws', socket => socket.close()),
  ])
  flags.reads = {records: 0, attempts: 0}
  const refreshCounts = () => {
    const counts = countsOf(flags.tasks)
    for (const row of flags.records) {
      row.counts = {...counts}
      row.displayStatus = row.status = counts.WARN ? 'WARN' : 'SUCCESS'
    }
  }
  await page.route(url => url.pathname.startsWith('/api/'), (route: Route) => {
    const parsed = new URL(route.request().url()), path = parsed.pathname, method = route.request().method()
    if (method !== 'GET') {
      if (path === '/api/pipeline/warnings/acknowledge') {
        const {items} = JSON.parse(route.request().postData() ?? '{"items":[]}') as {items: {taskId: string}[]}
        for (const item of items) {
          const task = flags.tasks.find(task => task.id === item.taskId)
          if (task) task.warning = {...(task.warning ?? {}), acknowledgedAt: iso(20)}
        }
        refreshCounts()
        return json(route, {acknowledged: items.length})
      }
      return json(route, {})
    }
    if (path === '/api/processing-records') {
      flags.reads.records += 1
      const q = (parsed.searchParams.get('q') ?? '').trim()
      const items = flags.records.filter(row => !q || String(row.name).includes(q))
      return json(route, {items, total: items.length, page: 1, size: 20})
    }
    const job = /^\/api\/pipeline\/jobs\/([^/]+)$/.exec(path)
    if (job) {
      if (flags.jobMissing) return json(route, {message: '批次不存在'}, 404)
      if (flags.jobFail) return json(route, {message: '后端暂不可用'}, 503)
      return json(route, {id: job[1], name: `批次 ${job[1]}`, status: 'SUCCESS', errorMessage: null,
        executionGraph: {nodes: []}, sourceFileAction: 'NONE', triggerMode: 'MANUAL', createdAt: iso(0), updatedAt: iso(5)})
    }
    const runs = /^\/api\/pipeline\/jobs\/([^/]+)\/runs$/.exec(path)
    if (runs) {
      const counts = countsOf(flags.tasks)
      const run = {id: 'run-latest', jobId: runs[1], status: counts.WARN ? 'WARN' : 'SUCCESS', taskCount: flags.tasks.length,
        taskCounts: counts, startedAt: iso(0), finishedAt: iso(3), createdAt: iso(0), errorMessage: null}
      return json(route, {items: [run], total: 1, page: 1, size: 20})
    }
    const runDetail = /^\/api\/pipeline\/runs\/([^/]+)$/.exec(path)
    if (runDetail) {
      if (flags.runFail) return json(route, {message: '暂时读不到该运行'}, 503)
      if (runDetail[1] === 'run-missing') return json(route, {message: '运行不存在'}, 404)
      const counts = countsOf(flags.tasks)
      return json(route, {id: runDetail[1], jobId: jobIdOf(runDetail[1]!), status: counts.WARN ? 'WARN' : 'SUCCESS',
        taskCount: flags.tasks.length, taskCounts: counts, startedAt: iso(0), finishedAt: iso(3), createdAt: iso(0),
        errorMessage: null, sourceFileActionSnapshot: 'NONE', runConfigurationId: null})
    }
    const runTasks = /^\/api\/pipeline\/runs\/([^/]+)\/tasks$/.exec(path)
    if (runTasks) {
      const status = parsed.searchParams.get('status') ?? ''
      const search = (parsed.searchParams.get('search') ?? '').toLowerCase()
      const items = flags.tasks.filter(task => {
        const effective = presentedStatus(task)
        if (status && effective !== status) return false
        if (search && !String(task.filePath ?? '').toLowerCase().includes(search)) return false
        return true
      })
      return json(route, {items, total: items.length, page: 1, size: 50, nodeLabels: {}})
    }
    const taskDetail = /^\/api\/pipeline\/tasks\/([^/]+)\/detail$/.exec(path)
    if (taskDetail) {
      const task = flags.tasks.find(task => task.id === taskDetail[1])
      if (!task) return json(route, {message: '任务不存在'}, 404)
      return json(route, {task, asset: null, creators: [], externalIds: [], tags: [], categories: [], bookDetail: null})
    }
    if (/^\/api\/pipeline\/tasks\/[^/]+\/neighbors$/.test(path)) {
      return json(route, {previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0})
    }
    if (/^\/api\/pipeline\/tasks\/[^/]+\/node-attempts$/.test(path)) {
      flags.reads.attempts += 1
      if (flags.attemptsFail) return json(route, {message: '处理过程暂时读不到'}, 503)
      return json(route, {items: [], total: 0, page: 1, size: 100})
    }
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })
}

const flagsOf = (overrides: Partial<Flags> = {}): Flags => ({
  // 每页上限 20，但列表要够长才能验证滚动；mock 直接给 40 条。
  records: Array.from({length: 40}, (_, i) => record(i)),
  tasks: [], jobFail: false, jobMissing: false, runFail: false, attemptsFail: false,
  reads: {records: 0, attempts: 0}, ...overrides,
})

const scrollTop = (page: Page) => page.locator('.page-body').first().evaluate(el => el.scrollTop)
/** 滚到目标位置并返回容器实际接受的值（内容高度不同，最大值由布局决定）。 */
const scrollTo = (page: Page, target: number) => page.locator('.page-body').first().evaluate((el, value) => {
  el.scrollTop = value
  return el.scrollTop
}, target)

test('E03 从整理记录打开本次保存的版本并返回原批次上下文', async ({page}) => {
  await install(page, flagsOf())
  const taskPath = '/workshop/pipeline/tasks/task-reading?jobId=job-1&runId=run-1'
  const asset = {id: 'work-1', title: '整理样本'}
  const saved = {id: 'file-saved', contentVersionId: 'v-saved', fileName: 'saved.txt', mediaFormat: 'TXT',
    storageNode: {id: 'local', name: '本地', providerType: 'LOCAL'}, remotePath: '/archive/saved.txt',
    publicationPurpose: 'BOOK_DOCUMENT'}
  const later = {...saved, id: 'file-later', contentVersionId: 'v-later'}
  let unavailable = false
  await page.route('**/api/pipeline/tasks/task-reading/detail', route => json(route, {
    task: {id: 'task-reading', status: 'WARN', filePath: '/input/saved.txt', assetId: asset.id,
      contentVersionId: unavailable ? null : saved.contentVersionId},
    asset, contentVersionId: unavailable ? null : saved.contentVersionId,
    contentVersionUnavailable: unavailable, versionFiles: unavailable ? [] : [saved],
    creators: [], externalIds: [], tags: [], categories: [],
  }))
  await page.route('**/api/assets/work-1/detail?*', route => {
    expect(new URL(route.request().url()).searchParams.get('contentVersionId')).toBe(saved.contentVersionId)
    return json(route, {asset, contentVersionId: 'v-saved', files: [later, saved], creators: []})
  })
  await page.route('**/api/assets/work-1/reader-source/**', route => {
    expect(new URL(route.request().url()).pathname).toBe('/api/assets/work-1/reader-source/file-saved/saved.txt')
    return route.fulfill({contentType: 'text/plain; charset=utf-8', body: '第一章 初见\n本次保存版本正文。'})
  })

  await page.goto(taskPath)
  const read = page.getByRole('link', {name: '阅读本次版本', exact: true})
  await read.click()
  await expect(page).toHaveURL(/\/asset\/work-1\/reader\?versionId=v-saved&fileId=file-saved&/)
  await expect(page.getByText('本次保存版本正文。')).toBeVisible()
  await expect(page.getByRole('navigation', {name: '管理后台导航'})).toHaveCount(0)
  await expect(page.getByRole('navigation', {name: '资料库导航'})).toHaveCount(0)
  await page.getByTestId('rs-back').click()
  await expect(page).toHaveURL(taskPath)
  await expect(read).toBeVisible()

  unavailable = true
  await page.reload()
  await expect(page.getByTestId('node-attempt-timeline')).toBeVisible()
  await expect(read).toHaveCount(0)
})

test('F01 资料库与管理后台各有导航，整理与设置在同一后台切换', async ({page}) => {
  await install(page, flagsOf())
  await page.setViewportSize({width: 1440, height: 900})
  await page.emulateMedia({reducedMotion: 'reduce'})
  await page.goto('/workshop/pipeline/jobs')
  const adminNav = page.getByRole('navigation', {name: '管理后台导航'})
  const libraryNav = page.getByRole('navigation', {name: '资料库导航'})
  const records = adminNav.getByRole('link', {name: '整理记录', exact: true})
  const cache = adminNav.getByRole('link', {name: '缓存管理', exact: true})
  const main = page.locator('.app-main')
  await expect(records).toHaveAttribute('aria-current', 'page')
  await expect(libraryNav).toHaveCount(0)
  await expect(page.getByTestId('nav-pending-todo-btn')).toBeVisible()
  await expect(page.getByRole('button', {name: '搜索', exact: true})).toHaveCount(0)
  await expect(main).toHaveCSS('padding-left', '220px')
  await expect(main).toHaveCSS('transition-duration', '0s')
  await adminNav.evaluate(el => el.setAttribute('data-mount-probe', 'same'))

  await cache.click()
  await expect(page).toHaveURL('/settings/cache')
  await expect(cache).toHaveAttribute('aria-current', 'page')
  await expect(adminNav).toHaveAttribute('data-mount-probe', 'same')
  await expect(main).toHaveCSS('padding-left', '220px')

  await page.getByRole('link', {name: '返回资料库'}).click()
  await expect(page).toHaveURL('/')
  await expect(libraryNav.getByRole('link', {name: '首页', exact: true})).toHaveAttribute('aria-current', 'page')
  await expect(adminNav).toHaveCount(0)
  await expect(libraryNav.getByRole('link', {name: '缓存管理', exact: true})).toHaveCount(0)
  await expect(page.getByTestId('nav-pending-todo-btn')).toHaveCount(0)
  await expect(page.getByRole('button', {name: '搜索', exact: true})).toBeVisible()
  await expect(main).toHaveCSS('padding-left', '220px')

  await page.getByRole('button', {name: '展开或收起侧栏'}).click()
  await expect(main).toHaveCSS('padding-left', '60px')
  await page.getByRole('link', {name: '管理后台', exact: true}).click()
  await expect(page).toHaveURL('/workshop/files')
  await expect(adminNav.getByRole('link', {name: '文件管理', exact: true})).toHaveAttribute('aria-current', 'page')
  await expect(libraryNav).toHaveCount(0)
  await expect(main).toHaveCSS('padding-left', '60px')
})

test('C06 卡片和表格隐藏云盘编号，保留本地和对象存储的真实数字目录名', async ({page}) => {
  await install(page, flagsOf({records: [
    record(1, {inputPath: '/3570926491166312014', storageName: '书籍云盘', storageProviderType: 'CLOUD115'}),
    record(2, {inputPath: '/books/20261130', storageProviderType: 'LOCAL'}),
    record(3, {inputPath: '/published/20251130', storageProviderType: 'WEBDAV'}),
    record(4, {inputPath: '/20241130', storageProviderType: 'S3'}),
  ]}))
  await page.goto('/workshop/pipeline/jobs')
  const cloud = page.locator('.record-source[title="/3570926491166312014"]')
  for (const view of ['卡片视图', '表格视图']) {
    await page.getByRole('button', {name: view, exact: true}).click()
    await expect(cloud).toContainText('书籍云盘')
    await expect(cloud).not.toContainText('3570926491166312014')
    for (const directory of ['20261130', '20251130', '20241130']) {
      await expect(page.locator('.record-source').filter({hasText: directory})).toBeVisible()
    }
  }
})

test('F01 窄屏侧栏可键盘打开和关闭，换页后收回并保持内容宽度', async ({page}) => {
  await install(page, flagsOf())
  await page.setViewportSize({width: 390, height: 844})
  await page.goto('/workshop/pipeline/jobs')
  await expect(page.locator('article[data-record-id="run-0"]')).toBeVisible()
  const toggle = page.getByRole('button', {name: '展开或收起侧栏'})
  const nav = page.getByRole('navigation', {name: '管理后台导航'})
  await expect(nav).toHaveCount(0)
  await toggle.press('Enter')
  await expect(toggle).toHaveAttribute('aria-expanded', 'true')
  const current = nav.getByRole('link', {name: '整理记录', exact: true})
  await expect(current).toBeFocused()
  await current.press('Escape')
  await expect(toggle).toBeFocused()
  await expect(toggle).toHaveAttribute('aria-expanded', 'false')

  await toggle.press('Enter')
  await nav.getByRole('link', {name: '缓存管理', exact: true}).click()
  await expect(page).toHaveURL('/settings/cache')
  await expect(toggle).toHaveAttribute('aria-expanded', 'false')
  await expect(nav).toHaveCount(0)
  await expect(page.locator('.app-main')).toHaveCSS('padding-left', '0px')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)

  await page.getByRole('link', {name: '返回资料库'}).click()
  await expect(page).toHaveURL('/')
  await toggle.press('Enter')
  const libraryNav = page.getByRole('navigation', {name: '资料库导航'})
  await expect(libraryNav.getByRole('link', {name: '首页', exact: true})).toBeFocused()
  await expect(nav).toHaveCount(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
})

test('C02 书卡菜单直接打开混合搜索，查询与关闭保留书架筛选和页码', async ({page}) => {
  await install(page, flagsOf())
  const asset = {id: 'work-1', title: '书架测试', authors: '书架作者', mediaType: 'BOOK', categoryNames: [], tagNames: []}
  await page.route('**/api/assets/facets*', route => json(route, {categories: [], tags: [], mediaTypes: ['BOOK'], completionStatuses: []}))
  await page.route('**/api/assets/query?*', route => json(route, {items: [asset], total: 61}))
  await page.route('**/api/assets/work-1/content-versions', route => json(route, [
    {id: 'edition-one', selected: true, rowVersion: 4, logicalName: '书架版本.txt'},
  ]))
  await page.route('**/api/assets/work-1/detail?*', route => json(route, {externalIds: []}))
  await page.route('**/api/scrape/sources?*', route => json(route, [
    {source: 'jjwxc', label: '晋江文学城', enabledByDefault: true, searchFields: []},
    {source: 'douban', label: '豆瓣图书', enabledByDefault: false, searchFields: []},
  ]))
  const searches: unknown[] = []
  await page.route('**/api/scrape/hybrid-search', route => {
    searches.push(route.request().postDataJSON())
    return json(route, {results: [], sourceOutcomes: []})
  })

  const shelf = '/?type=BOOK&q=书架&page=2'
  await page.goto(shelf)
  const shelfUrl = page.url()
  await page.getByTestId('lib-card').click({button: 'right'})
  await page.getByText('查询作品资料', {exact: true}).click()
  const dialog = page.getByRole('dialog').filter({has: page.getByTestId('hybrid-search-sources')})
  await expect(dialog).toBeVisible()
  await expect(dialog.locator('input').nth(0)).toHaveValue('书架测试')
  await expect(dialog.locator('input').nth(1)).toHaveValue('书架作者')
  expect(searches).toEqual([])
  await dialog.getByTestId('hybrid-search-submit').click()
  await expect.poll(() => searches).toEqual([expect.objectContaining({
    title: '书架测试', author: '书架作者', sources: ['jjwxc'],
  })])
  await dialog.getByRole('button', {name: '关闭', exact: true}).click()
  await expect(dialog).toHaveCount(0)
  await expect(page).toHaveURL(shelfUrl)
  await expect(page.getByTestId('lib-card')).toContainText('书架测试')
})

test('C01 书架把格式和缺失资料交给服务端，空结果仍可直接清除', async ({page}) => {
  await install(page, flagsOf())
  await page.setViewportSize({width: 390, height: 844})
  const shelfAsset = {id: 'book-1', title: '筛选样本', authors: null, mediaType: 'BOOK', categoryNames: [], tagNames: []}
  const queries: URLSearchParams[] = []
  await page.route('**/api/assets/facets*', route => json(route, {
    categories: [], tags: [], mediaTypes: ['BOOK'], completionStatuses: [], formats: ['EPUB', 'TXT'],
  }))
  await page.route('**/api/assets/query?*', route => {
    const params = new URL(route.request().url()).searchParams
    queries.push(params)
    const items = params.getAll('missing').includes('summary') ? [] : [shelfAsset]
    return json(route, {items, total: items.length})
  })
  await page.goto('/?type=BOOK&sort=title&format=EPUB&missing=author')
  await expect(page.getByTestId('library-filter-chip-format')).toHaveText('EPUB')
  await expect(page.getByTestId('library-filter-chip-missing-author')).toHaveText('缺作者')
  await expect(page.getByTestId('lib-card')).toContainText('筛选样本')

  await page.getByRole('button', {name: '筛选资料库'}).click()
  await page.getByTestId('library-format-filter').click()
  await page.getByRole('option', {name: 'TXT', exact: true}).click()
  await page.getByTestId('library-missing-filter').click()
  await page.getByRole('option', {name: '缺简介', exact: true}).click()
  await page.keyboard.press('Escape')
  await page.getByRole('dialog').getByRole('button', {name: '关闭', exact: true}).first().click()
  await expect(page.getByTestId('library-filter-chip-missing-summary')).toBeVisible()
  await expect.poll(() => queries.at(-1)?.get('format')).toBe('TXT')
  await expect.poll(() => queries.at(-1)?.getAll('missing')).toEqual(['author', 'summary'])
  await expect(page.getByTestId('library-empty-clear-filters')).toBeVisible()
  await page.reload()
  await expect(page.getByTestId('library-filter-chip-missing-summary')).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)

  await page.getByTestId('library-empty-clear-filters').click()
  await expect(page.getByTestId('lib-card')).toContainText('筛选样本')
  expect(new URL(page.url()).searchParams.get('sort')).toBe('title')
  expect(new URL(page.url()).searchParams.has('format')).toBe(false)
  expect(new URL(page.url()).searchParams.has('missing')).toBe(false)
})

test('B01 长列表进详情再返回恢复原位置', async ({page}) => {
  const flags = flagsOf()
  await install(page, flags)
  await page.setViewportSize({width: 1440, height: 900})
  await page.goto('/workshop/pipeline/jobs')
  await expect(page.locator('article.record-row')).toHaveCount(40)

  const saved = await scrollTo(page, 900)
  // 卡片列表必须真的能滚动，否则这条回归没有意义。
  expect(saved).toBeGreaterThan(100)

  await page.locator('article[data-record-id="run-7"] .record-main').click()
  await expect(page).toHaveURL(/\/workshop\/pipeline\/jobs\/job-7/)
  await expect(page.getByRole('heading', {name: '批次 job-7'})).toBeVisible()

  await page.goBack()
  await expect(page.locator('article.record-row')).toHaveCount(40)
  // 返回后应回到离开时的位置：与离开时写入的位置一致，而不是顶部。
  const persisted = await page.evaluate(() => JSON.parse(sessionStorage.getItem('view:records:/workshop/pipeline/jobs') || '{}').scrollTop as number)
  expect(persisted).toBeGreaterThan(100)
  expect(persisted).toBeLessThanOrEqual(saved)
  await expect.poll(async () => Math.abs(await scrollTop(page) - persisted)).toBeLessThanOrEqual(2)
})

test('B01 留在列表时自动刷新只更新数据，保持滚动、已生效筛选与展开状态', async ({page}) => {
  const records = Array.from({length: 40}, (_, i) => record(i, i === 0 ? {status: 'RUNNING', displayStatus: 'RUNNING', counts: {RUNNING: 1}} : {}))
  const flags = flagsOf({records})
  await install(page, flags)
  await page.setViewportSize({width: 1440, height: 900})
  await page.goto('/workshop/pipeline/jobs?q=批次')
  await expect(page.locator('article.record-row')).toHaveCount(40)

  // 展开一个批次，刷新后展开状态不能丢。
  await page.locator('article[data-record-id="run-0"] [data-testid="record-expand-btn"]').click()
  await expect(page.locator('article[data-record-id="run-0"]').getByText('本批暂无文件任务')).toBeVisible()

  // 输入但未回车：刷新不能把草稿当成筛选条件。
  const search = page.locator('.record-filters input').first()
  await search.fill('批次三体')
  // 输入框获得焦点会把容器滚到顶部，因此先输入再滚到浏览位置。
  const saved = await scrollTo(page, 800)
  expect(saved).toBeGreaterThan(100)

  const before = flags.reads.records
  // 首批 RUNNING 触发 5 秒轮询；第二次响应把该批次改成已完成。
  flags.records[0] = {...flags.records[0], status: 'SUCCESS', displayStatus: 'SUCCESS', counts: {SUCCESS: 2}}
  await expect.poll(() => flags.reads.records, {timeout: 15000}).toBeGreaterThan(before)

  await expect(page.locator('article[data-record-id="run-0"]')).toContainText('成功')
  expect(Math.abs(await scrollTop(page) - saved)).toBeLessThanOrEqual(2)
  await expect(search).toHaveValue('批次三体')
  await expect(page.locator('article.record-row')).toHaveCount(40)
  await expect(page.locator('article[data-record-id="run-0"]').getByText('本批暂无文件任务')).toBeVisible()
  expect(new URL(page.url()).searchParams.get('q')).toBe('批次')
})

test('B02 从警告数量定位对应任务，确认后详情与列表数字同步且已完成总数不变', async ({page}) => {
  const tasks = [
    {id: 'task-ok', status: 'SUCCESS', filePath: '/books/正常.txt', displayFileName: '正常.txt', errorMessage: null, warning: null},
    {id: 'task-warn', status: 'WARN', filePath: '/books/警告.txt', displayFileName: '警告.txt', errorMessage: null,
      warning: {fingerprint: 'a'.repeat(32), acknowledgedAt: null}},
  ]
  const flags = flagsOf({records: [record(1, {status: 'WARN', displayStatus: 'WARN', counts: {SUCCESS: 1, WARN: 1}})], tasks})
  await install(page, flags)
  await page.goto('/workshop/pipeline/jobs')

  const card = page.locator('article[data-record-id="run-1"]')
  await expect(card.getByTestId('completed-file-count')).toHaveText('已完成 2 / 2')
  await card.getByRole('button', {name: '警告 1', exact: true}).click()

  // 点警告数直接进入本次运行，并已按警告筛选。
  await expect(page).toHaveURL(/runId=run-1/)
  await expect(page).toHaveURL(/status=WARN/)
  const table = page.locator('.rt-panel')
  await expect(table.locator('.rt-tr')).toHaveCount(1)
  await expect(table).toContainText('警告.txt')

  await page.getByRole('button', {name: '消除警告', exact: true}).click()
  await expect(page.getByTestId('completed-file-count')).toHaveText('已完成 2 / 2')
  await expect(page.locator('.outcome-summary').getByRole('button', {name: '成功 2', exact: true})).toBeVisible()
  await expect(page.locator('.outcome-summary').getByRole('button', {name: /警告/})).toHaveCount(0)

  await page.goBack()
  const returned = page.locator('article[data-record-id="run-1"]')
  await expect(returned.getByTestId('completed-file-count')).toHaveText('已完成 2 / 2')
  await expect(returned.getByRole('button', {name: '成功 2', exact: true})).toBeVisible()
})

test('运行详情把已裁决排队和仍待裁决分开统计、筛选与显示', async ({page}) => {
  const outcome = {waiting: {kind: 'SOURCE', candidates: 2}}
  const tasks = [
    {id: 'done-decision', status: 'PENDING_ARBITRATION', resumeQueued: true, scrapeStatus: 'ARBITRATION_RESOLVED',
      displayFileName: '已确认.txt', filePath: '/books/已确认.txt', organizationOutcome: outcome},
    {id: 'new-decision', status: 'PENDING_ARBITRATION', displayFileName: '待确认.txt',
      filePath: '/books/待确认.txt', organizationOutcome: outcome},
  ]
  await install(page, flagsOf({records: [record(1, {counts: countsOf(tasks)})], tasks}))
  await page.goto('/workshop/pipeline/jobs')
  await page.getByRole('link', {name: '查看详情：批次 1'}).click()
  const overview = page.locator('.outcome-summary')
  const counts = page.locator('.rt-chips')
  await expect(overview.getByRole('button', {name: '待裁决 1', exact: true})).toBeVisible()
  await expect(counts).toContainText('待裁决 1')
  await expect(counts).toContainText('已排队 1')
  const queuedRow = page.locator('.rt-tr').filter({hasText: '已确认.txt'})
  await expect(queuedRow).toContainText('已排队')
  await expect(queuedRow).not.toContainText('多个候选')
  await overview.getByRole('button', {name: '已排队 1', exact: true}).click()
  await expect(page.locator('.rt-tr')).toHaveCount(1)
  await expect(queuedRow).toBeVisible()
})

test('B03 批次读取 503 报服务原因并可原地重试，404 才报记录不存在', async ({page}) => {
  const flags = flagsOf({jobFail: true})
  await install(page, flags)
  await page.goto('/workshop/pipeline/jobs/job-1')

  const failed = page.getByTestId('job-load-error')
  await expect(failed).toContainText('服务暂时不可用（HTTP 503）')
  await expect(failed).not.toContainText('不存在')
  await expect(page.getByTestId('job-not-found')).toHaveCount(0)
  await expect(page).toHaveURL(/\/workshop\/pipeline\/jobs\/job-1/)

  flags.jobFail = false
  await page.getByTestId('job-load-retry').click()
  await expect(page.getByTestId('job-load-error')).toHaveCount(0)
  await expect(page.getByRole('heading', {name: '批次 job-1'})).toBeVisible()

  // 只有确认不存在才走「记录不存在」，且不显示服务错误。
  flags.jobMissing = true
  await page.goto('/workshop/pipeline/jobs/job-404')
  await expect(page.getByTestId('job-not-found')).toBeVisible()
  await expect(page.getByTestId('job-load-error')).toHaveCount(0)
})

test('B03 指定运行暂时读失败保留原运行与文件列表并可原地重试，404 才回退最新', async ({page}) => {
  const flags = flagsOf({runFail: true, tasks: [{id: 'task-a', status: 'SUCCESS', filePath: '/books/a.txt', displayFileName: 'a.txt', errorMessage: null, warning: null}]})
  await install(page, flags)
  await page.goto('/workshop/pipeline/jobs/job-1?runId=run-latest')

  const overview = page.getByTestId('run-overview-error')
  await expect(overview).toContainText('服务暂时不可用（HTTP 503）')
  await expect(page).toHaveURL(/runId=run-latest/)
  // 概览失败不影响文件列表独立读取。
  await expect(page.locator('.rt-panel').locator('.rt-tr')).toHaveCount(1)

  flags.runFail = false
  await page.getByTestId('run-overview-retry').click()
  await expect(overview).toHaveCount(0)
  await expect(page.locator('.outcome-summary')).toBeVisible()

  // 404 才是明确不存在：回退最新运行并说明原因。
  await page.goto('/workshop/pipeline/jobs/job-1?runId=run-missing')
  await expect(page).toHaveURL(/runId=run-latest/)
  await expect(page.getByText('指定的运行记录不存在或不属于当前作业，已回退到最新运行')).toBeVisible()
})

test('B03 任务处理过程：确实无记录与临时读失败分开，各自可恢复', async ({page}) => {
  const flags = flagsOf({tasks: [{id: 'task-1', status: 'SUCCESS', filePath: '/books/a.txt', displayFileName: 'a.txt', errorMessage: null, warning: null}]})
  await install(page, flags)
  await page.goto('/workshop/pipeline/tasks/task-1')
  await expect(page.getByTestId('node-attempt-timeline')).toContainText('暂无处理记录')

  flags.attemptsFail = true
  await page.reload()
  const failed = page.getByTestId('node-attempts-error')
  await expect(failed).toContainText('服务暂时不可用（HTTP 503）')
  await expect(failed).not.toContainText('暂无处理记录')

  flags.attemptsFail = false
  await page.getByTestId('node-attempts-retry').click()
  await expect(page.getByTestId('node-attempts-error')).toHaveCount(0)
  await expect(page.getByTestId('node-attempt-timeline')).toContainText('暂无处理记录')
})
