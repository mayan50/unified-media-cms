/**
 * 重新处理弹窗：纠正归档交互（2026-12-01）
 *
 * 覆盖：
 *  1) 普通重新处理：默认行为不变，不提交 replacePreviousResult / identity，跳转沿用原入口；
 *  2) 纠正提交范围：书名必填、作者可选，提交 replacePreviousResult + identity + output，且与复用互斥；
 *  3) 不可用原因：批次入口与后端给出的 replaceReason 原样显示，入口保持关闭；
 *  4) 提交错误就地保留原因和输入。
 *
 * 全部用受控响应；对话框挂在任务列表页的既有入口上（与真实使用路径一致）。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const TASK_ID = '83304db7-483d-4933-a02a-b46c21053953'
const LIB_ID = 'lib-1'
const NODE_ID = 'node-1'

interface Ctx {
  replaceAvailable: boolean
  replaceReason: string
  reuseAvailable: boolean
  /** 下一次 POST /reprocessing 的响应 */
  submit: { status: number; body: unknown }
  /** 已发出的重新处理请求体 */
  bodies: Record<string, unknown>[]
  /** 可选：注入 archiveStages.archiveCorrection，用于任务详情结果区断言 */
  correction?: { status: string; error: string | null }
  /** 可选：模拟没有任何可写库 */
  noWritableLibrary?: boolean
  /** 可选：注入页级提醒，用于「需要处理的问题／处理过程」去重断言 */
  readWarnings?: string[]
}

function baseTask(ctx: Ctx) {
  return {
    id: TASK_ID, jobId: 'job-1', runId: 'run-1',
    filePath: '/library/轻舔丝绒.pdf', displayFileName: '轻舔丝绒.pdf',
    assetId: null, status: 'WARN', scrapeStatus: null, lastCompletedNode: null, errorMessage: null,
    createdAt: '2026-11-30T13:00:00Z', updatedAt: '2026-11-30T13:10:00Z',
    organizationOutcome: {
      version: 1, current: 'PUBLICATION', startedAt: '2026-11-30T13:00:00Z',
      finishedAt: '2026-11-30T13:20:00Z',
      information: { format: 'PDF', bytes: 1, chapters: 10, fields: ['title'], finishedAt: '2026-11-30T13:10:00Z',
        ...(ctx.readWarnings ? { readWarnings: ctx.readWarnings } : {}) },
      metadata: { selected: false, sources: [], supplements: [], finishedAt: '2026-11-30T13:12:00Z' },
      content: { versionId: 'v', chapters: 10 },
      publication: { saved: ['ORIGINAL_SOURCE'], failed: 0, files: [{ role: 'ORIGINAL_SOURCE', path: '/3541069542321030618/3565185804659590913/3573787400716944537/3573787829660026391' }] },
      archiveStages: {
        // targetNodeId 是目录名解析的入口：没有它就不会去查面包屑（真实后端总会写）
        originalTransfer: { status: 'COMPLETED', targetNodeId: NODE_ID, targetPath: '/3541069542321030618/3565185804659590913/3573787400716944537/3573787829660026391', updatedAt: '2026-11-30T13:18:00Z' },
        ...(ctx.correction
          ? { archiveCorrection: { status: ctx.correction.status, error: ctx.correction.error, updatedAt: '2026-11-30T13:20:00Z' } }
          : {}),
      },
    },
  }
}

