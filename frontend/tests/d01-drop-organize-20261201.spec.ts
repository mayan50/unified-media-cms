/**
 * D01 文件管理拖入整理（2026-12-01）
 *
 * 覆盖：拖入/选择 TXT·EPUB·PDF → 暂存 → 逐本预演 → 确认提交 → 返回记录。
 * 以及不支持格式、上传超限、暂存失败、取消与 390px 键盘操作的反馈。
 *
 * 上传限制与暂存生命周期由 Gemini 的后端契约负责，这里用受控接口把页面做顺。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const NODE = 'node-local'
const JOB_ID = 'job-drop'
const RUN_ID = 'run-drop'

interface Ctx {
  /** 暂存接口的受控响应 */
  stage: { status: number; body: unknown }
  stageCalls: number
  submitBodies: unknown[]
  abandoned?: string[]
  inputFormats?: string[]
}

function install(pg: Page, ctx: Ctx) {
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname, method = route.request().method()

    if (path === '/api/products/novel-organizer/staged-upload' && method === 'POST') {
      ctx.stageCalls += 1
      return json(route, ctx.stage.body, ctx.stage.status)
    }
    if (path === '/api/products/novel-organizer/staged-upload' && method === 'DELETE') {
      const abandoned = ctx.abandoned ??= []
      abandoned.push(url.searchParams.get('directoryPath') ?? '')
      return json(route, { deleted: true })
    }
    if (path === '/api/products/novel-organizer/archive-preview' && method === 'POST') {
      return json(route, { supported: true, targetSubdir: '轻舔丝绒', targetFileName: '轻舔丝绒.pdf' })
    }
    if (path === '/api/products/novel-organizer/start' && method === 'POST') {
      ctx.submitBodies.push(route.request().postDataJSON())
      return json(route, { jobId: JOB_ID, runId: RUN_ID, status: 'QUEUED', warnings: [] })
    }
    if (path === '/api/storage-nodes') {
      return json(route, [{ id: NODE, name: '本地', providerType: 'LOCAL', isReadonly: false, isMaintaining: false, sourceFileOperationsSupported: true }])
    }
    if (/\/api\/storage-nodes\/[^/]+\/browse$/.test(path)) {
      return json(route, { entries: [], breadcrumbs: [{ path: '/', name: '根目录' }], notice: null })
    }
    if (path.includes('/storage-nodes') && path.includes('tree')) return json(route, { children: [] })
    if (path === '/api/products') return json(route, [])
    if (path === '/api/libraries') return json(route, [{ id: 'library-target', name: '测试库', contentStorageNodeId: NODE, contentRoot: '/library' }])
    if (path === '/api/products/novel-organizer/default-policy')
      return json(route, { retries: 2, exhausted: 'continue', capabilities: {}, inputFormats: ctx.inputFormats ?? ['TXT', 'EPUB', 'PDF'] })
    if (path === '/api/products/novel-organizer/capabilities') return json(route, [])
    if (path.includes('/organizer/policy') || path.includes('/organizer/extensions') || path.includes('/organizer/capabilities')) {
      return json(route, {})
    }
    if (/\/api\/pipeline\/jobs\/[^/]+$/.test(path)) {
      return json(route, { id: JOB_ID, name: '拖入整理', status: 'QUEUED', errorMessage: null,
        inputStorageNodeId: NODE, inputPathText: '/staging', sourceFileAction: 'COPY',
        triggerMode: 'MANUAL', createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' })
    }
    if (/\/api\/pipeline\/jobs\/[^/]+\/runs$/.test(path)) {
      return json(route, { items: [{ id: RUN_ID, jobId: JOB_ID, status: 'QUEUED', triggerType: 'MANUAL',
        taskCount: 1, plannedTotal: 1, taskCounts: {}, startedAt: null, finishedAt: null,
        createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' }], total: 1, page: 1, size: 20 })
    }
    if (/\/api\/pipeline\/runs\/[^/]+$/.test(path)) {
      return json(route, { id: RUN_ID, jobId: JOB_ID, status: 'QUEUED', triggerType: 'MANUAL',
        taskCount: 1, plannedTotal: 1, taskCounts: {}, startedAt: null, finishedAt: null,
        createdAt: '2026-12-01T09:00:00Z', updatedAt: '2026-12-01T09:00:00Z' })
    }
    if (/\/api\/pipeline\/runs\/[^/]+\/tasks$/.test(path)) {
      return json(route, { items: [], total: 0, page: 1, size: 50, nodeLabels: {} })
    }
    return json(route, {})
  })
}

/** 用 DataTransfer 触发真实的 drop 事件，文件对象来自浏览器端构造。 */
async function dropFiles(page: Page, names: string[]) {
  await page.evaluate((fileNames: string[]) => {
    const dt = new DataTransfer()
    for (const name of fileNames) {
      dt.items.add(new File(['demo'], name, { type: 'application/octet-stream' }))
    }
    const zone = document.querySelector('[data-testid="organizer-drop-zone"]')!
    zone.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt }))
  }, names)
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', s => s.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('拖入 TXT/EPUB/PDF：暂存后进入逐本核对并可使用', async ({ page }) => {
  const ctx: Ctx = {
    stage: { status: 200, body: { storageNodeId: NODE, directoryPath: '/staging/20261201',
      files: [{ fileName: '轻舔丝绒.pdf', path: '/staging/20261201/轻舔丝绒.pdf', size: 1024 }] } },
    stageCalls: 0, submitBodies: [],
  }
  install(page, ctx)
  await page.goto('/workshop/files')
  await expect(page.getByTestId('organizer-drop-zone')).toBeVisible({ timeout: 25000 })

  await dropFiles(page, ['轻舔丝绒.pdf'])
  await expect.poll(() => ctx.stageCalls, { timeout: 15000 }).toBe(1)
  // 暂存成功后进入选择上下文，URL 带上本次选择
  await expect(page).toHaveURL(/selection=/, { timeout: 15000 })
  await expect(page.getByTestId('drop-upload-error')).toHaveCount(0)
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByTestId('organizer-confirm-summary')).toContainText('轻舔丝绒.pdf')
  await dialog.getByRole('button', { name: '开始整理', exact: true }).click()
  await expect(page).toHaveURL(new RegExp(`/workshop/pipeline/jobs/${JOB_ID}\\?runId=${RUN_ID}`))
  expect(ctx.submitBodies).toEqual([expect.objectContaining({
    input: { storageNodeId: NODE, path: '/staging/20261201' }, output: { storageNodeId: NODE, path: '/library' },
    selectedPaths: ['/staging/20261201/轻舔丝绒.pdf'], sourceFileAction: 'COPY',
  })])
  expect(ctx.abandoned ?? []).toEqual([])
})

