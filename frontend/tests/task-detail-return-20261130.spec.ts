/**
 * 任务详情返回入口与「记录确实不存在」（2026-11-30 第三项）
 *
 * 1) 原来并列的返回箭头和「返回运行」是同一个动作，现收成一个写明去向的入口；
 * 2) 有效任务回到原运行，并保留该运行的筛选、页码与滚动位置；
 * 3) 记录真实 404 给中文说明和「返回整理记录」，不再跳回可能已失效的运行；
 * 4) 不自动跳去另一条同名任务。
 *
 * 全部使用 page.route() 模拟后端；用旧链接 73169eed-d1ab-4aaa-ba74-82bdc49d4506 复现 404。
 */
import { test, expect, type Page, type Route } from '@playwright/test'

const JOB_ID = '412776f0-0e34-44fb-9348-9eaaee5cbb01'
const RUN_ID = '66aed586-dcfd-4ec3-b019-936a1c5cd6e3'
const OLD_LINK = '73169eed-d1ab-4aaa-ba74-82bdc49d4506'
const TASK_SAME_NAME = '83304db7-483d-4933-a02a-b46c21053953'

function iso(minutes: number) {
  return new Date(Date.UTC(2026, 10, 30, 6, 0, 0) + minutes * 60000).toISOString().replace('Z', '')
}

function taskRow(id: string, name: string, status: string) {
  return {
    id, jobId: JOB_ID, runId: RUN_ID, filePath: `/library/${name}`, displayFileName: name,
    assetId: null, status, scrapeStatus: null, lastCompletedNode: null, errorMessage: null,
    createdAt: iso(1), updatedAt: iso(2),
  }
}

interface Flags {
  /** 记录本身返回 404（旧链接） */
  taskMissing: boolean
  /** 所属批次也返回 404（原运行已不存在） */
  jobMissing: boolean
}

function install(pg: Page, flags: Flags) {
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

  pg.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname
    const method = route.request().method()

    const detail = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/detail$/)
    if (detail && method === 'GET') {
      if (flags.taskMissing || detail[1] === OLD_LINK) {
        return json(route, { error: 'Not Found', message: `PipelineTask not found: ${detail[1]}` }, 404)
      }
      return json(route, {
        task: { ...taskRow(TASK_SAME_NAME, '同名书.txt', 'SUCCESS'), resultSummary: { title: '同名书', fileName: '同名书.txt' } },
        asset: null, bookDetail: null, creators: [], externalIds: [], tags: [], categories: [], versionFiles: [],
      })
    }
    const neighbors = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/neighbors$/)
    if (neighbors && method === 'GET') {
      return json(route, { previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0 })
    }
    const attempts = path.match(/^\/api\/pipeline\/tasks\/([^/]+)\/node-attempts$/)
    if (attempts && method === 'GET') return json(route, { items: [], total: 0, page: 1, size: 100 })

    if (path === `/api/pipeline/jobs/${JOB_ID}` && method === 'GET') {
      if (flags.jobMissing) return json(route, { error: 'Not Found', message: 'PipelineJob not found' }, 404)
      return json(route, { id: JOB_ID, name: '小说整理', status: 'WARN', errorMessage: null,
        inputStorageNodeId: null, inputPathText: '/library/', sourceFileAction: 'COPY',
        triggerMode: 'MANUAL', createdAt: iso(0), updatedAt: iso(10) })
    }
    if (path === `/api/pipeline/runs/${RUN_ID}` && method === 'GET') {
      return json(route, { id: RUN_ID, jobId: JOB_ID, status: 'WARN', triggerType: 'MANUAL',
        startedAt: iso(0), finishedAt: iso(20), errorMessage: null, taskCount: 1, plannedTotal: 1,
        taskCounts: { SUCCESS: 1 }, createdAt: iso(0), updatedAt: iso(20) })
    }
    if (path === `/api/pipeline/jobs/${JOB_ID}/runs` && method === 'GET') {
      return json(route, { items: [{ id: RUN_ID, jobId: JOB_ID, status: 'WARN', triggerType: 'MANUAL',
        startedAt: iso(0), finishedAt: iso(20), taskCount: 1, createdAt: iso(0), updatedAt: iso(20) }], total: 1, page: 1, size: 20 })
    }
    const runTasks = path.match(/^\/api\/pipeline\/runs\/([^/]+)\/tasks$/)
    if (runTasks && method === 'GET') {
      const search = (url.searchParams.get('search') || '').toLowerCase()
      // 30 条用来验证滚动位置恢复；其中一条与旧链接同名，用来验证不会自动跳转。
      const rows = [taskRow(TASK_SAME_NAME, '同名书.txt', 'SUCCESS'),
        ...Array.from({ length: 30 }, (_, i) => taskRow(`t-${i}`, `书${i}.txt`, 'SUCCESS'))]
        .filter(r => !search || r.filePath.toLowerCase().includes(search))
      return json(route, { items: rows, total: rows.length, page: 1, size: 50, nodeLabels: {} })
    }
    if (path === '/api/pipeline/tasks' && method === 'GET') return json(route, { items: [], total: 0, page: 1, size: 20 })
    return json(route, {})
  })
}