function install(pg: Page, ctx: Ctx) {
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname, method = route.request().method()

    if (path === `/api/reprocessing/task/${TASK_ID}/options`) {
      return json(route, {
        reuseAvailable: ctx.reuseAvailable,
        reuseReason: ctx.reuseAvailable ? '' : '原成果没有可复用的已保存资料',
        replaceAvailable: ctx.replaceAvailable,
        replaceReason: ctx.replaceReason,
      })
    }
    if (path.startsWith('/api/reprocessing/') && method === 'POST') {
      ctx.bodies.push(route.request().postDataJSON() ?? {})
      return json(route, ctx.submit.body, ctx.submit.status)
    }
    if (path === '/api/resource-libraries') return json(route, [])
    if (path === '/api/libraries') {
      if (ctx.noWritableLibrary) {
        // 有库但没有可写内容目录：对话框应识别为「无可写目标库」
        return json(route, [{ id: LIB_ID, name: '只读库', displayOrder: 1, contentStorageNodeId: null, contentRoot: null }])
      }
      return json(route, [{ id: LIB_ID, name: '主库', displayOrder: 1, contentStorageNodeId: NODE_ID, contentRoot: '/library' }])
    }
    if (path === '/api/storage-nodes') return json(route, [{ id: NODE_ID, name: '本地', isReadonly: false, isMaintaining: false }])
    if (/^\/api\/storage-nodes\/[^/]+\/browse$/.test(path)) {
      return json(route, { entries: [], breadcrumbs: [], notice: null })
    }
    if (path === `/api/pipeline/tasks/${TASK_ID}/detail`) {
      return json(route, { task: baseTask(ctx), asset: null, bookDetail: null, creators: [], tags: [], categories: [], externalIds: [], nodeLogs: [] })
    }
    if (path === `/api/pipeline/tasks/${TASK_ID}/neighbors`) {
      return json(route, { previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0 })
    }
    if (path === `/api/pipeline/tasks/${TASK_ID}/node-attempts`) {
      return json(route, { items: [], total: 0, page: 1, size: 100 })
    }
    if (path === `/api/pipeline/tasks/${TASK_ID}/asset-decisions`) return json(route, [])
    // 503 后跳转到的「这次创建出来的运行」
    if (path === '/api/pipeline/jobs/job-created' || path === '/api/pipeline/jobs/job-created/runs') {
      const run = { id: 'run-created', jobId: 'job-created', status: 'FAILED',
        errorMessage: '重新处理未能派发', triggerType: 'MANUAL', taskCount: 1, plannedTotal: 1,
        taskCounts: {}, startedAt: null, finishedAt: null,
        createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' }
      return json(route, path.endsWith('/runs')
        ? { items: [run], total: 1, page: 1, size: 20 }
        : { id: 'job-created', name: '小说整理 · 重新处理', status: 'FAILED', errorMessage: null,
            inputStorageNodeId: null, inputPathText: '/library', sourceFileAction: 'COPY',
            triggerMode: 'MANUAL', createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' })
    }
    if (path === '/api/pipeline/runs/run-created') {
      return json(route, { id: 'run-created', jobId: 'job-created', status: 'FAILED',
        errorMessage: '重新处理未能派发', triggerType: 'MANUAL', taskCount: 1, plannedTotal: 1,
        taskCounts: {}, startedAt: null, finishedAt: null,
        createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' })
    }
    if (path === '/api/pipeline/runs/run-created/tasks') {
      return json(route, { items: [], total: 0, page: 1, size: 50, nodeLabels: {} })
    }
    if (path === '/api/pipeline/jobs/job-1') {
      return json(route, { id: 'job-1', name: '小说整理', status: 'COMPLETED', errorMessage: null,
        inputStorageNodeId: null, inputPathText: '/library', sourceFileAction: 'COPY',
        triggerMode: 'MANUAL', createdAt: '2026-11-30T13:00:00Z', updatedAt: '2026-11-30T13:10:00Z' })
    }
    if (path.includes('/pipeline/tasks') && method === 'GET') {
      return json(route, { items: [baseTask(ctx)], total: 1, page: 1, size: 20, nodeLabels: {} })
    }
    return json(route, {})
  })
}

/**
 * v-switch 把 data-testid 放在外层容器上，容器内是一个原生 checkbox input；
 * 断言状态取该 input，点击用容器本身即可。
 */
function switchInput(dialog: ReturnType<Page['getByRole']>, testId: string) {
  return dialog.getByTestId(testId).locator('input[type="checkbox"]')
}

/** 点容器空白处不保证命中控件；直接点它内部的 label，等同真实点击。 */
async function toggleSwitch(dialog: ReturnType<Page['getByRole']>, testId: string) {
  await dialog.getByTestId(testId).locator('label').first().click()
}

/**
 * 从任务详情的既有「重新处理」入口打开弹窗——与真实使用路径一致，
 * 不新造入口，也不依赖列表页的临时结构。
 */
async function openDialog(page: Page) {
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=job-1&runId=run-1`)
  const entry = page.getByRole('button', { name: '重新处理' }).first()
  await expect(entry).toBeVisible({ timeout: 25000 })
  await entry.click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible({ timeout: 15000 })
  return dialog
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', s => s.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('普通重新处理：默认不纠正，只提交目标库', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: { jobId: 'j', runId: 'r', status: 'RUNNING', warnings: [] } }, bodies: [] }
  install(page, ctx)
  const dialog = await openDialog(page)

  // 默认关闭纠正，纠错字段与旧成果清理警示都不出现
  await expect(switchInput(dialog, 'reprocess-correct')).not.toBeChecked()
  await expect(dialog.getByTestId('reprocess-correct-fields')).toHaveCount(0)
  await expect(dialog.getByTestId('reprocess-cleanup-hint')).toContainText('不会自动搬移或删除')

  await dialog.getByTestId('reprocess-confirm').click()
  await expect.poll(() => ctx.bodies.length, { timeout: 15000 }).toBe(1)
  const body = ctx.bodies[0]!
  expect(body.replacePreviousResult).toBeUndefined()
  expect(body.identity).toBeUndefined()
  expect(body.output).toEqual({ storageNodeId: NODE_ID, path: '/library' })
})

test('纠正提交范围：书名必填、作者可选，提交 replacePreviousResult 与 identity', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: { jobId: 'j', runId: 'r', status: 'RUNNING', warnings: [] } }, bodies: [] }
  install(page, ctx)
  const dialog = await openDialog(page)

  await toggleSwitch(dialog, 'reprocess-correct')
  await expect(dialog.getByTestId('reprocess-correct-fields')).toBeVisible()

  // 书名缺失时确认保持禁用，不产生请求
  await expect(dialog.getByTestId('reprocess-confirm')).toBeDisabled()
  // 只填书名即可提交
  await dialog.getByTestId('reprocess-correct-title').locator('input').fill('轻舔丝绒')
  await expect(dialog.getByTestId('reprocess-confirm')).toBeEnabled()
  // 提交前的后果说明改成纠正口径
  await expect(dialog.getByTestId('reprocess-cleanup-hint')).toContainText('登记成功后，才会清理这一版的旧成果')

  await dialog.getByTestId('reprocess-confirm').click()
  await expect.poll(() => ctx.bodies.length, { timeout: 15000 }).toBe(1)
  const body = ctx.bodies[0]!
  expect(body.replacePreviousResult).toBe(true)
  expect(body.identity).toEqual({ title: '轻舔丝绒' })
  expect(body.reuseMetadata).toBeUndefined()
  expect(body.output).toEqual({ storageNodeId: NODE_ID, path: '/library' })

  await page.screenshot({ path: '/tmp/cms-correct-dialog-1440.png', fullPage: false })
})

test('作者可选：填了就一起提交，且与复用互斥', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: { jobId: 'j', runId: 'r', status: 'RUNNING', warnings: [] } }, bodies: [] }
  install(page, ctx)
  const dialog = await openDialog(page)

  // 先开复用，再开纠正：复用被自动关闭且禁用
  await toggleSwitch(dialog, 'reprocess-reuse-metadata')
  await expect(switchInput(dialog, 'reprocess-reuse-metadata')).toBeChecked()
  await toggleSwitch(dialog, 'reprocess-correct')
  await expect(switchInput(dialog, 'reprocess-reuse-metadata')).not.toBeChecked()
  await expect(switchInput(dialog, 'reprocess-reuse-metadata')).toBeDisabled()
  await expect(dialog.getByTestId('reprocess-reuse-hint')).toContainText('不能同时复用')

  await dialog.getByTestId('reprocess-correct-title').locator('input').fill('荆棘之城')
  await dialog.getByTestId('reprocess-correct-author').locator('input').fill('萨拉·沃特斯')
  await dialog.getByTestId('reprocess-confirm').click()
  await expect.poll(() => ctx.bodies.length, { timeout: 15000 }).toBe(1)
  const body = ctx.bodies[0]!
  expect(body.identity).toEqual({ title: '荆棘之城', author: '萨拉·沃特斯' })
  expect(body.reuseMetadata).toBeUndefined()
})

test('不可用原因：后端 replaceReason 原样显示，入口保持关闭', async ({ page }) => {
  const reason = '旧归档与独立来源指向同一文件，无法清理该归档'
  const ctx: Ctx = { replaceAvailable: false, replaceReason: reason, reuseAvailable: true, submit: { status: 200, body: {} }, bodies: [] }
  install(page, ctx)
  const dialog = await openDialog(page)

  const unavailable = dialog.getByTestId('reprocess-correct-unavailable')
  await expect(unavailable).toBeVisible()
  await expect(unavailable).toContainText(reason)
  await expect(switchInput(dialog, 'reprocess-correct')).toBeDisabled()
  // 关闭时不放出具破坏性的字段
  await expect(dialog.getByTestId('reprocess-correct-fields')).toHaveCount(0)
})

test('提交错误：原因就地保留，书名与目标库输入不丢', async ({ page }) => {
  const ctx: Ctx = {
    replaceAvailable: true, replaceReason: '', reuseAvailable: false,
    submit: { status: 400, body: { error: 'Bad Request', message: '纠正归档需要填写正确书名并选定目标库' } },
    bodies: [],
  }
  install(page, ctx)
  const dialog = await openDialog(page)

  await toggleSwitch(dialog, 'reprocess-correct')
  await dialog.getByTestId('reprocess-correct-title').locator('input').fill('轻舔丝绒')
  await dialog.getByTestId('reprocess-correct-author').locator('input').fill('沃特斯')
  await dialog.getByTestId('reprocess-confirm').click()

  // 原因留在对话框内，弹窗不关闭
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText('纠正归档需要填写正确书名并选定目标库')
  // 输入保持原样，用户改一处即可重试
  await expect(dialog.getByTestId('reprocess-correct-title').locator('input')).toHaveValue('轻舔丝绒')
  await expect(dialog.getByTestId('reprocess-correct-author').locator('input')).toHaveValue('沃特斯')
  await expect(switchInput(dialog, 'reprocess-correct')).toBeChecked()
})

test('390px：纠错字段可读、可填，不横向溢出', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: { jobId: 'j', runId: 'r', status: 'RUNNING', warnings: [] } }, bodies: [] }
  install(page, ctx)
  await page.setViewportSize({ width: 390, height: 844 })
  const dialog = await openDialog(page)

  await toggleSwitch(dialog, 'reprocess-correct')
  await expect(dialog.getByTestId('reprocess-correct-fields')).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  await dialog.getByTestId('reprocess-correct-title').locator('input').fill('轻舔丝绒')
  await expect(dialog.getByTestId('reprocess-confirm')).toBeEnabled()
  await page.screenshot({ path: '/tmp/cms-correct-dialog-390.png', fullPage: false })
})

test('英文环境：纠错入口与不可用原因都有可读文案', async ({ page }) => {
  const reason = 'The old archive and the independent source point to the same file'
  const ctx: Ctx = { replaceAvailable: false, replaceReason: reason, reuseAvailable: true, submit: { status: 200, body: {} }, bodies: [] }
  install(page, ctx)
  await page.addInitScript(() => localStorage.setItem('locale', 'en'))
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=job-1&runId=run-1`)
  await page.getByRole('button', { name: 'Process again' }).first().click({ timeout: 25000 })
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible({ timeout: 15000 })
  // 英文下同样给出纠正入口、原因与互斥说明，不留空白或键名
  await expect(dialog).toContainText('Fix the archive and clean up the old result')
  await expect(dialog.getByTestId('reprocess-correct-unavailable')).toContainText(reason)
  await expect(dialog).not.toContainText('reprocessDialog.')
})

test('任务详情：纠错归档三态分别展示，原因取自 error', async ({ page }) => {
  // 页面默认中文：三态文案按中文断言，原因用后端原文（error）比对
  const cases = [
    { status: 'COMPLETED', error: null, expect: '已纠正归档，这一版的旧成果已清理。' },
    { status: 'PENDING', error: '新成果已登记，旧文件仍有引用或清理正在进行', expect: '旧成果待清理' },
    { status: 'SKIPPED', error: '新归档已跳过，旧成果已保留', expect: '这次没有清理旧成果，已保留。' },
  ] as const
  for (const item of cases) {
    const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: {} }, bodies: [], correction: item }
    install(page, ctx)
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=job-1&runId=run-1`)
    const strip = page.getByTestId('archive-correction').last()
    await expect(strip).toBeVisible({ timeout: 25000 })
    await expect(strip).toHaveAttribute('data-status', item.status)
    await expect(strip).toContainText(item.expect)
    if (item.error) await expect(strip).toContainText(item.error)
  }
})

test('390px：纠错结果行不横向溢出', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: {} }, bodies: [],
    correction: { status: 'PENDING', error: '新成果已登记，旧文件仍有引用或清理正在进行' } }
  install(page, ctx)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=job-1&runId=run-1`)
  await expect(page.getByTestId('archive-correction').last()).toBeVisible({ timeout: 25000 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
})

test('完整浏览器闭环：从整理记录打开单文件 → 填正确书名作者选目标库B → 提交落入新运行 → 新归档完成并可打开作品', async ({ page }) => {
  const NEW_JOB_ID = 'job-corrected-1'
  const NEW_RUN_ID = 'run-corrected-1'
  const NEW_TASK_ID = 'task-corrected-1'
  const NEW_ASSET_ID = 'asset-corrected-1'
  const submittedBodies: Record<string, unknown>[] = []

  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

  await page.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname, method = route.request().method()

    if (path === '/api/processing-records') {
      return json(route, {
        items: [{
          id: 'run-1', jobId: 'job-1', name: '小说整理 · 错识别样本',
          status: 'SUCCESS', displayStatus: 'SUCCESS', triggerType: 'MANUAL',
          inputPath: '/input', storageName: '本地', createdAt: '2026-11-30T13:00:00Z',
          counts: { SUCCESS: 1 },
        }],
        total: 1, page: 1, size: 20,
      })
    }
    if (path === '/api/pipeline/runs/run-1/tasks') {
      return json(route, {
        items: [{
          id: TASK_ID, jobId: 'job-1', runId: 'run-1',
          filePath: '/library-a/错名/样本.txt', displayFileName: '样本.txt',
          assetId: 'asset-old', status: 'SUCCESS',
          resultSummary: { attempt: 1, title: '错名样本', authors: ['旧作者'], fileName: '样本.txt', format: 'TXT' },
        }],
        total: 1, page: 1, size: 10,
      })
    }
    if (path === `/api/pipeline/tasks/${TASK_ID}/detail`) {
      return json(route, {
        task: {
          id: TASK_ID, jobId: 'job-1', runId: 'run-1',
          filePath: '/library-a/错名/样本.txt', displayFileName: '样本.txt',
          assetId: 'asset-old', status: 'SUCCESS', createdAt: '2026-11-30T13:00:00Z', updatedAt: '2026-11-30T13:10:00Z',
          organizationOutcome: {
            version: 1, current: 'PUBLICATION',
            archiveStages: { originalTransfer: { status: 'COMPLETED', targetNodeId: NODE_ID, targetPath: '/library-a/错名/样本.txt' } },
          },
        },
        asset: { id: 'asset-old', title: '错名样本', mediaType: 'BOOK', coverUrl: null },
        bookDetail: null, creators: [], tags: [], categories: [], externalIds: [], nodeLogs: [],
      })
    }
    if (path === `/api/reprocessing/task/${TASK_ID}/options`) {
      return json(route, { reuseAvailable: true, reuseReason: '', replaceAvailable: true, replaceReason: '' })
    }
    if (path === `/api/reprocessing/task/${TASK_ID}` && method === 'POST') {
      submittedBodies.push(route.request().postDataJSON() ?? {})
      return json(route, { jobId: NEW_JOB_ID, runId: NEW_RUN_ID, status: 'SUCCESS', warnings: [] })
    }
    if (path === '/api/libraries') {
      return json(route, [
        { id: 'lib-a', name: 'A 库', displayOrder: 1, contentStorageNodeId: NODE_ID, contentRoot: '/library-a' },
        { id: 'lib-b', name: 'B 库', displayOrder: 2, contentStorageNodeId: NODE_ID, contentRoot: '/library-b' },
      ])
    }
    if (path === '/api/storage-nodes') {
      return json(route, [{ id: NODE_ID, name: '本地', isReadonly: false, isMaintaining: false }])
    }
    if (path === `/api/pipeline/jobs/${NEW_JOB_ID}`) {
      return json(route, { id: NEW_JOB_ID, name: '小说整理 · 重新处理', status: 'SUCCESS', triggerMode: 'MANUAL', createdAt: '2026-12-01T10:00:00Z', updatedAt: '2026-12-01T10:01:00Z' })
    }
    if (path === `/api/pipeline/jobs/${NEW_JOB_ID}/runs`) {
      return json(route, { items: [{ id: NEW_RUN_ID, jobId: NEW_JOB_ID, status: 'SUCCESS', triggerType: 'MANUAL', taskCount: 1, taskCounts: { SUCCESS: 1 }, createdAt: '2026-12-01T10:00:00Z' }], total: 1, page: 1, size: 20 })
    }
    if (path === `/api/pipeline/runs/${NEW_RUN_ID}`) {
      return json(route, { id: NEW_RUN_ID, jobId: NEW_JOB_ID, status: 'SUCCESS', triggerType: 'MANUAL', taskCount: 1, taskCounts: { SUCCESS: 1 }, sourceFileActionSnapshot: 'COPY', createdAt: '2026-12-01T10:00:00Z', finishedAt: '2026-12-01T10:01:00Z' })
    }
    if (path === `/api/pipeline/runs/${NEW_RUN_ID}/tasks`) {
      return json(route, {
        items: [{
          id: NEW_TASK_ID, jobId: NEW_JOB_ID, runId: NEW_RUN_ID,
          filePath: '/library-b/正确书名/样本.txt', displayFileName: '样本.txt',
          assetId: NEW_ASSET_ID, status: 'SUCCESS',
          resultSummary: { attempt: 1, title: '正确书名', authors: ['正确作者'], fileName: '样本.txt', format: 'TXT' },
        }],
        total: 1, page: 1, size: 50,
      })
    }
    if (path === `/api/pipeline/tasks/${NEW_TASK_ID}/detail`) {
      return json(route, {
        task: {
          id: NEW_TASK_ID, jobId: NEW_JOB_ID, runId: NEW_RUN_ID,
          filePath: '/library-a/错名/样本.txt', displayFileName: '样本.txt',
          assetId: NEW_ASSET_ID, contentVersionId: 'ver-new-1', status: 'SUCCESS',
          createdAt: '2026-12-01T10:00:00Z', updatedAt: '2026-12-01T10:01:00Z',
          organizationOutcome: {
            version: 1, current: 'PUBLICATION', startedAt: '2026-12-01T10:00:00Z', finishedAt: '2026-12-01T10:01:00Z',
            content: { versionId: 'ver-new-1', chapters: 5 },
            publication: { saved: ['ORIGINAL_SOURCE'], failed: 0, files: [{ role: 'ORIGINAL_SOURCE', path: '/library-b/正确书名/样本.txt' }] },
            archiveStages: {
              originalTransfer: { status: 'COMPLETED', targetNodeId: NODE_ID, targetPath: '/library-b/正确书名/样本.txt' },
              archiveCorrection: { status: 'COMPLETED', error: null, updatedAt: '2026-12-01T10:01:00Z' },
            },
          },
        },
        asset: { id: NEW_ASSET_ID, title: '正确书名', mediaType: 'BOOK', coverUrl: null },
        bookDetail: null, creators: [{ name: '正确作者', role: 'AUTHOR' }], tags: [], categories: [], externalIds: [], nodeLogs: [],
      })
    }
    if (path === `/api/assets/${NEW_ASSET_ID}/detail`) {
      return json(route, {
        id: NEW_ASSET_ID, title: '正确书名', effectiveTitle: '正确书名', mediaType: 'BOOK', coverUrl: null, lockedFields: [],
        asset: { id: NEW_ASSET_ID, title: '正确书名', mediaType: 'BOOK', coverUrl: null, lockedFields: [] },
        bookDetail: { title: '正确书名' }, creators: [{ name: '正确作者', role: 'AUTHOR' }], tags: [], categories: [], externalIds: [],
        files: [{ id: 'f-new', fileName: '样本.txt', remotePath: '/library-b/正确书名/样本.txt', mediaFormat: 'TXT', mediaDetails: { assetRole: 'ORIGINAL_SOURCE' } }],
      })
    }
    if (path.endsWith('/neighbors')) return json(route, { previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0 })
    if (path.endsWith('/node-attempts')) return json(route, { items: [], total: 0, page: 1, size: 100 })
    if (path.endsWith('/asset-decisions')) return json(route, [])
    return json(route, {})
  })

  // 1) 从整理记录展开批次并打开单文件记录
  await page.goto('/workshop/pipeline/jobs')
  await page.getByTestId('record-expand-btn').first().click()
  await page.getByTestId('record-expanded-task-link').first().click()
  await expect(page).toHaveURL(new RegExp(`/workshop/pipeline/tasks/${TASK_ID}`))

  // 2) 打开重新处理 → 勾选纠正归档 → 选目标库 B → 填正确书名和作者 → 提交
  await page.getByRole('button', { name: '重新处理' }).first().click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await dialog.getByTestId('reprocess-target-library').click()
  await page.getByRole('option', { name: 'B 库' }).click()
  await toggleSwitch(dialog, 'reprocess-correct')
  await dialog.getByTestId('reprocess-correct-title').locator('input').fill('正确书名')
  await dialog.getByTestId('reprocess-correct-author').locator('input').fill('正确作者')
  await dialog.getByTestId('reprocess-confirm').click()

  await expect.poll(() => submittedBodies.length).toBe(1)
  expect(submittedBodies[0]).toEqual({
    output: { storageNodeId: NODE_ID, path: '/library-b' },
    replacePreviousResult: true,
    identity: { title: '正确书名', author: '正确作者' },
  })

  // 3) 自动落到新运行 → 打开新任务详情 → 看到新归档路径、纠错完成提示与「查看作品与文件」入口
  await expect(page).toHaveURL(new RegExp(`/workshop/pipeline/jobs/${NEW_JOB_ID}`))
  await page.locator('.rt-link', { hasText: '正确书名' }).click()
  await expect(page).toHaveURL(new RegExp(`/workshop/pipeline/tasks/${NEW_TASK_ID}`))
  await expect(page.getByTestId('archive-correction')).toHaveAttribute('data-status', 'COMPLETED')
  await expect(page.locator('.saved-file')).toContainText('/library-b/正确书名/样本.txt')
  await page.getByRole('button', { name: '查看作品与文件' }).click()
  await expect(page).toHaveURL(new RegExp(`/asset/${NEW_ASSET_ID}`))
  await expect(page.getByRole('heading', { name: '正确书名' })).toBeVisible()
})

