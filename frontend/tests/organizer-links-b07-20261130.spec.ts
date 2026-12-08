/**
 * B07 整理配置串联：整理设置/路径规则/资源库互链，显示当前生效规则，
 * 变量标签写明「点击插入 / 拖动 / 手输」且带可读名称。
 */
import {test, expect, type Page, type Route} from '@playwright/test'

const json = (route: Route, body: unknown, status = 200) => route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})

const rules = [
  {id: 'r1', libraryId: null, mediaCategory: 'BOOK', pathTemplate: '{{asset.title}}/{{material.fileName}}', priority: 0, attachmentRole: 'ALL'},
  {id: 'r2', libraryId: null, mediaCategory: 'COMIC', pathTemplate: '{{asset.title}}/卷{{comic.volume}}/{{material.fileName}}', priority: 0, attachmentRole: 'ALL'},
  {id: 'r3', libraryId: 'lib-1', mediaCategory: 'ALL', pathTemplate: '{{asset.author}}/{{asset.title}}/{{material.fileName}}', priority: 10, attachmentRole: 'ALL'},
]
const libraries = [{id: 'lib-1', name: '主书库', type: 'BOOK', location: '/library', enabled: true}]
const variables = [
  {name: 'asset.title', scope: 'common', type: 'string'},
  {name: 'asset.author', scope: 'book', type: 'string'},
  {name: 'material.fileName', scope: 'common', type: 'string'},
]

async function mock(page: Page, options: {routingFail?: boolean; organizerFail?: boolean; rulesOverride?: unknown[]; writes?: string[]} = {}) {
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route(url => url.pathname.startsWith('/api/'), (route: Route) => {
    const path = new URL(route.request().url()).pathname, method = route.request().method()
    if (path === '/api/storage-routings' && method === 'GET') {
      if (options.routingFail) return json(route, {message: '规则读取失败'}, 503)
      return json(route, options.rulesOverride ?? rules)
    }
    if (path === '/api/storage-routings/preview') {
      const {libraryId, pathTemplate, title, author, fileName} = route.request().postDataJSON()
      if (pathTemplate) return json(route, {relativePath: '编辑预览/正文.txt', template: pathTemplate})
      const template = libraryId === 'lib-1' ? rules[2]!.pathTemplate : rules[0]!.pathTemplate
      return json(route, {relativePath: [libraryId === 'lib-1' ? author : null, title, fileName].filter(Boolean).join('/'), template})
    }
    if (method !== 'GET') options.writes?.push(path)
    if (path === '/api/storage-routings/variables') return json(route, variables)
    if (path === '/api/libraries') return json(route, libraries)
    if (path === '/api/products/novel-organizer/capabilities') {
      return json(route, [
        {id: 'metadata.jjwxc', name: '晋江文学城', installed: true, configured: true, state: 'READY_UNCHECKED', reason: '就绪', pluginId: 'jjwxc', nodeType: 'METADATA', enabledByDefault: true, group: 'metadata'},
        {id: 'metadata.douban', name: '豆瓣读书', installed: true, configured: true, state: 'READY_UNCHECKED', reason: '就绪', pluginId: 'douban', nodeType: 'METADATA', enabledByDefault: true, group: 'metadata'},
        {id: 'enrich.ocr', name: 'OCR 识别', installed: true, configured: true, state: 'READY_UNCHECKED', reason: '就绪', pluginId: 'ocr', nodeType: 'OCR', enabledByDefault: false, group: 'enrichment'},
      ])
    }
    if (path === '/api/products/novel-organizer/default-policy') {
      if (options.organizerFail) return json(route, {message: '设置暂时不可读'}, 503)
      return json(route, {capabilities: {}, retries: 3, exhausted: 'continue', targetConflictPolicy: 'ASK',
        sourcePriorities: {}, extensionOrder: [], internetSupplement: {enabled: false, requiredFields: []},
        recognizeFragments: true, compareTexts: true})
    }
    if (path === '/api/internet-metadata/settings') return json(route, {configuration: {modelId: null, modelSelection: null, providers: []}, providers: []})
    if (path === '/api/ai') return json(route, {services: [], bindings: {}})
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })
}

test('B07 整理设置显示当前生效的路径规则，并可直达路径规则与资源库', async ({page}) => {
  await mock(page)
  await page.goto('/settings/organizer')

  const effective = page.getByTestId('organizer-effective-rules')
  await expect(effective).toContainText('全局默认 2 条')
  await expect(effective).toContainText('资源库 1 条')
  await expect(effective).toContainText('资源库规则，未命中再用全局')
  // 保存范围必须说清：这里保存的是全局默认，不是库级或本次运行。
  await expect(effective).toContainText('保存范围是全局默认')

  await expect(page.getByTestId('organizer-open-routing')).toHaveAttribute('href', '/settings/routing')
  await expect(page.getByTestId('organizer-open-libraries')).toHaveAttribute('href', '/settings/resource-libraries')

  await page.getByTestId('organizer-open-routing').click()
  await expect(page).toHaveURL(/\/settings\/routing/)
  await expect(page.getByTestId('routing-effective')).toContainText('全局默认 2 条')
  await page.screenshot({path: '/tmp/cms-b07-organizer-1440.png', animations: 'disabled'})
})

