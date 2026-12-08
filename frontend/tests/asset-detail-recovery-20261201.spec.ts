/**
 * 作品详情两处就地恢复（2026-12-01）
 *
 * 问题 2：从资料库移除被拒绝（共享引用等）时，原因要显示在当前对话框里，
 *        并给出可执行的下一步；对话框不关，用户不用重开一次才知道原因。
 * 问题 3：混合搜索采用资料成功后，若作品详情重读失败，
 *        保留「已保存」结论并给「重新读取详情」；点它只重读资料，
 *        不得重新搜索、不得再次采用。
 *
 * 作品详情用真实接口读取（本地 18106），只把「移除被拒」和「详情重读失败」
 * 这两次受控响应替换成夹具，其余走真实数据。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const ASSET_ID = '8f5f45e9-e3f5-40ce-ae96-50cbb96ff7c2'
const SHARED_REASON = '作品文件仍被其他收藏组引用，请先解除关联后再删除'

interface Ctx {
  /** 详情读取是否失败（用于问题 3 的重读失败） */
  failDetail: boolean
  /** 是否拦截移除请求并返回共享引用拒绝 */
  rejectRemove: boolean
  calls: string[]
}

function install(pg: Page, ctx: Ctx) {
  pg.route(/\/api\//, async (route: Route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname, method = route.request().method()
    ctx.calls.push(`${method} ${path}`)

    if (ctx.rejectRemove && method === 'DELETE' && path === `/api/assets/${ASSET_ID}`) {
      return route.fulfill({
        status: 409,
        contentType: 'application/json',
        body: JSON.stringify({ error: 'Conflict', message: SHARED_REASON }),
      })
    }
    if (ctx.failDetail && method === 'GET' && path === `/api/assets/${ASSET_ID}/detail`) {
      return route.fulfill({
        status: 503,
        contentType: 'application/json',
        body: JSON.stringify({ error: 'Service Unavailable', message: '详情服务暂时不可用' }),
      })
    }
    return route.continue()
  })
}

