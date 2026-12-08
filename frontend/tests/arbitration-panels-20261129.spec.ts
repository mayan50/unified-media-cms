/**
 * A04 待裁决详情按真实等待类型装配面板（全模拟 API，独立端口 5233）。
 * 断言：只有 METADATA 等待才请求资料裁决接口；来源、封面、用途、目标冲突各走自己的入口，
 * 不再产生 /metadata-decision 的 404。不触碰主预览 5297、真实库与真实任务。
 */
import {test, expect, type Page} from '@playwright/test'

const json = (route: any, body: unknown, status = 200) => route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})

const IDS = {
  source: '11111111-1111-4111-8111-111111111111',
  metadata: '22222222-2222-4222-8222-222222222222',
  cover: '33333333-3333-4333-8333-333333333333',
  purpose: '44444444-4444-4444-8444-444444444444',
  conflict: '55555555-5555-4555-8555-555555555555',
}

function task(id: string, waiting: Record<string, unknown>, extra: Record<string, unknown> = {}) {
  return {
    id, jobId: 'job-1', runId: 'run-1', filePath: `/tmp/${id}.txt`, assetId: `asset-${id}`,
    status: 'PENDING_ARBITRATION', scrapeStatus: waiting.kind === 'SOURCE' || waiting.kind === 'COVER' ? 'MULTI_RESULT' : null,
    warning: null, errorMessage: null, createdAt: '2026-11-29T02:00:00Z', updatedAt: '2026-11-29T02:10:00Z',
    displayFileName: `${id}.txt`, pendingNodeLabel: null, currentAttemptNo: 1,
    resultSummary: {attempt: 1, title: `样本 ${id}`, authors: ['蓝汐'], fileName: `${id}.txt`, format: 'TXT'},
    contentVersionSnapshot: null, contentVersionId: null,
    organizationOutcome: {version: 1, current: 'METADATA', waiting, metadata: {selected: false, sources: []}},
    ...extra,
  }
}

const TASKS: Record<string, ReturnType<typeof task>> = {
  source: task(IDS.source, {kind: 'SOURCE', source: 'internet-metadata', candidates: 1}),
  metadata: task(IDS.metadata, {kind: 'METADATA', fields: ['author']}),
  cover: task(IDS.cover, {kind: 'COVER'}),
  purpose: task(IDS.purpose, {kind: 'DOCUMENT_PURPOSE'}, {
    organizationOutcome: {
      version: 1, current: 'READ', waiting: {kind: 'DOCUMENT_PURPOSE'},
      purposeReview: {inputHash: 'hash-purpose', kind: 'RESOURCE_LINK', reasons: ['含外部链接'], decision: 'PENDING'},
    },
  }),
  conflict: task(IDS.conflict, {kind: 'TARGET_CONFLICT'}, {
    organizationOutcome: {
      version: 1, current: 'PUBLICATION', waiting: {kind: 'TARGET_CONFLICT'},
      targetConflictReview: {
        storageNodeId: 'node-1', plannedDestination: '/小说/样本.txt', canonicalDestination: '/小说/样本.txt',
        fileName: '样本.txt', inputHash: 'hash-conflict', incomingSize: 2048, incomingModifiedAt: '2026-11-29T02:00:00Z',
        existingSize: 1024, existingModifiedAt: '2026-11-28T10:00:00Z', contentMatches: false, decision: null,
      },
    },
  }),
}

async function mockApi(page: Page, key: keyof typeof TASKS, opts: {metadataDecision?: 'pending' | 'missing'} = {}) {
  const calls: string[] = []
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
  await page.routeWebSocket('**/ws', s => s.close())
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    calls.push(`${route.request().method()} ${path}`)
    if (path === `/api/pipeline/tasks/${IDS[key]}/detail`) {
      return json(route, {
        task: TASKS[key], asset: {id: `asset-${IDS[key]}`, title: '样本', coverUrl: null, summary: null},
        bookDetail: null, creators: [], tags: [], categories: [], externalIds: [], nodeLogs: [], contentVersionPending: false,
      })
    }
    if (path.endsWith('/metadata-decision')) {
      // 真实后端对非资料完整性等待返回 404；这里如实模拟，并记录是否被误请求。
      if (opts.metadataDecision !== 'pending') return json(route, {error: 'Not Found', message: '无资料完整性裁决'}, 404)
      return json(route, {status: 'PENDING', decisionId: 'd-1', missingFields: [{field: 'author', label: '作者', coverSlot: false}]})
    }
    if (path.endsWith('/asset-decisions')) {
      // 封面等待时真实后端会返回待裁决的封面槽位；空列表下该面板按设计不渲染。
      if (key !== 'cover') return json(route, [])
      return json(route, [{
        id: 'dec-1', taskId: IDS.cover, runId: 'run-1', decisionId: 'decision-1', slotKey: 'cover',
        roleName: '封面', roleKind: 'IMAGE', slotCardinality: 'ONE', status: 'PENDING',
        recommendedCandidateId: 'cand-1', selectedCandidateIds: [], resolutionType: null, requiredSlot: true,
        createdAt: '2026-11-29T02:00:00Z', resolvedAt: null,
        candidateSummaries: [{candidateId: 'cand-1', source: 'INTERNET', role: '封面', slot: 'cover', mediaFormat: 'jpg',
          logicalName: '封面候选', baseScore: 0.8, adjustedScore: 0.8, sourceReferenceDisplay: '互联网资料'}],
      }])
    }
    if (path.endsWith('/neighbors')) return json(route, {previous: null, next: null})
    if (path.endsWith('/node-attempts')) return json(route, {items: [], total: 0, page: 1, size: 100})
    if (/\/api\/pipeline\/jobs\/[^/]+$/.test(path)) return json(route, {id: 'job-1', name: '审查批次', status: 'PENDING_ARBITRATION'})
    if (path.startsWith('/api/collections/by-asset/')) return json(route, [])
    if (path.endsWith('/source-arbitrations')) return json(route, [{source: 'internet-metadata', status: 'PENDING'}])
    if (path === '/api/scrape/sources') return json(route, [{source: 'internet-metadata', enabled: true, name: '互联网资料'}])
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })
  return calls
}