test('B07 路径规则页写明当前生效范围，并可回到整理设置与资源库', async ({page}) => {
  await mock(page)
  await page.goto('/settings/routing')

  await expect(page.getByTestId('routing-effective')).toContainText('全局默认 2 条')
  await expect(page.getByTestId('routing-effective')).toContainText('资源库 1 条')
  await expect(page.getByTestId('routing-open-organizer')).toHaveAttribute('href', '/settings/organizer')
  await expect(page.getByTestId('routing-open-libraries')).toHaveAttribute('href', '/settings/resource-libraries')

  await page.getByTestId('routing-open-organizer').click()
  await expect(page).toHaveURL(/\/settings\/organizer/)
  await page.goto('/settings/routing')
  await expect(page.getByTestId('routing-effective')).toContainText('全局默认 2 条')
  await page.screenshot({path: '/tmp/cms-b07-routing-1440.png', animations: 'disabled'})
})

test('B07 规则为空时如实说明默认命名，不显示 0 条规则卡片', async ({page}) => {
  await mock(page, {rulesOverride: []})
  await page.goto('/settings/routing')
  await expect(page.getByTestId('routing-effective')).toContainText('暂无规则，按「作品名/文件名」保存')
})

test('F02 同名策略与路径配置放在同一处，路径规则可按所选库预演', async ({page}) => {
  const writes: string[] = []
  await mock(page, {writes})
  await page.goto('/settings/organizer')
  const archive = page.getByTestId('organizer-effective-rules')
  await expect(archive.getByTestId('global-conflict-policy-select')).toBeVisible()
  await expect(page.getByTestId('organizer-open-routing')).toHaveCount(1)
  await archive.getByTestId('organizer-open-routing').click()
  const result = page.getByTestId('routing-sample-path')
  await expect(result).toHaveText('示例图书/示例图书.txt')

  await page.getByTestId('routing-sample-scope').click()
  await page.getByRole('option', {name: '主书库', exact: true}).click()
  await expect(result).toHaveText('示例作者/示例图书/示例图书.txt')
  expect(writes).toEqual([])
})

test('F02 读取失败时不显示默认路径，整理设置失败也可以去路径规则', async ({page}) => {
  const options = {organizerFail: true, routingFail: true}
  await mock(page, options)
  await page.goto('/settings/organizer')
  await expect(page.getByTestId('organizer-error')).toBeVisible()
  const archive = page.getByTestId('organizer-effective-rules')
  await expect(archive.getByRole('button', {name: '重试', exact: true})).toBeVisible()
  await expect(archive).not.toContainText('尚未配置路径规则')
  options.routingFail = false
  await archive.getByRole('button', {name: '重试', exact: true}).click()
  await expect(archive).toContainText('全局默认 2 条')
  await expect(page.getByTestId('organizer-error')).toBeVisible()
  options.routingFail = true
  await archive.getByTestId('organizer-open-routing').click()
  await expect(page).toHaveURL('/settings/routing')
  await expect(page.locator('[data-test="routing-load-error"]')).toBeVisible()
  await expect(page.getByTestId('routing-effective')).toHaveCount(0)
  await expect(page.getByTestId('routing-sample')).toHaveCount(0)
})

test('B07 变量标签写明点击插入与拖动，并带可读名称和变量代码', async ({page}) => {
  await mock(page)
  await page.goto('/settings/routing')
  await page.getByTestId('routing-new').click()

  const chip = page.getByTestId('routing-var-asset.title')
  await expect(chip).toBeVisible()
  await expect(chip).toHaveAttribute('aria-label', /插入变量：作品名称（asset\.title）/)
  await expect(chip).toContainText('作品名称')
  await expect(chip).toContainText('asset.title')
  await expect(page.getByText('点击插入 · 拖到模板 · 也可直接输入')).toBeVisible()
  await expect(chip).toHaveAttribute('draggable', 'true')

  // 清空后点击变量：插到光标处，之后仍可继续手写。
  const textarea = page.getByTestId('routing-template').locator('textarea:not([readonly])')
  await textarea.fill('')
  await chip.click()
  await expect(textarea).toHaveValue('{{asset.title}}')
  await page.screenshot({path: '/tmp/cms-b07-routing-dialog-1440.png', animations: 'disabled'})
})