async function openRemoveDialog(page: Page) {
  await page.getByRole('button', { name: '更多操作' }).first().click()
  await page.getByRole('menuitem', { name: '从资料库移除' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible({ timeout: 10000 })
  return dialog
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', s => s.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('移除被拒：原因显示在当前对话框并说明下一步，对话框不关闭', async ({ page }) => {
  const ctx: Ctx = { failDetail: false, rejectRemove: true, calls: [] }
  install(page, ctx)
  await page.goto(`/asset/${ASSET_ID}`)
  await expect(page.getByRole('button', { name: '更多操作' }).first()).toBeVisible({ timeout: 25000 })

  const dialog = await openRemoveDialog(page)
  await dialog.getByRole('button', { name: '移除', exact: true }).click()

  const reason = dialog.getByTestId('asset-delete-error')
  await expect(reason).toBeVisible({ timeout: 10000 })
  // 后端原话照抄，不翻译、不改写成「删除失败」
  await expect(reason).toContainText(SHARED_REASON)
  // 下一步提示与共享引用有关，且说明文件与记录保留
  await expect(reason).toContainText('收藏组')
  await expect(reason).toContainText('保留')
  // 对话框仍在，用户读完可自行取消
  await expect(dialog).toBeVisible()
  await expect(page).toHaveURL(new RegExp(ASSET_ID), { timeout: 5000 })
  await page.screenshot({ path: '/tmp/cms-remove-reason-1440.png', fullPage: false })
})

test('移除失败原因不残留：取消后重新打开是干净的', async ({ page }) => {
  const ctx: Ctx = { failDetail: false, rejectRemove: true, calls: [] }
  install(page, ctx)
  await page.goto(`/asset/${ASSET_ID}`)
  await expect(page.getByRole('button', { name: '更多操作' }).first()).toBeVisible({ timeout: 25000 })

  const dialog = await openRemoveDialog(page)
  await dialog.getByRole('button', { name: '移除', exact: true }).click()
  await expect(dialog.getByTestId('asset-delete-error')).toBeVisible({ timeout: 10000 })

  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(page.getByRole('dialog')).toHaveCount(0, { timeout: 10000 })

  const again = await openRemoveDialog(page)
  await expect(again.getByTestId('asset-delete-error')).toHaveCount(0)
})

test('删除正式归档：看到明确范围后确认，失败只重试剩余清理', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const tokens: string[] = []
  await page.route(`**/api/assets/${ASSET_ID}/archive-deletion`, async route => {
    if (route.request().method() === 'GET') return route.fulfill({ json: {
      token: 'confirmed-preview', preserved: ['原件.txt：仍有其他引用'], entries: [
        { storageName: '正式库', path: '/正式目录/作品/归档.txt', kind: 'ARCHIVE' },
        { storageName: '正式库', path: '/正式目录/作品/归档.txt.json', kind: 'COMPANION' },
      ],
    } })
    tokens.push(route.request().postDataJSON().token)
    return route.fulfill({ json: {
      deletedFiles: tokens.length === 1 ? 1 : 2, pendingFiles: tokens.length === 1 ? 1 : 0,
      retainedFiles: 0, pendingDirectories: 0, retainedDirectories: 0,
      problems: tokens.length === 1 ? ['存储暂不可用'] : [],
    } })
  })
  await page.goto(`/asset/${ASSET_ID}`)
  await page.getByRole('button', { name: '更多操作' }).first().click()
  await page.getByRole('menuitem', { name: '删除正式归档文件' }).click()
  const dialog = page.getByTestId('asset-archive-delete-dialog')
  await expect(dialog).toContainText('/正式目录/作品/归档.txt.json')
  await expect(dialog).toContainText('原件.txt：仍有其他引用')
  expect(tokens).toEqual([])
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  await dialog.getByTestId('asset-archive-delete-confirm').click()
  await expect(dialog.getByTestId('asset-archive-delete-result')).toContainText('存储暂不可用')
  await dialog.getByRole('button', { name: '重试剩余清理' }).click()
  await expect(dialog.getByTestId('asset-archive-delete-result')).toContainText('已删除 2 个')
  expect(tokens).toEqual(['confirmed-preview', 'confirmed-preview'])
})

test('删除正式归档：确认已过期时重新核对需再次确认', async ({ page }) => {
  let previews = 0
  let confirms = 0
  await page.route(`**/api/assets/${ASSET_ID}/archive-deletion`, async route => {
    if (route.request().method() === 'GET') {
      previews++
      return route.fulfill({ json: {
        token: `preview-${previews}`, preserved: [],
        entries: [{ storageName: '正式库', path: `/归档/${previews}.txt`, kind: 'ARCHIVE' }],
      } })
    }
    confirms++
    return route.fulfill({ status: 409, json: { message: '归档位置或文件范围已变化，请重新核对' } })
  })
  await page.goto(`/asset/${ASSET_ID}`)
  await page.getByRole('button', { name: '更多操作' }).first().click()
  await page.getByRole('menuitem', { name: '删除正式归档文件' }).click()
  const dialog = page.getByTestId('asset-archive-delete-dialog')
  await expect(dialog).toContainText('/归档/1.txt')
  await dialog.getByTestId('asset-archive-delete-confirm').click()
  await expect(dialog.getByRole('alert')).toContainText('文件范围已变化')
  await dialog.getByRole('button', { name: '重新核对' }).click()
  await expect(dialog).toContainText('/归档/2.txt')
  expect(confirms).toBe(1)
})

