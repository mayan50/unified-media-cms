/**
 * B06 通知与状态更新：文件名/书名 + 事件 + 直达入口，批量合并，断线重连补读。
 * 用 Playwright 的 WebSocket 路由模拟 STOMP，不依赖真实后端与真实任务。
 */
import {test, expect, type Page, type Route} from '@playwright/test'

const json = (route: Route, body: unknown, status = 200) => route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})
const iso = (min = 0) => new Date(Date.UTC(2026, 10, 30, 9, min)).toISOString()

interface Stomp { ready: () => Promise<void>; send: (event: Record<string, unknown>) => void; close: () => void }

/** 接受 STOMP CONNECT 并回复 CONNECTED，之后可推送任意全局事件。 */
async function mockStomp(page: Page): Promise<{current: () => Stomp | null; connections: () => number}> {
  let socket: any = null
  let connections = 0
  let sequence = 0
  const subscriptions = new Map<string, string>()
  const ready = async () => {
    // 等客户端完成 SUBSCRIBE，避免 MESSAGE 因缺少 subscription id 被丢弃。
    for (let i = 0; i < 60 && !subscriptions.get('/topic/pipeline'); i += 1) await new Promise(r => setTimeout(r, 50))
    if (!subscriptions.get('/topic/pipeline')) throw new Error('STOMP not subscribed')
  }
  const send = (event: Record<string, unknown>) => {
    if (!socket) throw new Error('STOMP not connected')
    const id = subscriptions.get('/topic/pipeline')
    if (!id) throw new Error('STOMP not subscribed')
    sequence += 1
    socket.send(`MESSAGE\ndestination:/topic/pipeline\nsubscription:${id}\nmessage-id:m-${sequence}\ncontent-type:application/json\n\n${JSON.stringify(event)}\0`)
  }
  await page.routeWebSocket('**/ws', ws => {
    connections += 1
    socket = ws
    ws.onMessage(message => {
      const frame = typeof message === 'string' ? message : ''
      if (frame.startsWith('CONNECT')) {
        ws.send('CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\0')
      } else if (frame.startsWith('SUBSCRIBE')) {
        const id = /^id:(.+)$/m.exec(frame)?.[1]?.trim()
        const destination = /^destination:(.+)$/m.exec(frame)?.[1]?.trim()
        if (id && destination) subscriptions.set(destination, id)
      }
    })
  })
  return {
    current: () => (socket ? {ready, send, close: () => socket.close()} : null),
    connections: () => connections,
  }
}

async function mockApi(page: Page, records: any[]) {
  const reads = {attention: 0}
  await page.route(url => url.pathname.startsWith('/api/'), (route: Route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/processing-records') {
      const status = new URL(route.request().url()).searchParams.get('status') ?? ''
      if (status === 'ATTENTION') reads.attention += 1
      return json(route, {items: status === 'ATTENTION' ? [] : records, total: status === 'ATTENTION' ? 0 : records.length, page: 1, size: 20})
    }
    const task = /^\/api\/pipeline\/tasks\/([^/]+)\/detail$/.exec(path)
    if (task) {
      return json(route, {task: {id: task[1], status: 'SUCCESS', displayFileName: '三体.txt', filePath: '/books/三体.txt',
        errorMessage: null, warning: null}, asset: null, creators: [], externalIds: [], tags: [], categories: [], bookDetail: null})
    }
    if (/^\/api\/pipeline\/tasks\/[^/]+\/(neighbors|node-attempts)$/.test(path)) return json(route, {items: [], previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0})
    if (path === '/api/assets/facets') return json(route, {mediaTypes: [], categories: [], completionStatuses: [], formats: []})
    if (path === '/api/assets/query') return json(route, {items: [], total: 0})
    if (path === '/api/libraries') return json(route, [])
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })
  return reads
}

const record = (i: number) => ({
  id: `run-${i}`, jobId: `job-${i}`, name: `批次 ${i}`, status: 'SUCCESS', displayStatus: 'SUCCESS',
  inputPath: `/books/${i}/来源.txt`, storageName: '本地存储', triggerType: 'MANUAL',
  createdAt: iso(i), finishedAt: iso(i + 1), errorMessage: null, counts: {SUCCESS: 1},
})

async function ready(page: Page) {
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
}