test('G02 路径规则预览和保存均可在原草稿上恢复', async ({page}) => {
  await mock(page)
  const draft = '新目录/{{material.fileName}}'
  const savedTemplates: string[] = []
  let previewAttempts = 0
  await page.route('**/api/storage-routings/preview', route => {
    if (route.request().postDataJSON().pathTemplate === draft && ++previewAttempts === 1)
      return json(route, {message: '预览暂时不可用'}, 409)
    return route.fallback()
  })
  await page.route('**/api/storage-routings', route => {
    if (route.request().method() === 'GET') return route.fallback()
    const payload = route.request().postDataJSON()
    savedTemplates.push(payload.pathTemplate)
    return savedTemplates.length === 1
      ? json(route, {message: '暂时无法保存规则'}, 409)
      : json(route, {id: 'new-rule', ...payload})
  })
  await page.goto('/settings/routing')
  await page.getByTestId('routing-new').click()
  const editor = page.getByTestId('routing-dialog')
  const template = editor.getByTestId('routing-template').locator('textarea:not([readonly])')
  const save = editor.getByTestId('routing-save')
  await template.fill(draft)
  const failure = editor.getByTestId('routing-preview-error')
  await expect(failure).toContainText('预览暂时不可用')
  await expect(save).toBeDisabled()
  await failure.getByRole('button', {name: '重试', exact: true}).click()
  await expect(editor.getByTestId('routing-preview')).toBeVisible()
  await save.click()
  await expect(editor.getByRole('alert').filter({hasText: '暂时无法保存规则'})).toBeVisible()
  await expect(template).toHaveValue(draft)
  await save.click()
  await expect(editor).toHaveCount(0)
  expect(previewAttempts).toBe(2)
  expect(savedTemplates).toEqual([draft, draft])
})

test('G02 存储连接读失败仍显示资源库，重试只读存储连接', async ({page}) => {
  await mock(page)
  let libraryReads = 0
  let nodeReads = 0
  const nodeId = 'node-cloud'
  await page.route('**/api/libraries', route => {
    libraryReads++
    return json(route, [{
      id: 'library', name: '样本资源库', allowedMediaTypes: ['BOOK'],
      contentStorageNodeId: nodeId, contentRoot: '/123456789', contentDisplayPath: '/书籍',
    }])
  })
  await page.route('**/api/storage-nodes', route => ++nodeReads === 1
    ? json(route, {message: '暂时无法读取存储连接'}, 409)
    : json(route, [{id: nodeId, name: '115 云盘', providerType: 'CLOUD115'}]))
  await page.goto('/settings/resource-libraries')
  const card = page.getByTestId('rl-admin-card')
  const configure = card.getByTestId('rl-edit-btn')
  const failure = page.getByTestId('rl-storage-error')
  await expect(card).toContainText('样本资源库')
  await expect(card).toContainText('/书籍')
  await expect(card).not.toContainText('/123456789')
  await expect(configure).toBeDisabled()
  await expect(failure).toContainText('暂时无法读取存储连接')
  await failure.getByRole('button', {name: '重试', exact: true}).click()
  await expect(failure).toHaveCount(0)
  await expect(configure).toBeEnabled()
  await expect(card).toContainText('115 云盘 · /书籍')
  expect(libraryReads).toBe(1)
  expect(nodeReads).toBe(2)
})

test('G02 窄屏能滚到最后一条路径规则并编辑', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await mock(page, {rulesOverride: Array.from({length: 9}, (_, i) => ({
    ...rules[0], id: `rule-${i}`, pathTemplate: `目录${i}/{{material.fileName}}`,
  }))})
  await page.goto('/settings/routing')
  const rulesList = page.getByTestId('routing-card')
  await expect(rulesList).toHaveCount(9)
  const last = rulesList.last()
  await expect(last).not.toBeInViewport()
  await page.mouse.move(200, 620)
  await page.mouse.wheel(0, 2400)
  await expect(last).toBeInViewport()
  await expect(page.getByTestId('routing-new')).toBeInViewport()
  await last.getByRole('button', {name: '编辑', exact: true}).click()
  await expect(page.getByTestId('routing-template').locator('textarea:not([readonly])')).toHaveValue('目录8/{{material.fileName}}')
})

test('B07 窄屏下整理设置与路径规则不横向溢出，互链仍可点', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await mock(page)
  for (const [route, testId, shot] of [
    ['/settings/organizer', 'organizer-effective-rules', '/tmp/cms-b07-organizer-390.png'],
    ['/settings/routing', 'routing-effective', '/tmp/cms-b07-routing-390.png'],
  ] as const) {
    await page.goto(route)
    await expect(page.getByTestId(testId)).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1)).toBe(true)
    await page.screenshot({path: shot, animations: 'disabled'})
  }
  await page.getByTestId('routing-open-organizer').click()
  await expect(page).toHaveURL(/\/settings\/organizer/)
  await expect(page.getByTestId('organizer-effective-rules')).toBeVisible()
})
