/**
 * B10 设置保存与恢复反馈（全模拟 API，独立端口 5236）。
 * 覆盖：保存成功但列表刷新失败、整理设置的加载中/读取失败/配置待完善。
 */
import {test, expect, type Page} from '@playwright/test'

const json = (route: any, body: unknown, status = 200) => route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})

async function basics(page: Page) {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  await page.routeWebSocket('**/ws', socket => socket.close())
}

test('B10 AI 设置保存成功但列表刷新失败：保留成功反馈，只提供重新读取入口', async ({page}) => {
  await basics(page)
  let failList = false
  let saveAttempts = 0
  let services: any[] = [{id: 's1', revision: 1, name: '旧服务', protocol: 'openai', baseUrl: 'https://old.example/v1', keyConfigured: true, models: [{modelKey: 'm1', name: 'm1', contextWindow: null, maxOutputTokens: null, capabilities: [], reasoningEffort: 'auto', timeoutSeconds: 120}], selectedModelKey: 'm1', modelCatalog: null}]
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    const method = route.request().method()
    if (path === '/api/ai' && method === 'GET') {
      if (failList) return json(route, {message: 'unavailable'}, 503)
      return json(route, {services, bindings: {}})
    }
    if (path === '/api/ai/services' && method === 'POST') {
      if (++saveAttempts === 1) return json(route, {message: '服务名称已存在'}, 409)
      const body = JSON.parse(route.request().postData() ?? '{}')
      services = [...services, {id: 's2', revision: 1, name: body.name, protocol: 'openai', baseUrl: body.baseUrl, keyConfigured: false, models: [], selectedModelKey: null, modelCatalog: null}]
      failList = true
      return json(route, {id: 's2', revision: 1, name: body.name})
    }
    if (path === '/api/ai/probe') return json(route, {connected: true, models: ['m1'], modelDetails: {}, verificationToken: 'tok', answer: null})
    return json(route, [])
  })

  await page.goto('/settings/llm')
  await page.getByRole('button', {name: '添加服务'}).click()
  await page.getByLabel('服务名称').fill('新服务')
  await page.getByLabel('接口地址').fill('https://api.example.com/v1')
  await page.getByLabel('刷新模型列表').click()
  const editor = page.getByRole('dialog')
  const save = editor.getByRole('button', {name: '保存', exact: true})
  await save.click()
  await expect(editor.getByTestId('ai-save-error')).toContainText('服务名称已存在')
  await expect(editor.getByLabel('服务名称')).toHaveValue('新服务')
  await expect(editor.getByLabel('接口地址')).toHaveValue('https://api.example.com/v1')
  await save.click()

  // 保存本身成功：成功提示必须保留，不能被一次列表读取失败覆盖。
  await expect(page.getByText('已保存', {exact: true})).toBeVisible()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  const alert = page.getByTestId('ai-list-refresh-failed')
  await expect(alert).toContainText('服务列表刷新失败')
  await expect(alert).toContainText('无需重新编辑')

  // 只刷新列表：失败一次后成功即收敛，列表出现新服务。
  failList = false
  await alert.getByRole('button', {name: '重新读取列表'}).click()
  await expect(alert).toHaveCount(0)
  await expect(page.getByText('新服务')).toBeVisible()
  await expect(page.getByText('旧服务')).toBeVisible()
  expect(saveAttempts).toBe(2)
})

test('G02 模型占用读取失败可重查，删除冲突会显示新的占用', async ({page}) => {
  await basics(page)
  let usageReads = 0
  let attempts = 0
  let deleted = false
  let failList = false
  await page.route('**/api/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path === '/api/ai') {
      if (failList) return json(route, {}, 503)
      return json(route, {services: deleted ? [] : [{
        id: 's1', revision: 1, name: '样本服务', protocol: 'openai',
        baseUrl: 'https://api.example.invalid/v1', keyConfigured: true, models: [],
      }]})
    }
    if (path === '/api/ai/services/s1/usages') {
      usageReads++
      if (usageReads === 1) return json(route, {}, 503)
      if (usageReads === 3) return json(route, [{
        id: 'm1', modelKey: 'm1', name: '样本模型',
        usages: [{kind: 'plugin', pluginId: 'ocr', pluginName: '文本识别', nodeType: null}],
      }])
      return json(route, [])
    }
    if (path === '/api/ai/services/s1' && request.method() === 'DELETE') {
      if (++attempts === 1) return json(route, {message: '模型刚被插件使用'}, 409)
      deleted = true
      failList = true
      return route.fulfill({status: 204})
    }
    return json(route, [])
  })
  await page.goto('/settings/llm')
  await page.getByRole('button', {name: '删除服务 样本服务'}).click()
  const dialog = page.getByRole('dialog')
  const remove = dialog.getByRole('button', {name: '删除', exact: true})
  const recheck = dialog.getByRole('button', {name: '重新检查'})
  await expect(dialog.getByTestId('ai-usage-check-error')).toContainText('无法确认模型占用')
  await expect(remove).toBeDisabled()
  expect(attempts).toBe(0)
  await recheck.click()
  await remove.click()
  await expect(dialog.getByTestId('ai-usage-model')).toContainText('文本识别')
  await expect(dialog.getByRole('alert')).toContainText('模型刚被插件使用')
  await expect(remove).toBeDisabled()
  await recheck.click()
  await remove.click()
  await expect(dialog).toHaveCount(0)
  const refresh = page.getByTestId('ai-list-refresh-failed')
  await expect(refresh).toContainText('服务已删除')
  failList = false
  await refresh.getByRole('button', {name: '重新读取列表'}).click()
  await expect(refresh).toHaveCount(0)
  await expect(page.getByRole('button', {name: '添加服务'})).toHaveCount(1)
  expect(attempts).toBe(2)
  expect(usageReads).toBe(4)
})

