/**
 * D01 书库批量操作（2026-12-01）
 *
 * 覆盖用户路径与本次修复：
 *  1) 批量转 EPUB 部分成功：成功项逐件列出并可直达对应作业 + 指定 runId；
 *  2) 已有运行但派发失败的条目：只给「查看运行」，不进入「仅重试失败项」；
 *  3) 批量标签部分成功与仅重试失败项。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const JOB_A = 'job-conv-a'
const RUN_A = 'run-conv-a'
const JOB_B = 'job-conv-b'
const RUN_B = 'run-conv-b'

interface Ctx {
  convertBodies: unknown[]
  retryBodies: unknown[]
  /** 转换响应：先返回 mixed，重试时返回全成功 */
  convertRound: number
}

function install(pg: Page, ctx: Ctx) {
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname, method = route.request().method()

    if (path === '/api/assets/batch-convert' && method === 'POST') {
      const body = route.request().postDataJSON() as { ids: string[] }
      ctx.convertBodies.push(body)
      ctx.convertRound += 1
      // 第一轮：A 成功、B 建了运行但没派发、C 完全失败（没有运行）
      if (ctx.convertRound === 1) {
        return json(route, {
          total: 3, succeededCount: 1, failedCount: 2, format: 'EPUB',
          succeeded: [{ assetId: 'a1', title: '荆棘之城', versionId: 'v1', jobId: JOB_A, runId: RUN_A, status: 'QUEUED' }],
          failed: [
            { assetId: 'a2', title: '流水过客', reason: '转换任务已创建但暂未派发，请到整理记录重试', jobId: JOB_B, runId: RUN_B, runCreated: true },
            { assetId: 'a3', title: '余生为期', reason: '该作品没有可转换的正文版本', jobId: null, runId: null, runCreated: false },
          ],
        })
      }
      return json(route, {
        total: body.ids.length, succeededCount: body.ids.length, failedCount: 0, format: 'EPUB',
        succeeded: body.ids.map((id, i) => ({ assetId: id, title: `作品${i}`, versionId: 'v', jobId: `job-${id}`, runId: `run-${id}`, status: 'QUEUED' })),
        failed: [],
      })
    }
    if (path === '/api/assets/batch-tags' && method === 'POST') {
      ctx.retryBodies.push(route.request().postDataJSON())
      return json(route, {
        total: 2, succeededCount: 1, failedCount: 1,
        succeeded: [{ assetId: 'a1', title: '荆棘之城', added: 1, removed: 0 }],
        failed: [{ assetId: 'a2', title: '流水过客', reason: '作品不存在或已被移除', jobId: null, runId: null }],
      })
    }
    // 书库列表走 /assets/query（配 /assets/facets）
    if (path === '/api/assets/query' || path === '/api/assets/search') {
      return json(route, { items: [
        { id: 'a1', title: '荆棘之城', mediaType: 'BOOK', coverUrl: null, readingStatus: 'none', createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' },
        { id: 'a2', title: '流水过客', mediaType: 'BOOK', coverUrl: null, readingStatus: 'none', createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' },
        { id: 'a3', title: '余生为期', mediaType: 'BOOK', coverUrl: null, readingStatus: 'none', createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' },
      ], total: 3, page: 1, size: 24 })
    }
    if (path === '/api/assets/facets') {
      return json(route, { categories: [], tags: [], authors: [], formats: [], completion: [], reading: [] })
    }
    if (path === '/api/tags') return json(route, [{ id: 't1', name: '悬疑' }])
    if (path === '/api/libraries') return json(route, [])
    // 跳转后的运行页
    if (/\/api\/pipeline\/jobs\/[^/]+$/.test(path)) {
      return json(route, { id: path.split('/').pop(), name: '转换批次', status: 'QUEUED', errorMessage: null,
        inputStorageNodeId: null, inputPathText: '/library', sourceFileAction: 'NONE',
        triggerMode: 'MANUAL', createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' })
    }
    if (/\/api\/pipeline\/jobs\/[^/]+\/runs$/.test(path)) {
      const jobId = path.split('/')[4]
      const runId = jobId === JOB_A ? RUN_A : jobId === JOB_B ? RUN_B : 'run-x'
      return json(route, { items: [{ id: runId, jobId, status: 'QUEUED', triggerType: 'MANUAL', taskCount: 1,
        plannedTotal: 1, taskCounts: {}, startedAt: null, finishedAt: null,
        createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' }], total: 1, page: 1, size: 20 })
    }
    if (/\/api\/pipeline\/runs\/[^/]+$/.test(path)) {
      const runId = path.split('/').pop()
      return json(route, { id: runId, jobId: runId === RUN_A ? JOB_A : JOB_B, status: 'QUEUED', triggerType: 'MANUAL',
        taskCount: 1, plannedTotal: 1, taskCounts: {}, startedAt: null, finishedAt: null,
        createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' })
    }
    if (/\/api\/pipeline\/runs\/[^/]+\/tasks$/.test(path)) {
      return json(route, { items: [], total: 0, page: 1, size: 50, nodeLabels: {} })
    }
    return json(route, {})
  })
}

/**
 * 走真实入口：书库 → 勾选书卡（进入选择模式）→ 批量操作菜单。
 * 批量入口只在有选中项时出现。
 */
async function selectBooksAndOpenBatchMenu(page: Page) {
  await page.goto('/?type=BOOK')
  await expect(page.getByTestId('lib-card').first()).toBeVisible({ timeout: 25000 })
  const cards = page.getByTestId('lib-card')
  const total = await cards.count()
  for (let i = 0; i < Math.min(total, 3); i++) {
    await cards.nth(i).hover()
    await cards.nth(i).locator('.lib-card-check').click()
  }
  await expect(page.getByTestId('library-selection-count')).toContainText('已选')
  const batch = page.getByTestId('library-batch-button')
  await expect(batch).toBeVisible({ timeout: 15000 })
  await batch.click()
  return page.locator('.v-overlay__content .lib-action-menu').last()
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', s => s.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('批量转 EPUB 部分成功：成功项直达该作业与指定 runId', async ({ page }) => {
  const ctx: Ctx = { convertBodies: [], retryBodies: [], convertRound: 0 }
  install(page, ctx)
  const menu = await selectBooksAndOpenBatchMenu(page)
  await menu.getByTestId('library-batch-convert').click()

  const dialog = page.getByTestId('batch-convert-dialog')
  await expect(dialog).toBeVisible({ timeout: 15000 })
  // 范围只说一次：不要出现「作用范围：范围：当前页…」
  const scope = await dialog.getByTestId('batch-convert-scope').innerText()
  expect(scope).not.toContain('作用范围')
  expect((scope.match(/范围/g) ?? []).length, '范围字样只应出现一次').toBe(1)
  await dialog.getByTestId('batch-convert-submit').click()

  // 逐件结果都保留
  await expect(dialog.getByTestId('batch-convert-result')).toBeVisible({ timeout: 15000 })
  await expect(dialog.getByTestId('batch-convert-result')).toContainText('荆棘之城')
  await expect(dialog.getByTestId('batch-convert-created')).toContainText('流水过客')
  await expect(dialog.getByTestId('batch-convert-failed')).toContainText('余生为期')

  // 成功项「查看运行」落到正确作业与 runId
  await dialog.locator('.v-list-item').filter({ hasText: '荆棘之城' }).getByRole('button', { name: '查看运行' }).click()
  await expect(page).toHaveURL(new RegExp(`/workshop/pipeline/jobs/${JOB_A}`), { timeout: 15000 })
  await expect(page).toHaveURL(new RegExp(`runId=${RUN_A}`))
})

test('已有运行但未派发：只给查看运行，且不进入仅重试失败项', async ({ page }) => {
  const ctx: Ctx = { convertBodies: [], retryBodies: [], convertRound: 0 }
  install(page, ctx)
  const menu = await selectBooksAndOpenBatchMenu(page)
  await menu.getByTestId('library-batch-convert').click()
  const dialog = page.getByTestId('batch-convert-dialog')
  await expect(dialog).toBeVisible({ timeout: 15000 })
  await dialog.getByTestId('batch-convert-submit').click()
  await expect(dialog.getByTestId('batch-convert-result')).toBeVisible({ timeout: 15000 })

  // 已建运行的那一条单独成组，说明"无需再次转换"
  const created = dialog.getByTestId('batch-convert-created')
  await expect(created).toContainText('已创建运行但未开始执行')
  await expect(created).toContainText('流水过客')
  await expect(created).toContainText('无需再次转换')

  // 仅重试失败项只含真正没开始的 1 条（余生为期），不含已建运行的那条
  const retry = dialog.getByTestId('batch-convert-retry-failed')
  await expect(retry).toContainText('仅重试失败项（1）')
  await retry.click()
  await expect.poll(() => ctx.convertBodies.length, { timeout: 15000 }).toBe(2)
  const retried = ctx.convertBodies[1] as { ids: string[] }
  expect(retried.ids, '只重试没有运行的那一条').toEqual(['a3'])
  expect(retried.ids.includes('a2'), '已建运行的条目不得再次提交').toBe(false)
  await expect(dialog.getByTestId('batch-convert-result')).toContainText('已受理 2 / 3')
  await expect(created).toContainText('流水过客')
  await expect(dialog.getByTestId('batch-convert-result')).toContainText('荆棘之城')
  await expect(retry).toHaveCount(0)
})

test('已建运行条目直达它自己的 runId', async ({ page }) => {
  const ctx: Ctx = { convertBodies: [], retryBodies: [], convertRound: 0 }
  install(page, ctx)
  const menu = await selectBooksAndOpenBatchMenu(page)
  await menu.getByTestId('library-batch-convert').click()
  const dialog = page.getByTestId('batch-convert-dialog')
  await dialog.getByTestId('batch-convert-submit').click()
  await expect(dialog.getByTestId('batch-convert-created')).toBeVisible({ timeout: 15000 })

  await dialog.getByTestId('batch-convert-view-created').click()
  await expect(page).toHaveURL(new RegExp(`/workshop/pipeline/jobs/${JOB_B}`), { timeout: 15000 })
  await expect(page).toHaveURL(new RegExp(`runId=${RUN_B}`))
})

test('批量标签部分成功：逐件结果与仅重试失败项', async ({ page }) => {
  const ctx: Ctx = { convertBodies: [], retryBodies: [], convertRound: 0 }
  install(page, ctx)
  const menu = await selectBooksAndOpenBatchMenu(page)
  await menu.getByTestId('library-batch-tag').click()
  const dialog = page.getByTestId('batch-tag-dialog')
  await expect(dialog).toBeVisible({ timeout: 15000 })
  // 添加标签必须先选/输入一个标签，否则确认按钮保持禁用
  const tagInput = dialog.getByTestId('batch-tag-add-input').locator('input').first()
  await tagInput.click()
  await tagInput.fill('悬疑')
  await tagInput.press('Enter')
  // 输入框的下拉建议会盖在确认按钮上，先收起再点（等同用户点空白处/按 Esc 收起）
  await page.keyboard.press('Escape')
  await expect(page.locator('.v-overlay--active .v-list[role="listbox"]')).toHaveCount(0, { timeout: 10000 })
  const submit = dialog.getByTestId('batch-tag-submit')
  await expect(submit).toBeEnabled({ timeout: 15000 })
  await submit.click()

  await expect(dialog.getByTestId('batch-tag-result')).toBeVisible({ timeout: 15000 })
  await expect(dialog.getByTestId('batch-tag-result')).toContainText('荆棘之城')
  await expect(dialog.getByTestId('batch-tag-result')).toContainText('流水过客')
  await expect(dialog.getByTestId('batch-tag-retry-failed')).toContainText('1')
})

test('390px：批量转 EPUB 弹窗可读、不横向溢出', async ({ page }) => {
  const ctx: Ctx = { convertBodies: [], retryBodies: [], convertRound: 0 }
  install(page, ctx)
  await page.setViewportSize({ width: 390, height: 844 })
  const menu = await selectBooksAndOpenBatchMenu(page)
  await menu.getByTestId('library-batch-convert').click()
  const dialog = page.getByTestId('batch-convert-dialog')
  await expect(dialog).toBeVisible({ timeout: 15000 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  await dialog.getByTestId('batch-convert-submit').click()
  await expect(dialog.getByTestId('batch-convert-result')).toBeVisible({ timeout: 15000 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  await page.screenshot({ path: '/tmp/d01-batch-390.png' })
})