test('B06 单个任务完成：通知写书名或文件名，并能直接打开该次处理', async ({page}) => {
  await ready(page)
  const stomp = await mockStomp(page)
  await mockApi(page, [record(1)])
  await page.goto('/workshop/pipeline/jobs')
  await expect(page.locator('article.record-row')).toHaveCount(1)

  const socket = stomp.current()
  expect(socket).not.toBeNull()
  await socket!.ready()
  socket!.send({type: 'statusChanged', taskId: 'task-a', jobId: 'job-1', runId: 'run-1', status: 'SUCCESS', displayFileName: '三体.txt'})

  const toast = page.locator('.v-snackbar').filter({hasText: '三体.txt'})
  await expect(toast).toContainText('《三体.txt》处理完成')
  await toast.getByRole('link', {name: '查看', exact: true}).click()
  await expect(page).toHaveURL(/\/workshop\/pipeline\/tasks\/task-a/)
})

test('B06 失败与待确认各有明确事件，入口指向对应任务', async ({page}) => {
  await ready(page)
  const stomp = await mockStomp(page)
  await mockApi(page, [record(1)])
  await page.goto('/workshop/pipeline/jobs')
  await expect(page.locator('article.record-row')).toHaveCount(1)

  await stomp.current()!.ready()
  stomp.current()!.send({type: 'statusChanged', taskId: 'task-b', jobId: 'job-1', runId: 'run-1', status: 'FAILED', displayFileName: '坏文件.txt'})
  await expect(page.locator('.v-snackbar').filter({hasText: '坏文件.txt'})).toContainText('处理失败')
  stomp.current()!.send({type: 'statusChanged', taskId: 'task-c', jobId: 'job-1', runId: 'run-1', status: 'PENDING_ARBITRATION', displayFileName: '拉模拉样.txt'})
  await expect(page.locator('.v-snackbar').filter({hasText: '拉模拉样.txt'})).toContainText('需要你确认')
})

test('B06 批量完成合并成一条通知，入口到该次运行', async ({page}) => {
  await ready(page)
  const stomp = await mockStomp(page)
  await mockApi(page, [record(1)])
  await page.goto('/workshop/pipeline/jobs')
  await expect(page.locator('article.record-row')).toHaveCount(1)

  const socket = stomp.current()!
  await socket.ready()
  for (const name of ['一.txt', '二.txt', '三.txt']) {
    socket.send({type: 'statusChanged', taskId: `task-${name}`, jobId: 'job-9', runId: 'run-9', status: 'SUCCESS', displayFileName: name})
  }
  const toast = page.locator('.v-snackbar').filter({hasText: '3 个文件已完成'})
  await expect(toast).toBeVisible()
  await expect(page.locator('.v-snackbar')).toHaveCount(1)
  await toast.getByRole('link', {name: '查看记录', exact: true}).click()
  await expect(page).toHaveURL(/\/workshop\/pipeline\/jobs\/job-9\?runId=run-9/)
})

test('B06 断线重连后补读待办数量，不依赖固定轮询', async ({page}) => {
  await ready(page)
  const stomp = await mockStomp(page)
  const reads = await mockApi(page, [record(1)])
  const connectionsAtStart: number[] = []
  await page.goto('/workshop/pipeline/jobs')
  await expect(page.locator('article.record-row')).toHaveCount(1)
  await expect.poll(() => stomp.connections()).toBe(1)
  const before = reads.attention
  connectionsAtStart.push(before)

  // 模拟断线：客户端会自动重连，重连成功应补读一次待办数。
  stomp.current()!.close()
  await expect.poll(() => stomp.connections(), {timeout: 12000}).toBeGreaterThan(1)
  await expect.poll(() => reads.attention, {timeout: 8000}).toBeGreaterThan(before)
})

test('F01 待办和整理通知留在管理后台，返回资料库即收起', async ({page}) => {
  await ready(page)
  const stomp = await mockStomp(page)
  const reads = await mockApi(page, [])
  const pending = page.getByTestId('nav-pending-todo-btn')
  await page.goto('/', {waitUntil: 'networkidle'})
  await expect(pending).toHaveCount(0)
  expect(reads.attention).toBe(0)
  expect(stomp.connections()).toBe(0)

  await page.getByRole('link', {name: '管理后台', exact: true}).click()
  await expect(page).toHaveURL('/workshop/files')
  await expect(pending).toBeVisible()
  await expect.poll(() => reads.attention).toBeGreaterThan(0)
  await expect.poll(() => stomp.connections()).toBeGreaterThan(0)
  await stomp.current()!.ready()
  stomp.current()!.send({type: 'statusChanged', taskId: 'task-front-back', status: 'SUCCESS', displayFileName: '整理样本.txt'})
  const notice = page.locator('.v-snackbar').filter({hasText: '整理样本.txt'})
  await expect(notice).toBeVisible()
  await page.getByRole('link', {name: '返回资料库'}).click()
  await expect(page).toHaveURL('/')
  await expect(pending).toHaveCount(0)
  await expect(notice).toHaveCount(0)
})
