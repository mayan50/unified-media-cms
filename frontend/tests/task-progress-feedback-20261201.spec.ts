/**
 * 整理运行的进度反馈（2026-12-01 一期）
 *
 * 目标：用户停在一个页面就知道文件在做什么、在哪里等、是否需要自己处理。
 * 覆盖单一批次里同时出现：长 PDF（扫描页数进行中）、已完成 TXT、裁决已确认并排队。
 *
 * 全部用 page.route() 受控响应；数据形状照抄 5297 历史九件批次接口的字段。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const JOB_ID = '412776f0-0e34-44fb-9348-9eaaee5cbb01'
const RUN_ID = '66aed586-dcfd-4ec3-b019-936a1c5cd6e3'

const PDF_TASK = '83304db7-483d-4933-a02a-b46c21053953'
const TXT_TASK = '7b4be14e-612f-4b91-aa9d-12002235d453'
const QUEUED_TASK = '5f55f547-14d3-4f6a-860e-a30a6bfbcac5'
const WAIT_TASK = 'aaaaaaaa-0000-4000-8000-000000000001'
const DISPATCH_TASK = 'aaaaaaaa-0000-4000-8000-000000000002'
const ARCHIVE_TASK = 'aaaaaaaa-0000-4000-8000-000000000003'
const WRITEBACK_TASK = 'aaaaaaaa-0000-4000-8000-000000000004'

function iso(minutes: number) {
  return new Date(Date.UTC(2026, 10, 30, 13, 0, 0) + minutes * 60000).toISOString()
}

function baseTask(id: string, name: string, status: string, outcome: Record<string, unknown> | null) {
  return {
    id, jobId: JOB_ID, runId: RUN_ID, filePath: `/library/${name}`, displayFileName: name,
    assetId: null, status, scrapeStatus: null, lastCompletedNode: null, errorMessage: null,
    organizationOutcome: outcome, createdAt: iso(0), updatedAt: iso(60),
  }
}

/** 关键样本：同一批里长 PDF 正在识别扫描页、TXT 已完成、一条裁决后排队的任务。 */
function batchTasks() {
  return [
    // 长 PDF：正在逐页识别，后端已写入 148/327 页
    baseTask(PDF_TASK, '轻舔丝绒.pdf', 'RUNNING', {
      version: 1, current: 'INFORMATION', startedAt: iso(0), status: 'RUNNING',
      readingProgress: {stage: 'OCR', completedPages: 148, totalPages: 327, updatedAt: iso(42)},
    }),
    // 已完成 TXT（警告已确认 → 展示为成功）
    baseTask(TXT_TASK, '拉模拉样(GL).txt', 'WARN', {
      version: 1, current: 'PUBLICATION', startedAt: iso(20), finishedAt: iso(60), status: 'WARN',
      warning: null,
      information: {format: 'TXT', bytes: 1153433, chapters: 135, fields: ['author'], finishedAt: iso(21)},
      metadata: {selected: false, sources: [], supplements: [], finishedAt: iso(44)},
      content: {versionId: 'v-1', chapters: 135},
      archiveStages: {
        originalTransfer: {status: 'COMPLETED', updatedAt: iso(58)},
        localIndex: {status: 'COMPLETED', updatedAt: iso(59)},
        workMetadata: {status: 'COMPLETED', updatedAt: iso(60)},
      },
      images: {'text-cover': 'KEPT_EXISTING'}, covers: {unreadable: 1, available: 0},
    }),
    // 裁决已确认并排队：resumeQueued=true，仍在等同 Run 的在途任务结束
    { ...baseTask(QUEUED_TASK, '流水过客GL.txt', 'PENDING_ARBITRATION', {
        version: 1, current: 'METADATA', startedAt: iso(30), status: 'PENDING_ARBITRATION',
        information: {format: 'TXT', bytes: 19046, chapters: 2, fields: ['title'], finishedAt: iso(31)},
      }), resumeQueued: true },
    // 仍需用户裁决
    baseTask(WAIT_TASK, '拉模拉样.txt', 'PENDING_ARBITRATION', {
      version: 1, current: 'METADATA', startedAt: iso(32), status: 'PENDING_ARBITRATION',
      information: {format: 'TXT', bytes: 2048, chapters: 3, fields: ['title'], finishedAt: iso(33)},
      waiting: {kind: 'SOURCE', source: 'douban', candidates: 2, reason: 'AUTHOR_CONFLICT'},
    }),
    // 等待派发：已进入运行，尚未开始
    baseTask(DISPATCH_TASK, '清明上河图GL.txt', 'QUEUED', null),
    // 正在归档：原件已到、正在登记目标
    baseTask(ARCHIVE_TASK, '师尊你离我远点.txt', 'RUNNING', {
      version: 1, current: 'PUBLICATION', startedAt: iso(10), status: 'RUNNING',
      information: {format: 'TXT', bytes: 4096, chapters: 9, fields: ['title'], finishedAt: iso(11)},
      metadata: {selected: true, sources: [], supplements: [], finishedAt: iso(20)},
      content: {versionId: 'v-2', chapters: 9},
      archiveStages: {
        originalTransfer: {status: 'COMPLETED', updatedAt: iso(24)},
        localIndex: {status: 'FAILED', error: 'fixture', updatedAt: iso(25)},
      },
    }),
    // 资料写回：三段里最后一段正在进行
    baseTask(WRITEBACK_TASK, '贤妻良妇.txt', 'RUNNING', {
      version: 1, current: 'PUBLICATION', startedAt: iso(5), status: 'RUNNING',
      information: {format: 'TXT', bytes: 8192, chapters: 12, fields: ['title'], finishedAt: iso(6)},
      metadata: {selected: true, sources: [], supplements: [], finishedAt: iso(15)},
      content: {versionId: 'v-3', chapters: 12},
      archiveStages: {
        originalTransfer: {status: 'COMPLETED', updatedAt: iso(18)},
        localIndex: {status: 'COMPLETED', updatedAt: iso(19)},
      },
    }),
  ]
}