test('G02 插件重载成功但列表读取失败时，只重新读取列表', async ({page}) => {
  await basics(page)
  let reads = 0
  let reloads = 0
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/plugins/reload') {
      reloads++
      return json(route, {})
    }
    if (path === '/api/plugins') {
      reads++
      if (reads === 2) return json(route, {message: '暂时无法读取插件列表'}, 409)
      return json(route, [{
        pluginId: 'sample', name: '样本插件', description: '', state: 'STARTED',
        version: reads === 1 ? '1.0' : '2.0', capabilities: [],
      }])
    }
    return json(route, [])
  })
  await page.goto('/settings/plugins')
  await expect(page.getByText('v1.0', {exact: true})).toBeVisible()
  const reload = page.getByRole('button', {name: /扫描并重新加载|扫描并重载/})
  await reload.click()
  const failure = page.getByTestId('plugin-list-error')
  await expect(failure).toContainText('插件已重新加载')
  await expect(failure).toContainText('暂时无法读取插件列表')
  await expect(reload).toBeDisabled()
  await expect(page.getByText('v1.0', {exact: true})).toBeVisible()
  await failure.getByRole('button', {name: '重新读取列表'}).click()
  await expect(failure).toHaveCount(0)
  await expect(page.getByText('v2.0', {exact: true})).toBeVisible()
  await expect(reload).toBeEnabled()
  expect(reads).toBe(3)
  expect(reloads).toBe(1)
})

test('B10 整理设置区分加载中、读取失败与配置待完善', async ({page}) => {
  await basics(page)
  let capabilitiesReads = 0
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/products/novel-organizer/capabilities') {
      capabilitiesReads++
      if (capabilitiesReads === 1) {
        // 首次读取失败前留出加载窗口，便于核对“加载中”与“读失败”是两种状态。
        await new Promise(resolve => setTimeout(resolve, 1200))
        return json(route, {message: 'unavailable'}, 503)
      }
      return json(route, [
        {id: 'metadata.jjwxc', name: '晋江文学城', pluginId: 'jjwxc-scraper', nodeType: 'JjwxcScraperNode', group: 'metadata', enabledByDefault: true, installed: true, configured: true, state: 'READY_UNCHECKED'},
        {id: 'extension.text-cover.generate', name: '文字封面', pluginId: 'text-cover', nodeType: 'TextCoverNode', group: 'enrichment', enabledByDefault: false, installed: true, configured: false, state: 'NOT_CONFIGURED', reason: '未选择封面模板'},
      ])
    }
    if (path.endsWith('/default-policy')) {
      return json(route, {retries: 3, exhausted: 'continue', capabilities: {'metadata.jjwxc': true, 'extension.text-cover.generate': true}, sourcePriorities: {}, extensionOrder: ['extension.text-cover.generate'], internetSupplement: {enabled: false, requiredFields: []}})
    }
    if (path === '/api/internet-metadata/settings') return json(route, {configuration: {providers: []}, providers: []})
    if (path === '/api/ai') return json(route, {services: [], bindings: {}})
    return json(route, [])
  })

  await page.goto('/settings/organizer')
  await expect(page.getByTestId('organizer-loading')).toContainText('正在读取整理设置')

  const error = page.getByTestId('organizer-error')
  await expect(error).toContainText('读取失败')
  await expect(error.getByRole('button', {name: '重新读取设置'})).toBeVisible()

  await error.getByRole('button', {name: '重新读取设置'}).click()
  await expect(page.getByTestId('organizer-error')).toHaveCount(0)
  // 配置待完善：已勾选能力尚未配置，页面顶部直接说明为什么还不能保存。
  const incomplete = page.getByTestId('organizer-incomplete')
  await expect(incomplete).toContainText('还不能保存')
  await expect(incomplete).toContainText('请先配置已勾选的能力')
})