test('不支持格式：本地挡下并说明，不发起暂存请求', async ({ page }) => {
  const ctx: Ctx = { stage: { status: 200, body: { files: [] } }, stageCalls: 0, submitBodies: [] }
  install(page, ctx)
  await page.goto('/workshop/files')
  await expect(page.getByTestId('organizer-drop-zone')).toBeVisible({ timeout: 25000 })

  await dropFiles(page, ['说明.docx'])
  const err = page.getByTestId('drop-upload-error')
  await expect(err).toBeVisible({ timeout: 10000 })
  await expect(err).toContainText('说明.docx')
  await expect(err).toContainText('TXT、EPUB、PDF')
  // 纯不支持的文件不应该白跑一趟上传
  expect(ctx.stageCalls, '不支持的类型不应发请求').toBe(0)
  await expect(page).not.toHaveURL(/selection=/)
})

test('缺少 PDF 读取插件时不暂存 PDF，并说明原因', async ({ page }) => {
  const ctx: Ctx = {
    stage: { status: 200, body: {} }, stageCalls: 0, submitBodies: [], inputFormats: ['TXT', 'EPUB'],
  }
  install(page, ctx)
  await page.goto('/workshop/files')
  await expect(page.getByTestId('organizer-drop-input')).toHaveAttribute('accept', '.txt,.epub')
  await dropFiles(page, ['扫描样本.pdf'])
  const error = page.getByTestId('drop-upload-error')
  await expect(error).toContainText('缺少可用的读取插件')
  await expect(error).toContainText('扫描样本.pdf')
  expect(ctx.stageCalls).toBe(0)
  await expect(page).not.toHaveURL(/selection=/)
})

