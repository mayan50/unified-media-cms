/**
 * 任务详情重试跟进（2026-12-01）
 *
 * 后端受理重试是异步派发：第一次重读常常仍是上一次的 FAILED。页面必须以
 * 「本次尝试是否已经出现在数据里」为准，而不是拿当次读到的状态下结论。
 *
 * 三种情形：
 *  1) 慢启动后成功：受理后旧 FAILED 持续一段时间，随后变 RUNNING → SUCCESS；
 *  2) 这次确实再次失败：尝试编号前进、仍 FAILED，按本次结果报错；
 *  3) 切走后旧响应迟到：轮询响应晚到不得覆盖已切换的页面/任务。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const JOB_ID = '412776f0-0e34-44fb-9348-9eaaee5cbb01'
const RUN_ID = '66aed586-dcfd-4ec3-b019-936a1c5cd6e3'
const TASK_ID = '83304db7-483d-4933-a02a-b46c21053953'
const OTHER_TASK = 'a0caa5f9-7628-4853-b086-68ed04c90478'

const OLD_ERROR = '上次失败：连接超时'
const NEW_ERROR = '这次失败：目标位置写入被拒绝'

interface Plan {
  /** 重试受理后，旧 FAILED 还能持续多久（慢启动） */
  staleMs: number
  /** 本次尝试最终结果 */
  outcome: 'SUCCESS' | 'FAILED'
  /** 重试后尝试编号 */
  nextAttempt: number
}

function install(pg: Page, plan: Plan) {
  let retryAt = 0
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

  const detail = (started: boolean, finished: boolean) => ({
    task: {
      id: TASK_ID, jobId: JOB_ID, runId: RUN_ID, filePath: '/library/轻舔丝绒.pdf',
      displayFileName: '轻舔丝绒.pdf', assetId: null,
      status: !started ? 'FAILED' : finished ? plan.outcome : 'RUNNING',
      scrapeStatus: null, lastCompletedNode: null,
      errorMessage: !started ? OLD_ERROR : finished && plan.outcome === 'FAILED' ? NEW_ERROR : null,
      currentAttemptNo: started ? plan.nextAttempt : 1,
      createdAt: '2026-11-30T13:00:00Z', updatedAt: '2026-11-30T13:10:00Z',
      organizationOutcome: { version: 1, current: 'INFORMATION', startedAt: '2026-11-30T13:00:00Z' },
    },
    nodeLogs: [],
  })

  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname, method = route.request().method()

    if (path === `/api/pipeline/tasks/${OTHER_TASK}/detail`) {
      const other = detail(false, false)
      return json(route, { ...other, task: { ...other.task, id: OTHER_TASK, displayFileName: '生活这码事儿.txt' } })
    }
    if (path === `/api/pipeline/tasks/${TASK_ID}/detail`) {
      const elapsed = retryAt ? Date.now() - retryAt : 0
      const started = elapsed > plan.staleMs
      return json(route, detail(started, plan.outcome === 'FAILED' || elapsed > plan.staleMs + 2500))
    }
    if (path.endsWith('/retry') && method === 'POST') {
      retryAt = Date.now()
      return json(route, { taskId: TASK_ID, status: 'RETRYING' })
    }
    if (path.endsWith('/neighbors')) {
      return json(route, { previous: null, next: { id: OTHER_TASK, filePath: '/library/生活这码事儿.txt', status: 'FAILED', displayFileName: '生活这码事儿.txt' },
        previousPending: null, nextPending: null, remainingPendingCount: 0 })
    }
    if (path.endsWith('/node-attempts')) return json(route, { items: [], total: 0, page: 1, size: 100 })
    if (path === `/api/pipeline/jobs/${JOB_ID}`) {
      return json(route, { id: JOB_ID, name: '小说整理', status: 'FAILED', errorMessage: null,
        inputStorageNodeId: null, inputPathText: '/library', sourceFileAction: 'COPY',
        triggerMode: 'MANUAL', createdAt: '2026-11-30T13:00:00Z', updatedAt: '2026-11-30T13:10:00Z' })
    }
    return json(route, {})
  })
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', s => s.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('重试已受理但首读仍是旧 FAILED：继续跟进，慢启动后成功，不报旧错误', async ({ page }) => {
  install(page, { staleMs: 6000, outcome: 'SUCCESS', nextAttempt: 2 })
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  const badge = page.getByTestId('task-status-badge')
  await expect(badge).toHaveText('失败', { timeout: 20000 })
  await expect(page.getByTestId('task-orphan-error')).toContainText(OLD_ERROR)

  await page.getByRole('button', { name: '重试', exact: true }).click()

  // 跟进态：状态显示已提交，旧错误与失败环节暂时撤下
  await expect(page.getByTestId('task-retry-following')).toBeVisible({ timeout: 10000 })
  await expect(badge).toHaveText('已提交')
  await expect(page.getByTestId('task-orphan-error')).toHaveCount(0)
  await expect(page.getByTestId('task-failure-stage')).toHaveCount(0)
  await expect(page.locator('body')).not.toContainText(OLD_ERROR)

  // 本次尝试开始后自动更新
  await expect(badge).toHaveText('执行中', { timeout: 15000 })
  await expect(page.getByTestId('task-retry-following')).toHaveCount(0)
  await expect(badge).toHaveText('成功', { timeout: 10000 })
  await page.screenshot({ path: '/tmp/cms-retry-following-1440.png', fullPage: false })
})

