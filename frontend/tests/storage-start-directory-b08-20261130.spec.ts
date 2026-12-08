/**
 * B08 通用存储节点起始目录：显式路径 > 有效记忆 > 节点默认根目录。
 * 同时核对读失败/慢响应/窄屏/长路径下共用选择器的真实表现（全模拟 API）。
 */
import {test, expect, type Page, type Route} from '@playwright/test'

const json = (route: Route, body: unknown, status = 200) => route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})
const STORAGE_KEY = 'umcms.storage.startDirectory.v1'

const nodes = [
  {id: 'local', name: '本地', providerType: 'LOCAL', isReadonly: false, isMaintaining: false, connectionConfig: {}, credentialStates: {}, autoSwitchThreshold: 0, createdAt: '2026-01-01T00:00:00Z'},
  {id: 'remote', name: '远端', providerType: 'WEBDAV', isReadonly: false, isMaintaining: false, connectionConfig: {}, credentialStates: {}, autoSwitchThreshold: 0, createdAt: '2026-01-01T00:00:00Z'},
]

/** 目录树：/ → books, docs；/books → 2024；/books/2024 → novels。 */
const tree: Record<string, string[]> = {
  '/': ['books', 'docs'],
  '/books': ['2024'],
  '/books/2024': ['novels'],
  '/books/2024/novels': [],
  '/docs': [],
  '/gone': [],
  '/deep/a/b/c/many-levels-down': [],
}
const longPath = '/deep/a/b/c/many-levels-down'

type MockOptions = {
  /** 运行时追加要失败的路径，用来模拟「已经选好目录后，这个目录突然读不出来」。 */
  failNext?: string[]
  /** 让 /api/storage-nodes 慢返回。 */
  nodesDelay?: number
  browseDelay?: number
}

async function mock(page: Page, options: MockOptions = {}) {
  const browseCalls: string[] = []
  const failNext = options.failNext ?? []
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
  await page.routeWebSocket('**/ws', ws => ws.close())
  await page.route(url => url.pathname.startsWith('/api/'), async (route: Route) => {
    const url = new URL(route.request().url()), path = url.pathname
    if (path === '/api/storage-nodes') {
      if (options.nodesDelay) await new Promise(r => setTimeout(r, options.nodesDelay))
      return json(route, nodes)
    }
    const browse = path.match(/^\/api\/storage-nodes\/([^/]+)\/browse$/)
    if (browse) {
      const dir = url.searchParams.get('path') || '/'
      browseCalls.push(dir)
      if (options.browseDelay) await new Promise(r => setTimeout(r, options.browseDelay))
      const index = failNext.indexOf(dir)
      if (index >= 0) {
        failNext.splice(index, 1)
        return json(route, {message: '目录暂时无法读取'}, 503)
      }
      const names = tree[dir]
      if (!names) return json(route, {message: '目录不存在'}, 404)
      const parts = dir.split('/').filter(Boolean)
      const breadcrumbs = [{name: '/', path: '/'}, ...parts.map((name, i) => ({name, path: '/' + parts.slice(0, i + 1).join('/')}))]
      return json(route, {
        entries: names.map(name => ({name, path: `${dir === '/' ? '' : dir}/${name}`, is_dir: true})),
        breadcrumbs,
        notice: null,
      })
    }
    if (path === '/api/organizer-directory-watches/capabilities') return json(route, {modes: ['INTERVAL', 'CRON', 'WATCH']})
    if (path === '/api/organizer-directory-watches') return json(route, [])
    if (path === '/api/schedule-preview') return json(route, {nextRuns: []})
    if (path === '/api/processing-records') return json(route, {items: [], total: 0, page: 1, size: 1})
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })
  return {browseCalls, failNext}
}