test.beforeEach(async ({ page }) => {
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
})

test('旧链接 404：中文说明 + 返回整理记录，不跳到已失效的运行', async ({ page }) => {
  install(page, { taskMissing: false, jobMissing: true })
  await page.goto(`/workshop/pipeline/tasks/${OLD_LINK}?jobId=${JOB_ID}&runId=${RUN_ID}`)

  const notFound = page.getByTestId('task-not-found')
  await expect(notFound).toBeVisible({ timeout: 20000 })
  // 中文说明，不显示服务端原始英文串
  await expect(notFound).toContainText('这条处理记录不存在')
  await expect(notFound).toContainText(OLD_LINK)
  await expect(notFound).not.toContainText('PipelineTask not found')

  // 主出口是「返回整理记录」，且不会把「返回运行」列在前面
  const primary = page.getByTestId('task-not-found-back')
  await expect(primary).toContainText('返回整理记录')
  await primary.click()
  await expect(page).toHaveURL(/\/workshop\/pipeline\/jobs(\?|$)/)
})

test('有效任务只保留一个返回入口，写明去向并回到原运行位置', async ({ page }) => {
  install(page, { taskMissing: false, jobMissing: false })
  await page.goto(`/workshop/pipeline/jobs/${JOB_ID}?runId=${RUN_ID}`)
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(31, { timeout: 20000 })

  // 滚到列表中段，随后进入任务详情
  await page.evaluate(() => { const el = document.querySelector('.jd-page'); if (el) el.scrollTop = 400 })
  await page.waitForTimeout(200)
  const before = await page.evaluate(() => document.querySelector('.jd-page')?.scrollTop ?? 0)
  expect(before).toBeGreaterThan(100)
  await page.locator('.rt-panel .rt-link').nth(3).click()
  await expect(page).toHaveURL(/\/pipeline\/tasks\//)

  // 只有一个返回入口，且文字写明去向
  const back = page.getByTestId('task-back')
  await expect(back).toHaveCount(1)
  await expect(back).toContainText('返回运行')
  await expect(back).toContainText('小说整理')
  await expect(page.locator('.breadcrumb-back-btn')).toHaveCount(0)

  await back.click()
  await expect(page).toHaveURL(new RegExp(`runId=${RUN_ID}`))
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(31)
  // 回到原位置，而不是跳回顶部
  await expect.poll(() => page.evaluate(() => document.querySelector('.jd-page')?.scrollTop ?? 0)).toBeGreaterThanOrEqual(before - 2)

  // 筛选同样保留：输入后列表收窄，返回后仍是同一条筛选
  await page.locator('.rt-panel').getByRole('textbox').fill('同名')
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(1)
  await page.locator('.rt-panel .rt-link').first().click()
  await expect(page).toHaveURL(/\/pipeline\/tasks\//)
  await page.getByTestId('task-back').click()
  await expect(page).toHaveURL(new RegExp(`runId=${RUN_ID}`))
  await expect(page.locator('.rt-panel').getByRole('textbox')).toHaveValue('同名')
  await expect(page.locator('.rt-panel .rt-tr')).toHaveCount(1)
  await page.screenshot({ path: '/tmp/cms-task-back-single.png' })
})

test('记录不存在时不自动打开同名任务', async ({ page }) => {
  install(page, { taskMissing: false, jobMissing: false })
  await page.goto(`/workshop/pipeline/tasks/${OLD_LINK}?jobId=${JOB_ID}&runId=${RUN_ID}`)
  await expect(page.getByTestId('task-not-found')).toBeVisible({ timeout: 20000 })
  // 仍停在原 URL，没有跳到同名任务 83304db7…
  expect(page.url()).toContain(OLD_LINK)
  expect(page.url()).not.toContain(TASK_SAME_NAME)
  await page.waitForTimeout(1200)
  expect(page.url()).toContain(OLD_LINK)
})

test('390px：404 说明与返回入口不横向溢出', async ({ page }) => {
  install(page, { taskMissing: false, jobMissing: false })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto(`/workshop/pipeline/tasks/${OLD_LINK}`)
  await expect(page.getByTestId('task-not-found')).toBeVisible({ timeout: 20000 })
  await expect(page.getByTestId('task-not-found-back')).toContainText('返回整理记录')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  await page.screenshot({ path: '/tmp/cms-task-404-390.png' })
})