test('这次确实再次失败：按本次尝试结果报错，不误报旧错误', async ({ page }) => {
  install(page, { staleMs: 3000, outcome: 'FAILED', nextAttempt: 2 })
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  await expect(page.getByTestId('task-status-badge')).toHaveText('失败', { timeout: 20000 })
  await page.getByRole('button', { name: '重试', exact: true }).click()

  await expect(page.getByTestId('task-retry-following')).toBeVisible({ timeout: 10000 })
  // 编号前进后才算本次尝试：随后仍失败，显示的是本次原因
  await expect(page.getByTestId('task-retry-following')).toHaveCount(0, { timeout: 20000 })
  await expect(page.getByTestId('task-status-badge')).toHaveText('失败')
  await expect(page.locator('body')).toContainText(NEW_ERROR)
  await expect(page.locator('.v-snackbar').getByText(NEW_ERROR, { exact: true })).toBeVisible()
  await expect(page.locator('body')).not.toContainText(OLD_ERROR)
})

test('切到同一页面的下一条任务，不继承前一条的重试跟进状态', async ({ page }) => {
  install(page, { staleMs: 8000, outcome: 'SUCCESS', nextAttempt: 2 })
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  await expect(page.getByTestId('task-status-badge')).toHaveText('失败', { timeout: 20000 })
  let releaseOldDetail!: () => void
  const oldDetailGate = new Promise<void>(resolve => { releaseOldDetail = resolve })
  const oldDetailPath = `/api/pipeline/tasks/${TASK_ID}/detail`
  const oldDetailRequest = page.waitForRequest(url => new URL(url.url()).pathname === oldDetailPath)
  await page.route(url => url.pathname === oldDetailPath, async route => {
    await oldDetailGate
    await route.fallback()
  })
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.getByTestId('task-retry-following')).toBeVisible({ timeout: 10000 })
  await oldDetailRequest
  await page.getByRole('button', { name: '生活这码事儿.txt' }).click()
  await expect(page).toHaveURL(new RegExp(OTHER_TASK))
  const oldDetailResponse = page.waitForResponse(url => new URL(url.url()).pathname === oldDetailPath)
  releaseOldDetail()
  await (await oldDetailResponse).finished()
  await expect(page.getByTestId('task-status-badge')).toHaveText('失败')
  await expect(page.getByTestId('task-retry-following')).toHaveCount(0)
})

test('390px：跟进提示与状态可读且不横向溢出', async ({ page }) => {
  install(page, { staleMs: 8000, outcome: 'SUCCESS', nextAttempt: 2 })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto(`/workshop/pipeline/tasks/${TASK_ID}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  await expect(page.getByTestId('task-status-badge')).toHaveText('失败', { timeout: 20000 })
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.getByTestId('task-retry-following')).toBeVisible({ timeout: 10000 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  await page.screenshot({ path: '/tmp/cms-retry-following-390.png', fullPage: false })
})