test('无可写目标库：纠错说明原因并阻止提交，普通重处理仍按默认位置', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: {} }, bodies: [], noWritableLibrary: true }
  install(page, ctx)
  const dialog = await openDialog(page)

  // 没有可写库：纠错开关禁用，并说明为什么要先配库
  await expect(switchInput(dialog, 'reprocess-correct')).toBeDisabled()
  await expect(dialog.getByTestId('reprocess-correct-blocked')).toContainText('当前没有可写的库')
  await expect(dialog.getByTestId('reprocess-no-writable-library')).toContainText('纠正必须落到一个明确的资源库')

  // 普通重处理仍可提交，且不带 output（沿用默认位置）
  await expect(dialog.getByTestId('reprocess-confirm')).toBeEnabled()
  await dialog.getByTestId('reprocess-confirm').click()
  await expect.poll(() => ctx.bodies.length, { timeout: 15000 }).toBe(1)
  expect(ctx.bodies[0]!.output).toBeUndefined()
})

test('503 且带 jobId/runId：说明运行已创建，提供查看入口，不再重复创建', async ({ page }) => {
  const ctx: Ctx = {
    replaceAvailable: true, replaceReason: '', reuseAvailable: false,
    submit: { status: 503, body: { message: '重新处理未能派发，请到处理记录查看', jobId: 'job-created', runId: 'run-created' } },
    bodies: [],
  }
  install(page, ctx)
  const dialog = await openDialog(page)

  await dialog.getByTestId('reprocess-confirm').click()
  await expect(dialog.getByTestId('reprocess-dispatch-failed')).toBeVisible({ timeout: 15000 })
  await expect(dialog.getByTestId('reprocess-dispatch-failed')).toContainText('已经创建')
  // 确认按钮换成「查看这次运行」，不再提供重复提交
  await expect(dialog.getByTestId('reprocess-confirm')).toHaveCount(0)
  const view = dialog.getByTestId('reprocess-view-run')
  await expect(view).toBeVisible()
  // 派发失败后只剩"查看这次运行"，取消仍可关闭；确认入口不再出现
  await expect(dialog.getByTestId('reprocess-cancel')).toBeVisible()
  await view.click()
  // 沿用原跳转：落到这次创建的运行
  await expect(page).toHaveURL(/job-created/, { timeout: 15000 })
  await expect(page).toHaveURL(/run-created/)
  expect(ctx.bodies.length, '只提交过一次，不重复创建').toBe(1)
})