/** 打开整理规则对话框里的共用目录选择器；带 node/path 参数时页面会自己打开对话框。 */
async function openSelector(page: Page, options: {alreadyOpen?: boolean} = {}) {
  const dialog = page.getByRole('dialog')
  if (!options.alreadyOpen) await page.getByRole('button', {name: '添加规则'}).first().click()
  await expect(dialog).toBeVisible()
  const input = dialog.getByRole('textbox', {name: '整理目录', exact: true})
  await input.click()
  const panel = page.locator('.browser-panel')
  await expect(panel).toBeVisible()
  return {dialog, input, panel}
}

async function chooseDirectory(panel: ReturnType<Page['locator']>, ...segments: string[]) {
  for (const [index, name] of segments.entries()) {
    if (index < segments.length - 1) await panel.getByRole('button', {name: `展开全部 ${name}`, exact: true}).click()
    else await panel.getByRole('button', {name, exact: true}).click()
  }
}

test('B08 选定目录后重开从该目录继续，但不会自动成为提交值', async ({page}) => {
  const {browseCalls} = await mock(page)
  await page.goto('/workshop/automatic')
  const first = await openSelector(page)
  // 首次没有记忆：从节点默认根目录开始。
  await expect(first.panel.locator('.sps-crumb').last()).toHaveText('/')
  expect(browseCalls[0]).toBe('/')
  await chooseDirectory(first.panel, 'books', '2024')
  await expect(first.input).toHaveValue('/books/2024')
  await expect(first.panel).not.toBeVisible()

  // 关闭对话框再打开：起点是上次选定的目录，值仍然是空的。
  await first.dialog.getByRole('button', {name: '取消', exact: true}).click()
  await expect(first.dialog).not.toBeVisible()
  const second = await openSelector(page)
  await expect(second.input).toHaveValue('')
  await expect(second.panel.locator('.sps-crumb.current')).toHaveText('2024')
  await expect(second.panel.getByRole('button', {name: 'novels', exact: true})).toBeVisible()
  expect(browseCalls.at(-1)).toBe('/books/2024')
})

test('B08 显式路径优先于记忆，记忆按节点分别生效', async ({page}) => {
  const {browseCalls} = await mock(page)
  await page.addInitScript(key => {
    localStorage.setItem(key, JSON.stringify({local: '/books/2024', remote: '/docs'}))
  }, STORAGE_KEY)
  // 显式路径：链接带入的目录，不能被记忆或默认值替换。
  await page.goto('/workshop/automatic?node=local&path=/books')
  const {input, panel} = await openSelector(page, {alreadyOpen: true})
  await expect(panel.locator('.sps-crumb.current')).toHaveText('books')
  await expect(input).toHaveValue('/books')
  expect(browseCalls.at(-1)).toBe('/books')

  // 换节点：用该节点自己的记忆，而不是上一个节点的位置。
  await panel.getByRole('radio', {name: /远端/}).click()
  await expect(panel.locator('.sps-crumb.current')).toHaveText('docs')
  expect(browseCalls.at(-1)).toBe('/docs')
})

test('B08 记忆无效时退回节点默认根目录，不拿相对路径当起点', async ({page}) => {
  const {browseCalls} = await mock(page)
  await page.addInitScript(key => {
    localStorage.setItem(key, JSON.stringify({local: '../outside', remote: '/'}))
  }, STORAGE_KEY)
  await page.goto('/workshop/automatic')
  const {panel} = await openSelector(page)
  await expect(panel.locator('.sps-crumb.current')).toHaveText('/')
  expect(browseCalls).not.toContain('../outside')
  expect(browseCalls[0]).toBe('/')
  // 根目录不算有效记忆，也不能被写回。
  const stored = await page.evaluate(key => localStorage.getItem(key), STORAGE_KEY)
  expect(stored).toBe(JSON.stringify({local: '../outside', remote: '/'}))
})

