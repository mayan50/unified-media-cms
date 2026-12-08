/**
 * 运行详情后台刷新（2026-11-30 第四项）
 *
 * 目标：5 秒兜底轮询、WS 事件与重连都不得把左栏「运行概览 + 运行历史」摘掉再加回。
 * 已有统计、滚动位置、文件筛选/页码、诊断展开和运行选择必须原地保留；
 * 三种真实故障分别复验：
 *  1) 暂缓第二次响应（迟到响应）：旧运行结果不得覆盖已切换的新运行；
 *  2) 临时 503：已有内容保留，只多一条可重试提示，恢复后提示消失；
 *  3) 快速切换运行：连续切换后只显示最后选中的运行，迟到响应不回写。
 *
 * 全部使用 page.route() 模拟后端，不需要真实后端。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const JOB_ID = '11111111-1111-1111-1111-111111111111'
const RUN_ACTIVE = '22222222-2222-2222-2222-222222222222'
const RUN_OTHER = '33333333-3333-3333-3333-333333333333'
const TASK_A = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa'
const TASK_B = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb'

function iso(offsetMinutes: number): string {
  return new Date(Date.UTC(2026, 10, 30, 6, 0, 0) + offsetMinutes * 60000).toISOString()
}

function run(id: string, overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id, jobId: JOB_ID, status: 'RUNNING', triggerType: 'MANUAL',
    inputPathSnapshot: '/library/', sourceFileActionSnapshot: 'COPY',
    startedAt: iso(0), finishedAt: null, errorMessage: null, statusMessage: null,
    taskCount: 2, plannedTotal: 4, createdAt: iso(0), updatedAt: iso(1),
    taskCounts: { SUCCESS: 1, RUNNING: 1 },
    ...overrides,
  }
}

function task(id: string, runId: string, name: string, status: string): Record<string, unknown> {
  return {
    id, jobId: JOB_ID, runId, filePath: `/library/${name}`, displayFileName: name,
    assetId: null, status, scrapeStatus: null, lastCompletedNode: 'ArchiveNode',
    errorMessage: null, createdAt: iso(1), updatedAt: iso(2),
  }
}

type Phase = 'steady' | 'slow' | 'fail' | 'detail-fail'

interface Harness {
  /** 当前阶段：steady=正常，slow=下一次详情响应暂缓，fail=详情/列表返回 503 */
  phase: Phase
  /** slow 阶段的响应延迟毫秒数 */
  delayMs: number
  runs: Record<string, unknown>[]
  tasks: Record<string, unknown>[]
  detailReads: string[]
  releaseSlow?: () => void
}

function install(pg: Page, state: Harness) {
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

  // 只拦真正的后端路径：Vite dev 会把 /src/api/*.ts 也当成请求路径，**/api/** 会误伤模块加载。
  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    const method = route.request().method()
    if (path === `/api/pipeline/jobs/${JOB_ID}` && method === 'GET') {
      return json(route, { id: JOB_ID, name: 'E2E 刷新批次', status: 'RUNNING', errorMessage: null,
        inputStorageNodeId: null, inputPathText: '/library/', sourceFileAction: 'COPY',
        triggerMode: 'MANUAL', createdAt: iso(0), updatedAt: iso(10) })
    }
    if (path === `/api/pipeline/jobs/${JOB_ID}/runs` && method === 'GET') {
      return json(route, { items: state.runs, total: state.runs.length, page: 1, size: 20 })
    }
    const detail = path.match(/^\/api\/pipeline\/runs\/([^/]+)$/)
    if (detail && method === 'GET') {
      const id = detail[1]!
      state.detailReads.push(id)
      const found = state.runs.find(r => r.id === id)
      if (!found) return json(route, { error: 'Not Found' }, 404)
      if (state.phase === 'fail' || state.phase === 'detail-fail') return json(route, { message: 'fixture down' }, 503)
      if (state.phase === 'slow') {
        state.phase = 'steady'
        await new Promise<void>(resolve => { state.releaseSlow = resolve })
      }
      return json(route, found)
    }
    const tasksOf = path.match(/^\/api\/pipeline\/runs\/([^/]+)\/tasks$/)
    if (tasksOf && method === 'GET') {
      const id = tasksOf[1]!
      if (state.phase === 'fail') return json(route, { message: 'fixture down' }, 503)
      if (state.phase === 'detail-fail') await new Promise(resolve => setTimeout(resolve, 300))
      const search = (url.searchParams.get('search') || '').toLowerCase()
      const items = state.tasks.filter(t => t.runId === id
        && (!search || String(t.filePath).toLowerCase().includes(search)))
      return json(route, { items, total: items.length, page: 1, size: 50,
        nodeLabels: { ArchiveNode: '归档写入' } })
    }
    return json(route, {})
  })
}