const metadataDecisionCalls = (calls: string[]) => calls.filter(call => call.includes('/metadata-decision'))

test('来源等待：不请求资料裁决接口，保留来源裁决入口', async ({page}) => {
  const calls = await mockApi(page, 'source')
  await page.goto(`/workshop/pipeline/tasks/${IDS.source}`)
  await expect(page.getByTestId('task-pending-summary')).toContainText('1 条候选')
  await expect(page.locator('[data-test="cover-status-chip"]')).toHaveCount(0)
  await expect(page.getByRole('button', {name: '确认文件与封面'})).toBeVisible()
  expect(metadataDecisionCalls(calls)).toEqual([])
})

test('资料完整性等待：只请求自己的裁决接口，不误开来源裁决', async ({page}) => {
  const calls = await mockApi(page, 'metadata', {metadataDecision: 'pending'})
  await page.goto(`/workshop/pipeline/tasks/${IDS.metadata}`)
  await expect(page.getByTestId('task-metadata-waiting')).toBeVisible()
  await expect.poll(() => metadataDecisionCalls(calls).length).toBe(1)
  await expect(page.getByRole('button', {name: '确认文件与封面'})).toHaveCount(0)
})

test('封面等待：指向资产裁决入口，不请求资料裁决接口', async ({page}) => {
  const calls = await mockApi(page, 'cover')
  await page.goto(`/workshop/pipeline/tasks/${IDS.cover}`)
  await expect(page.getByTestId('task-cover-waiting')).toContainText('资产裁决')
  await expect(page.locator('[data-test="cover-status-chip"]')).toHaveText('暂无封面')
  await expect(page.getByTestId('asset-decision-panel')).toBeVisible()
  await expect(page.getByRole('button', {name: '确认文件与封面'})).toHaveCount(0)
  expect(metadataDecisionCalls(calls)).toEqual([])
})

test('用途确认等待：只显示用途面板', async ({page}) => {
  const calls = await mockApi(page, 'purpose')
  await page.goto(`/workshop/pipeline/tasks/${IDS.purpose}`)
  await expect(page.locator('[data-test="document-purpose-panel"]')).toBeVisible()
  await expect(page.locator('[data-test="target-conflict-panel"]')).toHaveCount(0)
  expect(metadataDecisionCalls(calls)).toEqual([])
})

test('目标冲突等待：只显示冲突面板，并保留各处理方式', async ({page}) => {
  const calls = await mockApi(page, 'conflict')
  await page.goto(`/workshop/pipeline/tasks/${IDS.conflict}`)
  await expect(page.locator('[data-test="target-conflict-panel"]')).toBeVisible()
  await expect(page.getByTestId('target-conflict-overwrite')).toBeVisible()
  await expect(page.locator('[data-test="document-purpose-panel"]')).toHaveCount(0)
  expect(metadataDecisionCalls(calls)).toEqual([])
})

test('页面不因误请求裁决接口产生 404 控制台错误', async ({page}) => {
  const failures: string[] = []
  page.on('response', response => {
    if (response.url().includes('/api/') && response.status() >= 400) failures.push(`${response.status()} ${response.url()}`)
  })
  await mockApi(page, 'source')
  await page.goto(`/workshop/pipeline/tasks/${IDS.source}`)
  await expect(page.getByTestId('task-pending-summary')).toBeVisible()
  await page.waitForTimeout(500)
  expect(failures).toEqual([])
})