test('B08 记忆目录读不出来时退回根目录、忘掉该记忆，并说明原因', async ({page}) => {
  const {browseCalls} = await mock(page, {failNext: ['/gone']})
  await page.addInitScript(([key, path]) => {
    localStorage.setItem(key, JSON.stringify({local: path}))
  }, [STORAGE_KEY, '/gone'] as const)
  await page.goto('/workshop/automatic')
  const {panel} = await openSelector(page)
  await expect(panel.getByText('输入的目录暂时无法访问，仍可在下方浏览选择。')).toBeVisible()
  await expect(panel.locator('.sps-crumb.current')).toHaveText('/')
  await expect(panel.getByRole('button', {name: 'books', exact: true})).toBeVisible()
  // 坏记忆已忘掉：下次打开不再落回同一个读不出来的目录。
  expect(browseCalls.filter(call => call === '/gone')).toHaveLength(1)
  await page.getByRole('dialog').getByRole('button', {name: '取消', exact: true}).click()
  const again = await openSelector(page)
  await expect(again.panel.locator('.sps-crumb.current')).toHaveText('/')
  expect(browseCalls.filter(call => call === '/gone')).toHaveLength(1)
})

test('B08 读失败后重选当前节点即重试，已选目录不被清空', async ({page}) => {
  const {browseCalls, failNext} = await mock(page)
  await page.goto('/workshop/automatic')
  const {input, panel} = await openSelector(page)
  await chooseDirectory(panel, 'books')
  await expect(input).toHaveValue('/books')

  // 已选目录突然读不出来：退回根目录并说明原因，但不清掉已选值。
  await input.click()
  await expect(panel).toBeVisible()
  failNext.push('/books')
  await panel.getByRole('radio', {name: /本地/}).click()
  await expect(panel.getByText('输入的目录暂时无法访问，仍可在下方浏览选择。')).toBeVisible()
  await expect(panel.locator('.sps-crumb.current')).toHaveText('/')
  await expect(input).toHaveValue('/books')

  // 再点一次同一个节点＝按当前值重试读取，列表恢复、提示消失。
  await panel.getByRole('radio', {name: /本地/}).click()
  await expect(panel.locator('.sps-crumb.current')).toHaveText('books')
  await expect(panel.getByRole('button', {name: '2024', exact: true})).toBeVisible()
  await expect(panel.getByText('输入的目录暂时无法访问，仍可在下方浏览选择。')).toHaveCount(0)
  await expect(input).toHaveValue('/books')
  expect(browseCalls.filter(call => call === '/books').length).toBeGreaterThanOrEqual(3)
})

test('B08 慢响应时先给进度并禁用选定，窄屏与长路径都不溢出', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  const {browseCalls} = await mock(page, {nodesDelay: 1200, browseDelay: 400})
  await page.addInitScript(([key, path]) => {
    localStorage.setItem(key, JSON.stringify({local: path}))
  }, [STORAGE_KEY, longPath] as const)
  await page.goto('/workshop/automatic')
  const {input, panel} = await openSelector(page)
  await expect(panel.locator('.v-progress-linear:not([aria-hidden="true"])').first()).toBeVisible()
  await expect(panel.locator('.choose-directory')).toBeDisabled()
  // 记住的长路径仍能作为起点打开。
  await expect(panel.locator('.sps-crumb.current')).toHaveText('many-levels-down')
  expect(browseCalls.at(-1)).toBe(longPath)
  await expect(panel.locator('.choose-directory')).toBeEnabled()
  const box = await panel.boundingBox()
  expect(box).not.toBeNull()
  expect(box!.x).toBeGreaterThanOrEqual(0)
  expect(box!.x + box!.width).toBeLessThanOrEqual(390.5)
  expect(await panel.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await page.screenshot({path: '/tmp/cms-b08-selector-narrow.png', animations: 'disabled'})
  // 窄屏选定当前目录：可读名与提交值一致。
  await panel.locator('.choose-directory').click()
  await expect(panel).not.toBeVisible()
  await expect(input).toHaveValue(longPath)
})