test('混合拖入：只上传支持的类型，并说明被忽略的文件', async ({ page }) => {
  const ctx: Ctx = {
    stage: { status: 200, body: { storageNodeId: NODE, directoryPath: '/staging/x',
      files: [{ fileName: 'a.txt', path: '/staging/x/a.txt', size: 10 }] } },
    stageCalls: 0, submitBodies: [],
  }
  install(page, ctx)
  await page.goto('/workshop/files')
  await expect(page.getByTestId('organizer-drop-zone')).toBeVisible({ timeout: 25000 })

  await dropFiles(page, ['a.txt', 'b.docx'])
  await expect.poll(() => ctx.stageCalls, { timeout: 15000 }).toBe(1)
  await expect(page.getByTestId('drop-upload-error')).toContainText('b.docx')
  await expect(page).toHaveURL(/selection=/)
})

test('上传超限：后端拒绝原因就地显示，不进入逐本核对', async ({ page }) => {
  const ctx: Ctx = {
    stage: { status: 400, body: { error: 'Bad Request', message: '文件超过单件大小上限：big.pdf' } },
    stageCalls: 0, submitBodies: [],
  }
  install(page, ctx)
  await page.goto('/workshop/files')
  await expect(page.getByTestId('organizer-drop-zone')).toBeVisible({ timeout: 25000 })

  await dropFiles(page, ['big.pdf'])
  const err = page.getByTestId('drop-upload-error')
  await expect(err).toBeVisible({ timeout: 15000 })
  await expect(err).toContainText('超过单件大小上限')
  await expect(page).not.toHaveURL(/selection=/)
})

test('暂存失败：说明原因并可再次拖入（不残留失败状态）', async ({ page }) => {
  const ctx: Ctx = {
    stage: { status: 500, body: { error: 'Internal Server Error', message: '暂存目录不可写' } },
    stageCalls: 0, submitBodies: [],
  }
  install(page, ctx)
  await page.goto('/workshop/files')
  await expect(page.getByTestId('organizer-drop-zone')).toBeVisible({ timeout: 25000 })

  await dropFiles(page, ['a.epub'])
  await expect(page.getByTestId('drop-upload-error')).toBeVisible({ timeout: 15000 })

  // 恢复后再拖一次应当成功，旧错误不阻塞
  ctx.stage = { status: 200, body: { storageNodeId: NODE, directoryPath: '/staging/y',
    files: [{ fileName: 'a.epub', path: '/staging/y/a.epub', size: 10 }] } }
  await dropFiles(page, ['a.epub'])
  await expect(page).toHaveURL(/selection=/, { timeout: 15000 })
})

test('取消暂存选择：回到文件浏览，不产生整理提交', async ({ page }) => {
  const ctx: Ctx = {
    stage: { status: 200, body: { storageNodeId: NODE, directoryPath: '/staging/z',
      files: [{ fileName: 'a.txt', path: '/staging/z/a.txt', size: 10 }] } },
    stageCalls: 0, submitBodies: [],
  }
  install(page, ctx)
  await page.goto('/workshop/files')
  await expect(page.getByTestId('organizer-drop-zone')).toBeVisible({ timeout: 25000 })
  await dropFiles(page, ['a.txt'])
  await expect(page).toHaveURL(/selection=/, { timeout: 15000 })

  // 返回调整选择：撤销本次暂存选择
  await page.getByRole('dialog').getByRole('button', { name: '取消', exact: true }).click()
  await expect(page).not.toHaveURL(/selection=/)
  await expect.poll(() => ctx.abandoned).toEqual(['/staging/z'])
  expect(ctx.submitBodies.length, '取消不应产生整理提交').toBe(0)
})

test('390px：拖入区可读，键盘可到达选择入口', async ({ page }) => {
  const ctx: Ctx = { stage: { status: 200, body: { files: [] } }, stageCalls: 0, submitBodies: [] }
  install(page, ctx)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/workshop/files')
  const zone = page.getByTestId('organizer-drop-zone')
  await expect(zone).toBeVisible({ timeout: 25000 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)

  // 选择入口是真实按钮，可聚焦并用键盘触发
  const pick = page.getByTestId('organizer-drop-pick')
  await expect(pick).toBeVisible()
  await pick.focus()
  expect(await page.evaluate(() => document.activeElement?.getAttribute('data-testid'))).toBe('organizer-drop-pick')
  // hidden input 仍带 accept，供文件选择框过滤
  await expect(page.getByTestId('organizer-drop-input')).toHaveAttribute('accept', '.txt,.epub,.pdf')
  await page.screenshot({ path: '/tmp/d01-drop-390.png' })
})