test('普通参数错误：留在对话框并保留输入，不出现创建入口', async ({ page }) => {
  const ctx: Ctx = {
    replaceAvailable: true, replaceReason: '', reuseAvailable: true,
    submit: { status: 400, body: { error: 'Bad Request', message: '纠正归档需要填写正确书名并选定目标库' } },
    bodies: [],
  }
  install(page, ctx)
  const dialog = await openDialog(page)
  await toggleSwitch(dialog, 'reprocess-correct')
  await dialog.getByTestId('reprocess-correct-title').locator('input').fill('轻舔丝绒')
  await dialog.getByTestId('reprocess-confirm').click()

  await expect(dialog.getByTestId('reprocess-error')).toContainText('纠正归档需要填写正确书名并选定目标库')
  await expect(dialog.getByTestId('reprocess-dispatch-failed')).toHaveCount(0)
  await expect(dialog.getByTestId('reprocess-view-run')).toHaveCount(0)
  await expect(dialog.getByTestId('reprocess-correct-title').locator('input')).toHaveValue('轻舔丝绒')
})

test('任务详情不再重复页级提醒原文，改为指向「需要处理的问题」', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: {} }, bodies: [],
    readWarnings: ['OCR文字已归一化：半角标点转全角537处、繁体转简体2处', '2页识别置信度偏低（第129、139页）', '正文有1处编码损坏，已用�标记，请核对'] }
  install(page, ctx)
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=job-1&runId=run-1`)
  const timeline = page.getByTestId('book-processing-results').last()
  await expect(page.getByTestId('task-ocr-detail')).toBeVisible({ timeout: 25000 })

  await expect(page.getByTestId('task-ocr-detail')).toContainText('识别置信度偏低')
  await expect(page.getByTestId('task-ocr-detail')).toContainText('正文有1处编码损坏')
  await expect(page.getByTestId('task-ocr-detail')).not.toContainText('OCR文字已归一化')
  await page.getByTestId('task-info-notes').locator('summary').click()
  await expect(page.getByTestId('task-info-notes')).toContainText('OCR文字已归一化')
  // 处理过程只给指向，不重复同一句
  await expect(timeline.getByTestId('book-results-ocr-pointer')).toContainText('已在「需要处理的问题」列出')
  expect((await timeline.innerText()).includes('OCR文字已归一化')).toBe(false)
})

test('目录名解析中不显示「目录名称暂不可用」', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: {} }, bodies: [] }
  install(page, ctx)
  // 浏览接口保持挂起：目录名一直未解析完成
  await page.route(/\/browse/, () => { /* never resolves */ })
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=job-1&runId=run-1`)
  const timeline = page.getByTestId('book-processing-results').last()
  await expect(timeline).toBeVisible({ timeout: 25000 })
  await page.waitForTimeout(800)
  expect(await timeline.innerText()).not.toContain('目录名称暂不可用')
  // 原始文件仍能看到文件名，不因目录未解析而空着
  await expect(timeline).toContainText('轻舔丝绒.pdf')
})