test('采用资料成功但详情重读失败：保留已保存，重新读取只重读详情', async ({ page }) => {
  const ctx: Ctx = { failDetail: false, rejectRemove: false, calls: [] }
  install(page, ctx)

  // 搜索源目录、混合搜索与采用都用受控响应；只有作品详情走真实数据。
  await page.route(/\/api\/scrape\//, async (route: Route) => {
    const path = new URL(route.request().url()).pathname
    const json = (body: unknown) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) })
    if (path.endsWith('/sources')) {
      return json([{ source: 'douban', label: '豆瓣图书', enabled: true, enabledByDefault: true }])
    }
    if (path.includes('/hybrid')) {
      // 候选必须与当前值确有差异，否则「采用所选字段」一直不可用
      return json({
        results: [{
          title: '轻舔丝绒', author: '萨拉·沃特斯', source: 'douban', coverUrl: null,
          assetDraft: { title: '轻舔丝绒（新）', authors: '萨拉·沃特斯', summary: '新的简介' },
        }],
        sourceOutcomes: [{ source: 'douban', label: '豆瓣图书', status: 'OK', count: 1 }],
      })
    }
    if (path.includes('/apply')) {
      // 采用成功后，页面紧接着的那次详情重读失败
      ctx.failDetail = true
      return json({ assetId: ASSET_ID, versionId: 'v-1' })
    }
    // 打开面板时会读取版本列表以决定是否走「对照后采用」
    if (path.includes('/content-versions')) {
      ctx.calls.push('GET versions')
      return json({ items: [] })
    }
    return json({})
  })

  // 采用请求本身用受控成功响应：本用例只验证「采用成功后详情重读失败」时页面怎么处理，
  // 真实写入路径另有后端用例覆盖。
  await page.route(/\/metadata-adoption$/, async (route: Route) => {
    ctx.failDetail = true
    return route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ assetId: ASSET_ID, versionId: 'v-1' }),
    })
  })

  await page.goto(`/asset/${ASSET_ID}`)
  await expect(page.getByRole('button', { name: '更多操作' }).first()).toBeVisible({ timeout: 25000 })

  // 走真实入口：混合搜索 → 采用第一条结果
  await page.getByRole('button', { name: '混合搜索' }).first().click()
  const panel = page.getByRole('dialog')
  await expect(panel).toBeVisible({ timeout: 10000 })
  await expect(panel.getByTestId('hybrid-search-submit')).toBeVisible({ timeout: 10000 })
  await panel.getByTestId('hybrid-search-submit').click()
  await expect(panel.locator('.search-result-card').first()).toBeVisible({ timeout: 15000 })
  await panel.locator('.search-result-card').first().click()

  // 有可编辑版本时点击结果先进入对照：勾选差异项后「采用所选字段」才可用
  const compare = page.getByTestId('metadata-compare-dialog')
  if (await compare.count()) {
    await expect(compare).toBeVisible({ timeout: 15000 })
    // v-checkbox-btn 的输入框被样式层覆盖，勾选时直接作用于控件本身
    const boxes = compare.getByRole('checkbox')
    await expect(boxes.first()).toBeVisible({ timeout: 15000 })
    await boxes.first().check({ force: true })
    const adoptBtn = compare.getByTestId('metadata-compare-adopt')
    await expect(adoptBtn).toBeEnabled({ timeout: 10000 })
    await adoptBtn.click()
  }

  // 已保存结论保留，并给恢复入口
  const saved = page.getByTestId('adopt-saved-notice')
  await expect(saved).toBeVisible({ timeout: 15000 })
  await expect(saved).toContainText('新资料已保存')
  await expect(page.getByTestId('adopt-reload-error')).toBeVisible()

  const scrapeBefore = ctx.calls.filter(c => c.includes('/scrape/')).length
  const applyBefore = ctx.calls.filter(c => c.includes('/apply') || c.includes('/adopt')).length

  // 恢复：只重读详情
  ctx.failDetail = false
  await page.getByTestId('adopt-reload-detail').click()
  await expect(page.getByTestId('adopt-saved-notice')).toHaveCount(0, { timeout: 15000 })
  await expect(page.getByRole('button', { name: '更多操作' }).first()).toBeVisible()

  expect(ctx.calls.filter(c => c.includes('/scrape/')).length, '重读详情不得重新搜索').toBe(scrapeBefore)
  expect(ctx.calls.filter(c => c.includes('/apply') || c.includes('/adopt')).length, '重读详情不得再次采用').toBe(applyBefore)
  await page.screenshot({ path: '/tmp/cms-adopt-saved-1440.png', fullPage: false })
})