async function openRun(pg: Page, runId: string) {
  await pg.goto(`/workshop/pipeline/jobs/${JOB_ID}?runId=${runId}`)
  await pg.waitForSelector('.ro-status', { timeout: 20000 })
  await pg.waitForSelector('.rt-panel .rt-tr', { timeout: 20000 })
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('5 秒轮询不摘左栏统计，保留滚动、筛选与诊断展开', async ({ page }) => {
  const state: Harness = {
    phase: 'steady', delayMs: 0,
    runs: [run(RUN_ACTIVE), run(RUN_OTHER, { status: 'SUCCESS', finishedAt: iso(5), taskCounts: { SUCCESS: 2 } })],
    tasks: [task(TASK_A, RUN_ACTIVE, '书A.txt', 'RUNNING'), task(TASK_B, RUN_ACTIVE, '书B.txt', 'SUCCESS')],
    detailReads: [],
  }
  install(page, state)
  await openRun(page, RUN_ACTIVE)

  // 左栏概览与统计先就位
  await expect(page.locator('.ro-status')).toContainText('执行中')
  await expect(page.locator('.outcome-summary')).toBeVisible()
  await page.getByTestId('job-diagnostics').locator('summary').click()
  await expect(page.getByTestId('job-diagnostics')).toHaveAttribute('open', '')
  await page.locator('.rt-panel').getByRole('textbox').fill('书A')
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(1)
  await page.evaluate(() => { const el = document.querySelector('.jd-page'); if (el) el.scrollTop = 260 })
  const beforeScroll = await page.evaluate(() => document.querySelector('.jd-page')?.scrollTop ?? 0)
  expect(beforeScroll).toBeGreaterThan(0)
  const readsBefore = state.detailReads.length

  // 跨过两次轮询，期间连续采样：概览状态行与统计不得消失
  let missing = 0
  for (let i = 0; i < 90; i++) {
    const has = await page.evaluate(() => Boolean(document.querySelector('.ro-status')))
    if (!has) missing++
    await page.waitForTimeout(120)
  }
  expect(missing, '轮询期间左栏统计不应被卸载').toBe(0)
  expect(state.detailReads.length).toBeGreaterThanOrEqual(readsBefore + 1)
  await expect(page.locator('.rt-panel').getByRole('textbox')).toHaveValue('书A')
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(1)
  await expect(page.getByTestId('job-diagnostics')).toHaveAttribute('open', '')
  expect(await page.evaluate(() => document.querySelector('.jd-page')?.scrollTop ?? 0)).toBe(beforeScroll)
  await page.screenshot({ path: '/tmp/cms-job-refresh-poll.png' })
})

test('临时 503 保留已有统计，只多一条可重试提示，恢复后提示消失', async ({ page }) => {
  const state: Harness = {
    phase: 'steady', delayMs: 0,
    runs: [run(RUN_ACTIVE)],
    tasks: [task(TASK_A, RUN_ACTIVE, '书A.txt', 'RUNNING')],
    detailReads: [],
  }
  install(page, state)
  await openRun(page, RUN_ACTIVE)
  await expect(page.locator('.outcome-summary')).toBeVisible()

  state.phase = 'fail'
  const notice = page.getByTestId('run-overview-background-error')
  await expect(notice).toBeVisible({ timeout: 12000 })
  // 已有内容仍在：状态行、统计、文件列表都没有被错误条替换
  await expect(page.locator('.ro-status')).toBeVisible()
  await expect(page.locator('.outcome-summary')).toBeVisible()
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(1)
  await expect(page.getByTestId('run-overview-error')).toHaveCount(0)
  await expect(page.getByTestId('run-tasks-error')).toHaveCount(0)
  await page.screenshot({ path: '/tmp/cms-job-refresh-503.png' })

  state.phase = 'steady'
  await page.getByTestId('run-overview-background-retry').click()
  await expect(notice).toHaveCount(0)
  await expect(page.locator('.ro-status')).toBeVisible()
})

test('同轮文件列表请求成功不会清掉详情失败的提示', async ({ page }) => {
  const state: Harness = {
    phase: 'steady', delayMs: 0, runs: [run(RUN_ACTIVE)],
    tasks: [task(TASK_A, RUN_ACTIVE, '书A.txt', 'RUNNING')], detailReads: [],
  }
  install(page, state)
  await openRun(page, RUN_ACTIVE)
  state.phase = 'detail-fail'
  state.tasks = [task(TASK_A, RUN_ACTIVE, '已刷新.txt', 'RUNNING')]
  await expect(page.locator('.rt-panel')).toContainText('已刷新.txt', {timeout: 12000})
  await expect(page.getByTestId('run-overview-background-error')).toContainText('HTTP 503')
  await expect(page.locator('.outcome-summary')).toBeVisible()
  state.phase = 'steady'
  await page.getByTestId('run-overview-background-retry').click()
  await expect(page.getByTestId('run-overview-background-error')).toHaveCount(0)
})

test('暂缓的第二次响应不覆盖已切换的运行', async ({ page }) => {
  const state: Harness = {
    phase: 'steady', delayMs: 0,
    runs: [run(RUN_ACTIVE), run(RUN_OTHER, { status: 'SUCCESS', finishedAt: iso(5), taskCounts: { SUCCESS: 2 } })],
    tasks: [task(TASK_A, RUN_ACTIVE, '书A.txt', 'RUNNING'), task(TASK_B, RUN_OTHER, '书B.txt', 'SUCCESS')],
    detailReads: [],
  }
  install(page, state)
  await openRun(page, RUN_ACTIVE)

  // 下一轮详情响应挂起
  state.phase = 'slow'
  await expect.poll(() => state.releaseSlow !== undefined, { timeout: 12000 }).toBe(true)
  const detailReads = state.detailReads.length
  await page.waitForTimeout(5200)
  expect(state.detailReads).toHaveLength(detailReads)

  // 挂起期间切到另一条运行（它自己的响应正常返回）
  await page.locator('.rh-item').filter({ hasText: '成功' }).click()
  await expect(page).toHaveURL(new RegExp(`runId=${RUN_OTHER}`))
  await expect(page.locator('.ro-status')).toContainText('成功')
  await expect(page.locator('.rt-panel')).toContainText('书B.txt')

  // 放行迟到响应：不得把页面换回旧运行
  state.releaseSlow?.()
  await page.waitForTimeout(1200)
  await expect(page.locator('.ro-status')).toContainText('成功')
  await expect(page.locator('.rt-panel')).toContainText('书B.txt')
  await expect(page.locator('.rt-panel')).not.toContainText('书A.txt')
  expect(new URL(page.url()).searchParams.get('runId')).toBe(RUN_OTHER)
  await page.screenshot({ path: '/tmp/cms-job-refresh-late.png' })
})

test('快速切换运行只显示最后选中的一条，迟到响应不回写', async ({ page }) => {
  const third = '44444444-4444-4444-4444-444444444444'
  const state: Harness = {
    phase: 'steady', delayMs: 0,
    runs: [
      run(RUN_ACTIVE),
      run(RUN_OTHER, { status: 'SUCCESS', finishedAt: iso(5), taskCounts: { SUCCESS: 2 } }),
      run(third, { status: 'WARN', finishedAt: iso(8), taskCounts: { WARN: 1 } }),
    ],
    tasks: [
      task(TASK_A, RUN_ACTIVE, '书A.txt', 'RUNNING'),
      task(TASK_B, RUN_OTHER, '书B.txt', 'SUCCESS'),
      task('cccccccc-cccc-cccc-cccc-cccccccccccc', third, '书C.txt', 'WARN'),
    ],
    detailReads: [],
  }
  install(page, state)
  await openRun(page, RUN_ACTIVE)

  // 连续快速切换：最后停在 third
  await page.locator('.rh-item').filter({ hasText: '成功' }).click()
  await page.locator('.rh-item').filter({ hasText: '警告' }).click()
  await expect(page).toHaveURL(new RegExp(`runId=${third}`))
  await expect(page.locator('.ro-status')).toContainText('警告')
  await expect(page.locator('.rt-panel')).toContainText('书C.txt')

  // 再跨一轮轮询：仍停在同一运行，没有回写到前一条
  await page.waitForTimeout(6000)
  await expect(page.locator('.ro-status')).toContainText('警告')
  await expect(page.locator('.rt-panel')).toContainText('书C.txt')
  await expect(page.locator('.rt-panel')).not.toContainText('书A.txt')
  expect(new URL(page.url()).searchParams.get('runId')).toBe(third)
  await page.screenshot({ path: '/tmp/cms-job-refresh-switch.png' })
})

test('390px 下后台刷新同样不摘统计，且不横向溢出', async ({ page }) => {
  const state: Harness = {
    phase: 'steady', delayMs: 0,
    runs: [run(RUN_ACTIVE)],
    tasks: [task(TASK_A, RUN_ACTIVE, '书A.txt', 'RUNNING')],
    detailReads: [],
  }
  install(page, state)
  await page.setViewportSize({ width: 390, height: 844 })
  await openRun(page, RUN_ACTIVE)
  const readsBefore = state.detailReads.length
  let missing = 0
  for (let i = 0; i < 50; i++) {
    if (!await page.evaluate(() => Boolean(document.querySelector('.ro-status')))) missing++
    await page.waitForTimeout(120)
  }
  expect(missing).toBe(0)
  expect(state.detailReads.length).toBeGreaterThanOrEqual(readsBefore)
  expect(await page.locator('.jd-page').evaluate(el => el.scrollWidth <= el.clientWidth + 2)).toBe(true)
  await page.screenshot({ path: '/tmp/cms-job-refresh-390.png' })
})