test('目录名解析成功：保存结果换成可读路径', async ({ page }) => {
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: {} }, bodies: [] }
  install(page, ctx)
  // 数字目录 → 面包屑名称；这是 115/夸克等网盘的真实形态
  await page.route(/\/browse/, (route) =>
    route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({
      entries: [], notice: null,
      breadcrumbs: [
        { path: '/3541069542321030618', name: 'Other' },
        { path: '/3541069542321030618/3565185804659590913', name: 'umc' },
        { path: '/3541069542321030618/3565185804659590913/3573787400716944537', name: '轻舔丝绒' },
      ],
    }) }))
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=job-1&runId=run-1`)
  const timeline = page.getByTestId('book-processing-results').last()
  await expect(timeline).toBeVisible({ timeout: 25000 })

  // 解析完成后显示名称链，而不是一长串数字；也不该再停在"暂不可用"
  await expect(timeline).toContainText('/Other/umc/轻舔丝绒', { timeout: 15000 })
  expect(await timeline.innerText()).not.toContain('目录名称暂不可用')
  // 原始文件仍带文件名
  await expect(timeline).toContainText('轻舔丝绒.pdf')
})

/**
 * 键盘路径（含慢响应）。
 *
 * 这套断言在整套回归里曾经失败、单跑却 4/4：根因是弹窗打开后焦点先落在遮罩容器上，
 * 第一次 Tab 的落点取决于内容是否渲染完——慢机器会漂到对话框外。
 * 现在打开即把焦点固定到卡片，这里再用慢响应显式压住这个时序。
 */
test('键盘可达（慢响应）：重试入口 → 纠错开关 → 书名/作者 → 确认', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  const ctx: Ctx = { replaceAvailable: true, replaceReason: '', reuseAvailable: true, submit: { status: 200, body: { jobId: 'j', runId: 'r', status: 'RUNNING', warnings: [] } }, bodies: [] }
  install(page, ctx)
  // 每个 /api 响应延迟 350ms：模拟整套回归时的负载，放大焦点时序问题
  await page.route(/\/api\//, async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 350))
    return route.fallback()
  })
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=job-1&runId=run-1`)
  const entry = page.getByRole('button', { name: '重新处理' }).first()
  await expect(entry).toBeVisible({ timeout: 40000 })
  await entry.focus()
  await page.keyboard.press('Enter')

  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible({ timeout: 30000 })
  await expect(dialog.getByTestId('reprocess-card')).toBeFocused()
  await expect(dialog.getByTestId('reprocess-correct').locator('input')).toBeEnabled()
  // 打开后焦点必须在对话框内，且后续 Tab 顺序从第一个控件开始
  await expect.poll(
    () => page.evaluate(() => {
      const active = document.activeElement
      const root = document.querySelector('[role="dialog"]')
      return Boolean(root && active && root.contains(active))
    }),
    { timeout: 20000, message: '弹窗打开后焦点应落在对话框内' },
  ).toBe(true)

  // 只靠键盘打开纠正并用空格切换
  let switched = false
  for (let i = 0; i < 12; i++) {
    const label = await page.evaluate(() => document.activeElement?.getAttribute('aria-label') ?? '')
    if (label.includes('纠正归档')) { await page.keyboard.press('Space'); switched = true; break }
    await page.keyboard.press('Tab')
  }
  expect(switched, '纠错开关应可用 Tab 到达').toBe(true)
  await expect(dialog.getByTestId('reprocess-correct-fields')).toBeVisible()

  await page.keyboard.press('Tab')
  await page.keyboard.type('轻舔丝绒')
  await expect(dialog.getByTestId('reprocess-correct-title').locator('input')).toHaveValue('轻舔丝绒')
  await page.keyboard.press('Tab')
  await page.keyboard.type('萨拉·沃特斯')
  await expect(dialog.getByTestId('reprocess-correct-author').locator('input')).toHaveValue('萨拉·沃特斯')
  await expect(dialog.getByTestId('reprocess-confirm')).toBeEnabled()
  expect(errors).toEqual([])
})