interface Flags {
  /** 下一次运行详情/任务列表读取返回 503 */
  failNext?: boolean
}

function install(pg: Page, flags: Flags = {}) {
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname, method = route.request().method()
    const tasks = batchTasks()

    if (path === `/api/pipeline/jobs/${JOB_ID}` && method === 'GET') {
      return json(route, { id: JOB_ID, name: '小说整理', status: 'RUNNING', errorMessage: null,
        inputStorageNodeId: null, inputPathText: '/library', sourceFileAction: 'COPY',
        triggerMode: 'MANUAL', createdAt: iso(0), updatedAt: iso(60) })
    }
    if (path === `/api/pipeline/jobs/${JOB_ID}/runs` && method === 'GET') {
      return json(route, { items: [{ id: RUN_ID, jobId: JOB_ID, status: 'RUNNING', triggerType: 'MANUAL',
        startedAt: iso(0), finishedAt: null, taskCount: tasks.length, plannedTotal: tasks.length + 2,
        taskCounts: {RUNNING: 3, WARN: 1, PENDING_ARBITRATION: 2}, createdAt: iso(0), updatedAt: iso(60) }],
        total: 1, page: 1, size: 20 })
    }
    if (path === `/api/pipeline/runs/${RUN_ID}` && method === 'GET') {
      if (flags.failNext) return json(route, {message: 'fixture down'}, 503)
      return json(route, { id: RUN_ID, jobId: JOB_ID, status: 'RUNNING', triggerType: 'MANUAL',
        startedAt: iso(0), finishedAt: null, taskCount: tasks.length, plannedTotal: tasks.length + 2,
        taskCounts: {RUNNING: 3, WARN: 1, PENDING_ARBITRATION: 2}, createdAt: iso(0), updatedAt: iso(60) })
    }
    if (path === `/api/pipeline/runs/${RUN_ID}/tasks` && method === 'GET') {
      const search = (url.searchParams.get('search') || '').toLowerCase()
      const rows = tasks.filter(t => !search || String(t.filePath).toLowerCase().includes(search))
      return json(route, { items: rows, total: rows.length, page: 1, size: 50, nodeLabels: {} })
    }
    const detail = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/detail$/)
    if (detail && method === 'GET') {
      const task = tasks.find(t => t.id === detail[1])
      if (!task) return json(route, {error: 'Not Found'}, 404)
      return json(route, { task, asset: null, bookDetail: null, creators: [], externalIds: [],
        tags: [], categories: [], versionFiles: [] })
    }
    const neighbors = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/neighbors$/)
    if (neighbors && method === 'GET') return json(route, {previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0})
    const attempts = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/node-attempts$/)
    if (attempts && method === 'GET') return json(route, { items: [], total: 0, page: 1, size: 100 })
    return json(route, {})
  })
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('一批里长 PDF、已完成 TXT、裁决排队同屏且各按真实数据区分', async ({ page }) => {
  install(page)
  await page.goto(`/workshop/pipeline/jobs/${JOB_ID}?runId=${RUN_ID}`)
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(7, { timeout: 25000 })

  const row = (name: string) => page.locator('.rt-panel .rt-tr').filter({ hasText: name })
  const activity = (name: string) => row(name).getByTestId('task-progress-activity')
  const need = (name: string) => row(name).getByTestId('task-progress-need')

  // 长 PDF：有扫描页数就用页数说话
  await expect(activity('轻舔丝绒.pdf')).toHaveText('正在识别扫描页：已识别 148 / 327 页')
  await expect(row('轻舔丝绒.pdf').getByTestId('task-progress-pages')).toContainText('148 / 327 页')
  await expect(need('轻舔丝绒.pdf')).toHaveText('无需操作')

  // 已完成 TXT：只说已完成，不再重复四个阶段
  await expect(activity('拉模拉样(GL).txt')).toHaveText('处理已完成')
  await expect(row('拉模拉样(GL).txt').getByTestId('task-progress-steps')).toHaveCount(0)
  await expect(need('拉模拉样(GL).txt')).toHaveText('无需操作')

  // 裁决后排队：沿用自动续跑语义
  await expect(row('流水过客GL.txt').getByTestId('task-progress-resume-queued')).toContainText('决定已保存')
  await expect(activity('流水过客GL.txt')).toHaveText('决定已确认，等待续跑')
  await expect(need('流水过客GL.txt')).toHaveText('无需操作')

  // 仍需裁决：明确要用户处理
  await expect(activity('拉模拉样.txt')).toHaveText('等待你确认后才能继续')
  await expect(need('拉模拉样.txt')).toHaveText('需要你处理')

  // 等待派发
  await expect(activity('清明上河图GL.txt')).toHaveText('等待派发：已进入本次运行，还没有开始处理')

  // 归档中断 vs 正在写回：两种归档状态分开
  await expect(activity('师尊你离我远点.txt')).toHaveText('归档中断，等待你决定后继续')
  await expect(activity('贤妻良妇.txt')).toHaveText('正在核验并写回作品资料')

  await page.screenshot({ path: '/tmp/cms-progress-batch-1440.png', fullPage: false })
})

test('详情页把当前阶段、页数和阶段耗时放在一处，且不拿更新时间冒充耗时', async ({ page }) => {
  install(page)
  await page.goto(`/workshop/pipeline/tasks/${PDF_TASK}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  const card = page.getByTestId('task-progress-card')
  await expect(card).toBeVisible({ timeout: 20000 })
  await expect(card.getByTestId('task-progress-activity')).toHaveText('正在识别扫描页：已识别 148 / 327 页')
  await expect(card.getByTestId('task-progress-pages')).toContainText('148 / 327 页')

  // 读取阶段有后端真实起止时间才显示阶段用时
  const readStep = card.locator('[data-stage="READ"]')
  await expect(readStep).toHaveAttribute('data-state', 'active')
  await expect(readStep.getByTestId('task-progress-stage-elapsed')).toHaveCount(0)

  // 已完成 TXT：三个阶段都有真实时间，阶段用时出现
  await page.goto(`/workshop/pipeline/tasks/${TXT_TASK}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  const txtCard = page.getByTestId('task-progress-card')
  await expect(txtCard.getByTestId('task-progress-activity')).toHaveText('处理已完成')
  await expect(txtCard.locator('[data-stage="READ"]')).toHaveAttribute('data-state', 'done')
  await expect(txtCard.locator('[data-stage="ARCHIVE"]')).toHaveAttribute('data-state', 'done')

  // 排队任务在详情页也认得出
  await page.goto(`/workshop/pipeline/tasks/${QUEUED_TASK}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  const queuedCard = page.getByTestId('task-progress-card')
  await expect(queuedCard.getByTestId('task-progress-resume-queued')).toBeVisible()
  await page.screenshot({ path: '/tmp/cms-progress-detail-1440.png', fullPage: false })
})

test('后台刷新时进度面板仍稳定，筛选与滚动位置保留', async ({ page }) => {
  const flags: Flags = {}
  install(page, flags)
  await page.goto(`/workshop/pipeline/jobs/${JOB_ID}?runId=${RUN_ID}`)
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(7, { timeout: 25000 })

  await page.locator('.rt-panel').getByRole('textbox').fill('轻舔丝绒')
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(1)
  await page.evaluate(() => { const el = document.querySelector('.jd-page'); if (el) el.scrollTop = 220 })
  await page.waitForTimeout(200)
  const beforeScroll = await page.evaluate(() => document.querySelector('.jd-page')?.scrollTop ?? 0)

  // 跨过一轮 5 秒轮询并让其中一次失败：已有进度与筛选都应原地保留
  flags.failNext = true
  let missing = 0
  for (let i = 0; i < 70; i++) {
    if (!await page.evaluate(() => Boolean(document.querySelector('[data-testid="task-progress-activity"]')))) missing++
    await page.waitForTimeout(120)
  }
  expect(missing, '后台刷新期间进度行不应消失').toBe(0)
  await expect(page.locator('.rt-panel').getByRole('textbox')).toHaveValue('轻舔丝绒')
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(1)
  expect(await page.evaluate(() => document.querySelector('.jd-page')?.scrollTop ?? 0)).toBe(beforeScroll)
})

test('390px 下进度文案可读且不横向溢出', async ({ page }) => {
  install(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto(`/workshop/pipeline/jobs/${JOB_ID}?runId=${RUN_ID}`)
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(7, { timeout: 25000 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)

  const row = page.locator('.rt-panel .rt-tr').filter({ hasText: '轻舔丝绒.pdf' })
  await expect(row.getByTestId('task-progress-activity')).toContainText('148 / 327 页')
  expect(await page.locator('.rt-panel').evaluate(el => el.scrollWidth <= el.clientWidth + 2)).toBe(true)

  await page.goto(`/workshop/pipeline/tasks/${PDF_TASK}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  const card = page.getByTestId('task-progress-card')
  await expect(card).toBeVisible({ timeout: 20000 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  // 窄屏阶段改为纵向排列，仍能看到当前阶段
  await expect(card.locator('[data-stage="READ"]')).toHaveAttribute('data-state', 'active')
  await page.screenshot({ path: '/tmp/cms-progress-390.png', fullPage: true })
})
