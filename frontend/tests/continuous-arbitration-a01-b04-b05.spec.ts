/**
 * A01 · 保留旧件并完成 / 重试清理 + B04–B05 · 连续裁决、混态批次、提交失败与快速切换晚到响应（独立模拟 API，不触碰真实库与真实任务）。
 */
import { test, expect, type Page } from '@playwright/test'

const json = (route: any, body: unknown, status = 200) =>
  route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })

const IDS = {
  keepOld: 'a0100001-1111-4111-8111-111111111111',
  transientCleanup: 'a0100002-1111-4111-8111-111111111112',
  t1Pending: 'b0400001-1111-4111-8111-111111111111',
  t2Success: 'b0400002-1111-4111-8111-111111111112',
  t3Queued: 'b0400003-1111-4111-8111-111111111113',
  t4Pending: 'b0400004-1111-4111-8111-111111111114',
  t5Source: 'b0500005-1111-4111-8111-111111111115',
  tFastA: 'b050000a-1111-4111-8111-11111111111a',
  tFastB: 'b050000b-1111-4111-8111-11111111111b',
}

async function setupBaseRoutes(page: Page) {
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
  await page.routeWebSocket('**/ws', s => s.close())
}

function baseTask(id: string, overrides: Record<string, unknown> = {}) {
  return {
    id,
    jobId: 'job-a01-b04',
    runId: 'run-a01-b04',
    filePath: `/books/${id}.txt`,
    assetId: `asset-${id}`,
    status: 'PENDING_ARBITRATION',
    scrapeStatus: null,
    resumeQueued: false,
    warning: null,
    errorMessage: null,
    createdAt: '2026-11-29T10:00:00Z',
    updatedAt: '2026-11-29T10:05:00Z',
    displayFileName: `${id}.txt`,
    pendingNodeLabel: null,
    currentAttemptNo: 1,
    resultSummary: { attempt: 1, title: `作品 ${id.slice(0, 8)}`, authors: ['原作者'], fileName: `${id}.txt`, format: 'TXT' },
    contentVersionSnapshot: null,
    contentVersionId: null,
    organizationOutcome: { version: 1, current: 'METADATA' },
    ...overrides,
  }
}

test('A01：对象已变化时展示旧件位置与原因，点击「保留旧件并完成」收敛为已完成有提醒；临时权限故障仅提供「重试清理」', async ({ page }) => {
  await setupBaseRoutes(page)
  let keepOldCalled = 0
  let retryCalled = 0
  let keepOldCompleted = false

  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/pipeline/tasks/${IDS.keepOld}/detail`) {
      const task = keepOldCompleted
        ? baseTask(IDS.keepOld, {
            status: 'WARN',
            errorMessage: '新成品、本地登记与作品资料已完成；按本次确认保留了旧原件与原有登记',
            organizationOutcome: {
              version: 1, current: 'PUBLICATION', status: 'WARN',
              archiveStages: {
                originalTransfer: { status: 'COMPLETED' },
                localIndex: { status: 'COMPLETED' },
                workMetadata: { status: 'COMPLETED' },
                oldOriginalCleanup: { status: 'KEPT_OLD', error: '已按本次确认保留旧原件与原有登记' },
              },
              oldOriginalCleanupReview: {
                inputHash: 'a'.repeat(64),
                keepOldAvailable: true,
                decision: 'KEEP_OLD',
                items: [{
                  assetFileId: 'old-f-1',
                  storageNodeId: 'node-1',
                  remotePath: '/library-old/旧件样本/旧件样本.txt',
                  reason: '旧原件当前内容指纹与登记不一致，路径已指向另一份文件，已保留文件与登记',
                  kind: 'OBJECT_CHANGED',
                  keepOldRecommended: true,
                }],
              },
            },
          })
        : baseTask(IDS.keepOld, {
            status: 'FAILED',
            errorMessage: '旧原件清理失败',
            organizationOutcome: {
              version: 1, current: 'PUBLICATION',
              archiveStages: {
                originalTransfer: { status: 'COMPLETED' },
                localIndex: { status: 'COMPLETED' },
                workMetadata: { status: 'COMPLETED' },
                oldOriginalCleanup: { status: 'FAILED', error: '旧原件当前内容指纹与登记不一致，路径已指向另一份文件' },
              },
              oldOriginalCleanupReview: {
                inputHash: 'a'.repeat(64),
                keepOldAvailable: true,
                decision: 'PENDING',
                items: [{
                  assetFileId: 'old-f-1',
                  storageNodeId: 'node-1',
                  remotePath: '/library-old/旧件样本/旧件样本.txt',
                  reason: '旧原件当前内容指纹与登记不一致，路径已指向另一份文件，已保留文件与登记',
                  kind: 'OBJECT_CHANGED',
                  keepOldRecommended: true,
                }],
              },
            },
          })
      return json(route, { task, asset: { id: task.assetId, title: '旧件样本', coverUrl: null, summary: null }, creators: [], tags: [], categories: [], externalIds: [] })
    }
    if (path === `/api/pipeline/tasks/${IDS.keepOld}/old-original-cleanup/keep-and-finish`) {
      keepOldCalled++
      keepOldCompleted = true
      return json(route, { dispatchAccepted: true, queued: false, decision: 'KEEP_OLD', taskId: IDS.keepOld })
    }
    if (path === `/api/pipeline/tasks/${IDS.transientCleanup}/detail`) {
      const task = baseTask(IDS.transientCleanup, {
        status: 'FAILED',
        errorMessage: '旧原件路径不可访问',
        organizationOutcome: {
          version: 1, current: 'PUBLICATION',
          archiveStages: {
            originalTransfer: { status: 'COMPLETED' },
            localIndex: { status: 'COMPLETED' },
            workMetadata: { status: 'COMPLETED' },
            oldOriginalCleanup: { status: 'FAILED', error: '旧原件路径不可访问，请检查目录权限后重试' },
          },
          oldOriginalCleanupReview: {
            inputHash: 'b'.repeat(64),
            keepOldAvailable: false,
            decision: 'PENDING',
            items: [{
              assetFileId: 'old-f-2',
              storageNodeId: 'node-1',
              remotePath: '/library-old/权限样本/权限样本.txt',
              reason: '旧原件路径不可访问，请检查目录权限后重试',
              kind: 'TRANSIENT',
              keepOldRecommended: false,
            }],
          },
        },
      })
      return json(route, { task, asset: { id: task.assetId, title: '权限样本', coverUrl: null, summary: null }, creators: [], tags: [], categories: [], externalIds: [] })
    }
    if (path === `/api/pipeline/tasks/${IDS.transientCleanup}/retry`) {
      retryCalled++
      return json(route, { taskId: IDS.transientCleanup, status: 'RETRYING' })
    }
    if (path.endsWith('/neighbors')) return json(route, { previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0 })
    if (path.endsWith('/asset-decisions')) return json(route, [])
    if (/\/api\/pipeline\/jobs\/[^/]+$/.test(path)) return json(route, { id: 'job-a01-b04', name: 'A01验收批次', status: 'FAILED' })
    if (path.startsWith('/api/collections/by-asset/')) return json(route, [])
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })

  // 1) 非重试可解：显示旧件位置、具体原因、单任务范围说明和「保留旧件并完成」按钮
  await page.goto(`/workshop/pipeline/tasks/${IDS.keepOld}`)
  await expect(page.getByTestId('task-old-original-items')).toContainText('/library-old/旧件样本/旧件样本.txt')
  await expect(page.getByTestId('task-old-original-items')).toContainText('内容指纹与登记不一致')
  await expect(page.getByTestId('task-old-original-scope-hint')).toContainText('仅对本次任务保留')
  await expect(page.getByTestId('task-keep-old-and-finish')).toBeVisible()
  await expect(page.getByTestId('task-retry-cleanup')).toHaveCount(0)

  await page.getByTestId('task-keep-old-and-finish').click()
  await expect.poll(() => keepOldCalled).toBe(1)
  await expect(page.getByTestId('task-old-original-retained')).toContainText('/library-old/旧件样本/旧件样本.txt')
  await expect(page.getByTestId('task-notices')).toContainText('已按本次确认保留旧原件与原有登记')

  // 2) 临时权限故障：不显示「保留旧件并完成」，显示「重试清理」
  await page.goto(`/workshop/pipeline/tasks/${IDS.transientCleanup}`)
  await expect(page.getByTestId('task-old-original-items')).toContainText('/library-old/权限样本/权限样本.txt')
  await expect(page.getByTestId('task-keep-old-and-finish')).toHaveCount(0)
  await expect(page.getByTestId('task-retry-cleanup')).toBeVisible()
  await page.getByTestId('task-retry-cleanup').click()
  await expect.poll(() => retryCalled).toBe(1)
})

test('B04：单次提交立即显示已提交/已排队（不抢跑处理中），混态批次直接跳下一条真正待裁决，提交失败留在当前条并说明原因', async ({ page }) => {
  await setupBaseRoutes(page)
  let t1DetailPhase: 'pending' | 'accepted_not_running' | 'running' = 'pending'
  let t1FailSubmit = true

  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/pipeline/tasks/${IDS.t1Pending}/detail`) {
      const status = t1DetailPhase === 'running' ? 'RUNNING' : 'PENDING_ARBITRATION'
      const task = baseTask(IDS.t1Pending, {
        status,
        displayFileName: '01-冲突书.txt',
        resultSummary: { attempt: 1, title: '冲突书一号', authors: ['甲'], fileName: '01-冲突书.txt', format: 'TXT' },
        organizationOutcome: {
          version: 1, current: 'PUBLICATION',
          waiting: status === 'PENDING_ARBITRATION' ? { kind: 'TARGET_CONFLICT' } : undefined,
          targetConflictReview: {
            storageNodeId: 'node-1', plannedDestination: '/小说/01-冲突书.txt', canonicalDestination: '/小说/01-冲突书.txt',
            fileName: '01-冲突书.txt', inputHash: 'c'.repeat(64), incomingSize: 4096, incomingModifiedAt: '2026-11-29T10:00:00Z',
            existingSize: 2048, existingModifiedAt: '2026-11-28T10:00:00Z', contentMatches: false, decision: 'PENDING',
          },
        },
      })
      return json(route, { task, asset: { id: task.assetId, title: '冲突书一号', coverUrl: null, summary: null }, creators: [], tags: [], categories: [], externalIds: [] })
    }
    if (path === `/api/pipeline/tasks/${IDS.t1Pending}/target-conflict`) {
      if (t1FailSubmit) {
        return json(route, { message: '目标文件在确认期间发生变化，请刷新核对' }, 409)
      }
      t1DetailPhase = 'accepted_not_running'
      return json(route, { dispatchAccepted: true, queued: false, choice: 'OVERWRITE' })
    }
    if (path === `/api/pipeline/tasks/${IDS.t1Pending}/neighbors`) {
      // 混态批次：相邻 next 是已完成的 t2，但 nextPending 直接越过 t2(SUCCESS) 与 t3(QUEUED) 指向真正待裁决的 t4！
      return json(route, {
        previous: null,
        next: { id: IDS.t2Success, filePath: '/books/02-已完成.txt', status: 'SUCCESS', displayFileName: '02-已完成.txt' },
        previousPending: null,
        nextPending: { id: IDS.t4Pending, filePath: '/books/04-待裁决.txt', status: 'PENDING_ARBITRATION', displayFileName: '04-待裁决.txt' },
        remainingPendingCount: 1,
      })
    }
    if (path === `/api/pipeline/tasks/${IDS.t4Pending}/detail`) {
      const task = baseTask(IDS.t4Pending, {
        status: 'PENDING_ARBITRATION',
        displayFileName: '04-待裁决.txt',
        resultSummary: { attempt: 1, title: '真正待裁决书四号', authors: ['丁'], fileName: '04-待裁决.txt', format: 'TXT' },
        organizationOutcome: {
          version: 1, current: 'READ', waiting: { kind: 'DOCUMENT_PURPOSE' },
          purposeReview: { inputHash: 'd'.repeat(64), kind: 'INSTRUCTIONS', reasons: ['疑似说明文件'], decision: 'PENDING' },
        },
      })
      return json(route, { task, asset: { id: task.assetId, title: '真正待裁决书四号', coverUrl: null, summary: null }, creators: [], tags: [], categories: [], externalIds: [] })
    }
    if (path === `/api/pipeline/tasks/${IDS.t4Pending}/purpose`) {
      return json(route, { dispatchAccepted: true, queued: true, decision: 'SKIP', message: '选择已保存并已排队' }, 202)
    }
    if (path === `/api/pipeline/tasks/${IDS.t4Pending}/neighbors`) {
      return json(route, { previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0 })
    }
    if (path.endsWith('/asset-decisions')) return json(route, [])
    if (/\/api\/pipeline\/jobs\/[^/]+$/.test(path)) return json(route, { id: 'job-a01-b04', name: '混态批次', status: 'PENDING_ARBITRATION' })
    if (path.startsWith('/api/collections/by-asset/')) return json(route, [])
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })

  await page.goto(`/workshop/pipeline/tasks/${IDS.t1Pending}`)
  await expect(page.locator('[data-test="target-conflict-panel"]')).toBeVisible()

  // 1) 提交失败 → 留在当前条、显示具体原因、不关闭面板、不显示已提交
  await page.getByTestId('target-conflict-overwrite').click()
  await expect(page.getByTestId('target-conflict-error')).toContainText('目标文件在确认期间发生变化')
  await expect(page).toHaveURL(new RegExp(IDS.t1Pending))
  await expect(page.getByTestId('task-decision-submitted')).toHaveCount(0)

  // 2) 提交被接受（尚未进入 RUNNING）→ 立即显示「已提交」（不提前显示执行中），并给出直达「下一条待裁决」按钮
  t1FailSubmit = false
  await page.getByTestId('target-conflict-overwrite').click()
  await expect(page.getByTestId('task-status-badge')).toHaveText('已提交')
  await expect(page.getByTestId('task-decision-submitted')).toContainText('选择已提交')
  await expect(page.getByTestId('next-pending-arbitration-btn')).toBeVisible()

  // 3) 点击「下一条待裁决」→ 越过混态批次里的已完成/已排队项，直接落到 t4（真正待裁决）
  await page.getByTestId('next-pending-arbitration-btn').click()
  await expect(page).toHaveURL(new RegExp(IDS.t4Pending))
  await expect(page.locator('[data-test="document-purpose-panel"]')).toBeVisible()

  // 4) t4 返回 202 排队 → 立即显示「已排队」徽章与排队提示
  await page.locator('[data-test="document-purpose-panel"]').getByRole('button').last().click()
  await expect(page.getByTestId('task-status-badge')).toHaveText('已排队')
  await expect(page.getByTestId('task-decision-submitted')).toContainText('已排队')
})

test('B05：裁决首屏突出比较信息与操作、历史可展开、保留混合搜索/临时选源/跨来源采用，且快速切换丢弃晚到旧响应', async ({ page }) => {
  await setupBaseRoutes(page)
  const appliedPayloads: any[] = []
  let hybridRequests: any[] = []

  // 控制 Task A 的慢响应，在用户切到 Task B 后才释放
  let releaseSlowMetaA: () => void = () => {}
  const gateMetaA = new Promise<void>(r => { releaseSlowMetaA = r })
  let releaseSlowAssetA: () => void = () => {}
  const gateAssetA = new Promise<void>(r => { releaseSlowAssetA = r })

  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/pipeline/tasks/${IDS.t5Source}/detail`) {
      const task = baseTask(IDS.t5Source, {
        status: 'PENDING_ARBITRATION',
        scrapeStatus: 'MULTI_RESULT',
        displayFileName: '三体.txt',
        resultSummary: { attempt: 1, title: '三体', authors: ['刘慈欣'], fileName: '三体.txt', format: 'TXT' },
        organizationOutcome: { version: 1, current: 'METADATA', waiting: { kind: 'SOURCE', source: 'douban', candidates: 1 } },
      })
      return json(route, {
        task,
        asset: { id: task.assetId, title: '三体', coverUrl: null, summary: null },
        creators: [{ name: '刘慈欣', role: 'AUTHOR' }],
        tags: [], categories: [], externalIds: [],
      })
    }
    if (path === `/api/scrape/tasks/${IDS.t5Source}/source-arbitrations`) {
      return json(route, [{ decisionId: 'dec-s5', source: 'douban', status: 'PENDING', safeSummary: '作者或版本存在差异' }])
    }
    if (path === `/api/scrape/tasks/${IDS.t5Source}/arbitration-context`) {
      return json(route, {
        candidates: [{
          source: 'douban',
          externalId: 'db-100',
          title: '三体（典藏版）',
          assetDraft: { title: '三体（典藏版）', pendingCreators: { AUTHOR: ['刘慈欣'] }, summary: '经典科幻长篇' },
          extraData: { conflictReason: '书名含版本后缀' },
        }],
        checkedSources: [
          { source: 'douban', name: '豆瓣图书', status: 'NEEDS_SELECTION', matchReasonText: '书名有差异' },
          { source: 'jjwxc', name: '晋江文学城', status: 'NOT_FOUND' },
        ],
      })
    }
    if (path === '/api/scrape/sources') {
      return json(route, [
        { source: 'douban', label: '豆瓣图书', enabledByDefault: true, searchFields: [{ key: 'title', label: '标题' }, { key: 'author', label: '作者' }] },
        { source: 'jjwxc', label: '晋江文学城', enabledByDefault: false, searchFields: [{ key: 'title', label: '标题' }, { key: 'author', label: '作者' }] },
      ])
    }
    if (path === '/api/scrape/hybrid-search') {
      const body = route.request().postDataJSON()
      hybridRequests.push(body)
      return json(route, {
        results: [{
          source: 'jjwxc',
          externalId: 'jj-999',
          title: '三体·跨源候选',
          assetDraft: { title: '三体·跨源候选', pendingCreators: { AUTHOR: ['刘慈欣'] } },
        }],
        sourceOutcomes: [{ source: 'jjwxc', label: '晋江文学城', status: 'FOUND', count: 1 }],
      })
    }
    if (path === '/api/scrape/apply') {
      appliedPayloads.push(route.request().postDataJSON())
      return json(route, { dispatchAccepted: true, queued: false })
    }

    // 快速切换场景：Task A（慢响应元数据+封面裁决） → 立即切到 Task B（目标冲突）
    if (path === `/api/pipeline/tasks/${IDS.tFastA}/detail`) {
      const task = baseTask(IDS.tFastA, {
        status: 'PENDING_ARBITRATION',
        displayFileName: '旧任务A.txt',
        resultSummary: { attempt: 1, title: '旧任务A', authors: ['A作者'], fileName: '旧任务A.txt', format: 'TXT' },
        organizationOutcome: { version: 1, current: 'METADATA', waiting: { kind: 'METADATA', fields: ['author'] } },
      })
      return json(route, { task, asset: { id: task.assetId, title: '旧任务A', coverUrl: null, summary: null }, creators: [], tags: [], categories: [], externalIds: [] })
    }
    if (path === `/api/pipeline/tasks/${IDS.tFastA}/metadata-decision`) {
      await gateMetaA
      return json(route, { status: 'PENDING', decisionId: 'stale-meta-a', missingFields: [{ field: 'author', label: '旧任务A作者', coverSlot: false }] })
    }
    if (path === `/api/pipeline/tasks/${IDS.tFastA}/asset-decisions`) {
      await gateAssetA
      return json(route, [{
        id: 'stale-cover-a', taskId: IDS.tFastA, runId: 'run-a01-b04', decisionId: 'stale-cover-a', slotKey: 'cover',
        roleName: '旧任务A封面', roleKind: 'IMAGE', slotCardinality: 'ONE', status: 'PENDING',
        recommendedCandidateId: 'cand-a', selectedCandidateIds: [], resolutionType: null, requiredSlot: true,
        createdAt: '2026-11-29T10:00:00Z', resolvedAt: null,
        candidateSummaries: [{ candidateId: 'cand-a', source: 'INTERNET', role: '封面', slot: 'cover', mediaFormat: 'jpg', logicalName: '旧A图', baseScore: 0.9, adjustedScore: 0.9, sourceReferenceDisplay: '旧A来源' }],
      }])
    }
    if (path === `/api/pipeline/tasks/${IDS.tFastA}/neighbors`) {
      return json(route, {
        previous: null, next: null, previousPending: null,
        nextPending: { id: IDS.tFastB, filePath: '/books/新任务B.txt', status: 'PENDING_ARBITRATION', displayFileName: '新任务B.txt' },
        remainingPendingCount: 1,
      })
    }
    if (path === `/api/pipeline/tasks/${IDS.tFastB}/detail`) {
      const task = baseTask(IDS.tFastB, {
        status: 'PENDING_ARBITRATION',
        displayFileName: '新任务B.txt',
        resultSummary: { attempt: 1, title: '新任务B', authors: ['B作者'], fileName: '新任务B.txt', format: 'TXT' },
        organizationOutcome: {
          version: 1, current: 'PUBLICATION', waiting: { kind: 'TARGET_CONFLICT' },
          targetConflictReview: {
            storageNodeId: 'node-1', plannedDestination: '/小说/新任务B.txt', canonicalDestination: '/小说/新任务B.txt',
            fileName: '新任务B.txt', inputHash: 'e'.repeat(64), incomingSize: 1024, existingSize: 512, contentMatches: false, decision: 'PENDING',
          },
        },
      })
      return json(route, { task, asset: { id: task.assetId, title: '新任务B', coverUrl: null, summary: null }, creators: [], tags: [], categories: [], externalIds: [] })
    }
    if (path === `/api/pipeline/tasks/${IDS.tFastB}/asset-decisions`) return json(route, [])
    if (path.endsWith('/neighbors')) return json(route, { previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0 })
    if (path.endsWith('/asset-decisions')) return json(route, [])
    if (/\/api\/pipeline\/jobs\/[^/]+$/.test(path)) return json(route, { id: 'job-a01-b04', name: 'B05验收批次', status: 'PENDING_ARBITRATION' })
    if (path.startsWith('/api/collections/by-asset/')) return json(route, [])
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })

  // 1) 首屏比较 + 历史默认折叠 + 临时选源混合搜索 + 跨来源采用
  await page.goto(`/workshop/pipeline/tasks/${IDS.t5Source}`)
  await expect(page.getByTestId('arbitration-current-context')).toContainText('三体')
  await expect(page.getByTestId('arbitration-current-context')).toContainText('刘慈欣')
  await expect(page.getByTestId('arbitration-auto-candidates')).toContainText('有差异')
  // 自动查询历史默认折叠，展开后可见明细
  const historyDetails = page.getByTestId('arbitration-checked-sources')
  await expect(historyDetails).not.toHaveAttribute('open', '')
  await historyDetails.locator('summary').click()
  await expect(historyDetails).toHaveAttribute('open', '')
  await expect(historyDetails).toContainText('晋江文学城')
  // 展开混合搜索，临时勾选晋江并跨来源采用
  await page.getByTestId('arbitration-open-hybrid').click()
  await page.getByTestId('arb-hybrid-source-jjwxc').click()
  await page.getByTestId('arbitration-hybrid-submit').click()
  await expect.poll(() => hybridRequests.length).toBe(1)
  expect(hybridRequests[0].sources).toContain('jjwxc')
  await expect(page.getByTestId('arbitration-search-adopt-btn')).toContainText('采用此来源并继续')
  await page.getByTestId('arbitration-search-adopt-btn').click()
  await expect.poll(() => appliedPayloads.length).toBe(1)
  await expect(page.getByTestId('task-status-badge')).toHaveText('已提交')

  // 2) 快速切换 Task A → Task B，随后释放 Task A 晚到的元数据与封面裁决响应：不得污染 Task B
  await page.goto(`/workshop/pipeline/tasks/${IDS.tFastA}`)
  await expect(page.getByTestId('nav-next-pending')).toBeVisible()
  await page.getByTestId('nav-next-pending').click()
  await expect(page).toHaveURL(new RegExp(IDS.tFastB))
  await expect(page.locator('[data-test="target-conflict-panel"]')).toBeVisible()

  // 释放旧任务 A 的晚到响应
  releaseSlowMetaA()
  releaseSlowAssetA()
  await page.waitForTimeout(300)

  // Task B 视图保持纯净，无 Task A 的元数据或封面裁决面板混入
  await expect(page.locator('h1.rd-title')).toHaveText('新任务B')
  await expect(page.locator('[data-test="target-conflict-panel"]')).toBeVisible()
  await expect(page.locator('[data-test="metadata-arbitration-panel"]')).toHaveCount(0)
  await expect(page.getByTestId('asset-decision-panel')).toHaveCount(0)
})

test('A01 续跑衔接：慢启动期间读到上一次旧 FAILED 不误报并继续等待至完成；派发失败后沿用已保存决定一次「继续完成」', async ({ page }) => {
  await setupBaseRoutes(page)
  const taskIdSlow = 'a0100003-1111-4111-8111-111111111113'
  const taskIdDispatchFail = 'a0100004-1111-4111-8111-111111111114'

  let slowDetailCalls = 0
  let slowKeepCalled = false
  let dispatchAttempts = 0
  let dispatchSavedDecision = false
  let dispatchQueuedAfter503 = false
  let dispatchSucceeded = false

  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/pipeline/tasks/${taskIdSlow}/detail`) {
      slowDetailCalls++
      // 初始加载（第 1 次）以及提交后的前两次轮询（第 2、3 次）均返回上一次旧 FAILED 快照；
      // 第 4 次进入 RUNNING；第 5 次及以上完成为 WARN（KEPT_OLD）。
      if (!slowKeepCalled || slowDetailCalls <= 3) {
        return json(route, {
          task: baseTask(taskIdSlow, {
            status: 'FAILED',
            currentAttemptNo: 1,
            errorMessage: '旧原件清理失败：路径已指向另一份文件',
            organizationOutcome: {
              version: 1, current: 'PUBLICATION',
              startedAt: '2026-11-29T10:00:00Z',
              finishedAt: '2026-11-29T10:01:00Z',
              archiveStages: {
                originalTransfer: { status: 'COMPLETED' },
                localIndex: { status: 'COMPLETED' },
                workMetadata: { status: 'COMPLETED' },
                oldOriginalCleanup: { status: 'FAILED', error: '旧原件当前内容指纹与登记不一致' },
              },
              oldOriginalCleanupReview: {
                inputHash: 'a'.repeat(64),
                keepOldAvailable: true,
                decision: slowKeepCalled ? 'KEEP_OLD' : 'PENDING',
                items: [{
                  assetFileId: 'old-slow-1',
                  storageNodeId: 'node-1',
                  remotePath: '/lib-old/慢启动样本.txt',
                  reason: '旧原件当前内容指纹与登记不一致',
                  kind: 'OBJECT_CHANGED',
                  keepOldRecommended: true,
                }],
              },
            },
          }),
          asset: { id: `asset-${taskIdSlow}`, title: '慢启动样本', coverUrl: null, summary: null },
          creators: [], tags: [], categories: [], externalIds: [],
        })
      }
      if (slowDetailCalls === 4) {
        return json(route, {
          task: baseTask(taskIdSlow, {
            status: 'RUNNING',
            currentAttemptNo: 2,
            errorMessage: null,
            organizationOutcome: {
              version: 1, current: 'PUBLICATION',
              startedAt: '2026-11-29T10:02:00Z',
              oldOriginalCleanupReview: {
                inputHash: 'a'.repeat(64),
                keepOldAvailable: true,
                decision: 'KEEP_OLD',
                items: [{
                  assetFileId: 'old-slow-1', storageNodeId: 'node-1', remotePath: '/lib-old/慢启动样本.txt',
                  reason: '旧原件当前内容指纹与登记不一致', kind: 'OBJECT_CHANGED', keepOldRecommended: true,
                }],
              },
            },
          }),
          asset: { id: `asset-${taskIdSlow}`, title: '慢启动样本', coverUrl: null, summary: null },
          creators: [], tags: [], categories: [], externalIds: [],
        })
      }
      return json(route, {
        task: baseTask(taskIdSlow, {
          status: 'WARN',
          currentAttemptNo: 2,
          errorMessage: '新成品、本地登记与作品资料已完成；按本次确认保留了旧原件与原有登记',
          organizationOutcome: {
            version: 1, current: 'PUBLICATION', status: 'WARN',
            startedAt: '2026-11-29T10:02:00Z',
            finishedAt: '2026-11-29T10:02:02Z',
            archiveStages: {
              originalTransfer: { status: 'COMPLETED' },
              localIndex: { status: 'COMPLETED' },
              workMetadata: { status: 'COMPLETED' },
              oldOriginalCleanup: { status: 'KEPT_OLD', error: '已按本次确认保留旧原件与原有登记' },
            },
            oldOriginalCleanupReview: {
              inputHash: 'a'.repeat(64),
              keepOldAvailable: true,
              decision: 'KEEP_OLD',
              items: [{
                assetFileId: 'old-slow-1', storageNodeId: 'node-1', remotePath: '/lib-old/慢启动样本.txt',
                reason: '旧原件当前内容指纹与登记不一致', kind: 'OBJECT_CHANGED', keepOldRecommended: true,
              }],
            },
          },
        }),
        asset: { id: `asset-${taskIdSlow}`, title: '慢启动样本', coverUrl: null, summary: null },
        creators: [], tags: [], categories: [], externalIds: [],
      })
    }
    if (path === `/api/pipeline/tasks/${taskIdSlow}/old-original-cleanup/keep-and-finish`) {
      slowKeepCalled = true
      return json(route, { dispatchAccepted: true, queued: false, decision: 'KEEP_OLD', taskId: taskIdSlow })
    }

    // 派发失败续接场景：首次 503 已保存决定，页面给出「继续完成」，再次点击沿用已保存决定收敛为 WARN
    if (path === `/api/pipeline/tasks/${taskIdDispatchFail}/detail`) {
      const task = dispatchSucceeded
        ? baseTask(taskIdDispatchFail, {
            status: 'WARN',
            currentAttemptNo: 2,
            errorMessage: '新成品、本地登记与作品资料已完成；按本次确认保留了旧原件与原有登记',
            organizationOutcome: {
              version: 1, current: 'PUBLICATION', status: 'WARN',
              startedAt: '2026-11-29T10:05:00Z',
              finishedAt: '2026-11-29T10:05:02Z',
              archiveStages: {
                originalTransfer: { status: 'COMPLETED' },
                localIndex: { status: 'COMPLETED' },
                workMetadata: { status: 'COMPLETED' },
                oldOriginalCleanup: { status: 'KEPT_OLD', error: '已按本次确认保留旧原件与原有登记' },
              },
              oldOriginalCleanupReview: {
                inputHash: 'b'.repeat(64),
                keepOldAvailable: true,
                decision: 'KEEP_OLD',
                items: [{
                  assetFileId: 'old-disp-1', storageNodeId: 'node-1', remotePath: '/lib-old/派发失败样本.txt',
                  reason: '该远端存储不支持将删除绑定到已核验对象版本', kind: 'UNSUPPORTED_SAFE_DELETE', keepOldRecommended: true,
                }],
              },
            },
          })
        : baseTask(taskIdDispatchFail, {
            status: 'FAILED',
            currentAttemptNo: 1,
            resumeQueued: dispatchQueuedAfter503,
            errorMessage: dispatchSavedDecision ? 'retry 异步任务提交被拒绝' : '旧原件清理失败：存储不支持安全删除',
            organizationOutcome: {
              version: 1, current: 'PUBLICATION',
              startedAt: '2026-11-29T10:00:00Z',
              finishedAt: '2026-11-29T10:01:00Z',
              // 刻意同时保留上次的 dispatchFailed=true 与本次 202 后的 resumeQueued=true，验证排队状态优先
              dispatchFailed: dispatchSavedDecision,
              archiveStages: {
                originalTransfer: { status: 'COMPLETED' },
                localIndex: { status: 'COMPLETED' },
                workMetadata: { status: 'COMPLETED' },
                oldOriginalCleanup: { status: 'FAILED', error: '该远端存储不支持将删除绑定到已核验对象版本' },
              },
              oldOriginalCleanupReview: {
                inputHash: 'b'.repeat(64),
                keepOldAvailable: true,
                decision: dispatchSavedDecision ? 'KEEP_OLD' : 'PENDING',
                items: [{
                  assetFileId: 'old-disp-1', storageNodeId: 'node-1', remotePath: '/lib-old/派发失败样本.txt',
                  reason: '该远端存储不支持将删除绑定到已核验对象版本', kind: 'UNSUPPORTED_SAFE_DELETE', keepOldRecommended: true,
                }],
              },
            },
          })
      return json(route, { task, asset: { id: task.assetId, title: '派发失败样本', coverUrl: null, summary: null }, creators: [], tags: [], categories: [], externalIds: [] })
    }
    if (path === `/api/pipeline/tasks/${taskIdDispatchFail}/old-original-cleanup/keep-and-finish`) {
      dispatchAttempts++
      dispatchSavedDecision = true
      if (dispatchAttempts === 1) {
        return json(route, {
          dispatchAccepted: false,
          decision: 'KEEP_OLD',
          taskId: taskIdDispatchFail,
          message: '保留旧件决定已保存，但任务未能派发，请点击「继续完成」沿用已保存决定完成收口',
        }, 503)
      }
      if (dispatchAttempts === 2) {
        dispatchQueuedAfter503 = true
        return json(route, {
          dispatchAccepted: true,
          queued: true,
          decision: 'KEEP_OLD',
          taskId: taskIdDispatchFail,
          message: '已确认本次保留旧件，已排入当前运行续跑队列，当前执行结束后自动完成收口',
        }, 202)
      }
      dispatchQueuedAfter503 = false
      dispatchSucceeded = true
      return json(route, { dispatchAccepted: true, queued: false, decision: 'KEEP_OLD', taskId: taskIdDispatchFail })
    }

    if (path.endsWith('/neighbors')) return json(route, { previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0 })
    if (path.endsWith('/asset-decisions')) return json(route, [])
    if (/\/api\/pipeline\/jobs\/[^/]+$/.test(path)) return json(route, { id: 'job-a01-b04', name: 'A01续跑验证', status: 'FAILED' })
    if (path.startsWith('/api/collections/by-asset/')) return json(route, [])
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })

  // 1) 慢启动：提交后两次读到上一次旧 FAILED，期间必须显示「已提交」且不报旧错，直到真实收敛为 WARN
  await page.goto(`/workshop/pipeline/tasks/${taskIdSlow}`)
  await page.getByTestId('task-keep-old-and-finish').click()
  await expect(page.getByTestId('task-status-badge')).toHaveText('已提交')
  await expect(page.getByTestId('task-keep-old-status')).toBeVisible()
  await expect(page.getByTestId('task-keep-old-error')).toHaveCount(0)
  await expect(page.getByTestId('task-old-original-retained')).toContainText('/lib-old/慢启动样本.txt', { timeout: 10000 })
  await expect(page.getByTestId('task-keep-old-error')).toHaveCount(0)
  expect(slowDetailCalls).toBeGreaterThanOrEqual(5)

  // 2) 派发失败（503）：决定已保存，展示具体原因与「继续完成」入口，不再要求重新确认「保留旧件并完成」
  await page.goto(`/workshop/pipeline/tasks/${taskIdDispatchFail}`)
  await page.getByTestId('task-keep-old-and-finish').click()
  await expect(page.getByTestId('task-keep-old-error')).toContainText('任务未能派发')
  await expect(page.getByTestId('task-keep-old-and-finish')).toHaveCount(0)
  await expect(page.getByTestId('task-keep-old-saved-hint')).toBeVisible()
  await expect(page.getByTestId('task-keep-old-continue')).toBeVisible()

  // 3) 点击「继续完成」得到 202 排队，且详情同时带上次 dispatchFailed=true 与本次 resumeQueued=true：
  //    页面保持「已排队」、隐藏「继续完成」与错误条；整页刷新后依然只显示排队，不再次冒出「继续完成」
  await page.getByTestId('task-keep-old-continue').click()
  await expect(page.getByTestId('task-status-badge')).toHaveText('已排队')
  await expect(page.getByTestId('task-keep-old-status')).toContainText('已排队')
  await expect(page.getByTestId('task-keep-old-continue')).toHaveCount(0)
  await expect(page.getByTestId('task-keep-old-and-finish')).toHaveCount(0)
  await expect(page.getByTestId('task-keep-old-error')).toHaveCount(0)
  await expect(page.getByTestId('task-resume-queued')).toHaveCount(0)

  await page.reload()
  await expect(page.getByTestId('task-status-badge')).toHaveText('已排队')
  await expect(page.getByTestId('task-keep-old-status')).toContainText('已排队')
  await expect(page.getByTestId('task-keep-old-continue')).toHaveCount(0)
  await expect(page.getByTestId('task-keep-old-and-finish')).toHaveCount(0)
  await expect(page.getByTestId('task-retry-cleanup')).toHaveCount(0)
  await expect(page.getByTestId('task-resume-queued')).toHaveCount(0)

  // 4) 排队结束后自动完成为 WARN（KEPT_OLD），原任务收敛，旧件与登记保留
  dispatchQueuedAfter503 = false
  dispatchSucceeded = true
  await page.getByTestId('task-keep-old-status').getByRole('button').click()
  await expect(page.getByTestId('task-old-original-retained')).toContainText('/lib-old/派发失败样本.txt', { timeout: 10000 })
  expect(dispatchAttempts).toBe(2)
})

test('B04 同一任务连续新裁决：同条旧等待防重提交，跳过 RUNNING 直接返回新等待类型或新目标冲突时立刻展示新面板', async ({ page }) => {
  await setupBaseRoutes(page)
  const taskIdChain = 'b0400009-1111-4111-8111-111111111119'
  const taskIdOtherNext = 'b040000a-1111-4111-8111-11111111111a'

  // 阶段机（刻意跳过任何 RUNNING 响应，且全流程在同一 Vue 实例内完成，不做页面重载）：
  // 0: TARGET_CONFLICT #1（existingSize=1024, canonical=/20/old-111, contentMatches=false）
  // 1: 提交 #1 后首次刷新仍返回同一条旧等待（验证仍保持「已提交」防重复提交）
  // 2: 同实例刷新收到 TARGET_CONFLICT #2（目标换为 existingSize=4096, canonical=/20/new-222，未见 RUNNING）
  // 3: 提交 #2 后立刻收到 TARGET_CONFLICT #3（同大小同时间，仅 canonical=/20/swapped-333 与 contentMatches=true 变化，未见 RUNNING）
  // 4: 提交 #3 后立刻收到 METADATA 等待（等待类型变化，未见 RUNNING）
  // 5: 提交 METADATA 失败（409）→ 留在当前条显示原因；再次提交成功 → 进入「已提交」并保留「下一条待裁决」跳转
  let stage: 0 | 1 | 2 | 3 | 4 | 5 = 0
  let metadataFailOnce = true

  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/pipeline/tasks/${taskIdChain}/detail`) {
      if (stage === 0 || stage === 1) {
        return json(route, {
          task: baseTask(taskIdChain, {
            status: 'PENDING_ARBITRATION',
            currentAttemptNo: 1,
            displayFileName: '连续裁决样本.txt',
            resultSummary: { attempt: 1, title: '连续裁决样本', authors: ['甲'], fileName: '连续裁决样本.txt', format: 'TXT' },
            organizationOutcome: {
              version: 1, current: 'PUBLICATION', startedAt: '2026-11-29T10:00:00Z',
              waiting: { kind: 'TARGET_CONFLICT' },
              targetConflictReview: {
                storageNodeId: 'node-1', plannedDestination: '/小说/连续裁决样本.txt', canonicalDestination: '/20/old-111',
                fileName: '连续裁决样本.txt', inputHash: 'c'.repeat(64), incomingSize: 2048, incomingModifiedAt: '2026-11-29T10:00:00Z',
                existingSize: 1024, existingModifiedAt: '2026-11-28T10:00:00Z', contentMatches: false, decision: 'PENDING',
              },
            },
          }),
          asset: { id: `asset-${taskIdChain}`, title: '连续裁决样本', coverUrl: null, summary: null },
          creators: [], tags: [], categories: [], externalIds: [],
        })
      }
      if (stage === 2) {
        return json(route, {
          task: baseTask(taskIdChain, {
            status: 'PENDING_ARBITRATION',
            currentAttemptNo: 1,
            displayFileName: '连续裁决样本.txt',
            resultSummary: { attempt: 1, title: '连续裁决样本', authors: ['甲'], fileName: '连续裁决样本.txt', format: 'TXT' },
            organizationOutcome: {
              version: 1, current: 'PUBLICATION', startedAt: '2026-11-29T10:00:00Z',
              waiting: { kind: 'TARGET_CONFLICT' },
              targetConflictReview: {
                storageNodeId: 'node-1', plannedDestination: '/小说/连续裁决样本.txt', canonicalDestination: '/20/new-222',
                fileName: '连续裁决样本.txt', inputHash: 'c'.repeat(64), incomingSize: 2048, incomingModifiedAt: '2026-11-29T10:00:00Z',
                existingSize: 4096, existingModifiedAt: '2026-11-29T10:01:00Z', contentMatches: false, decision: 'PENDING',
              },
            },
          }),
          asset: { id: `asset-${taskIdChain}`, title: '连续裁决样本', coverUrl: null, summary: null },
          creators: [], tags: [], categories: [], externalIds: [],
        })
      }
      if (stage === 3) {
        return json(route, {
          task: baseTask(taskIdChain, {
            status: 'PENDING_ARBITRATION',
            currentAttemptNo: 1,
            displayFileName: '连续裁决样本.txt',
            resultSummary: { attempt: 1, title: '连续裁决样本', authors: ['甲'], fileName: '连续裁决样本.txt', format: 'TXT' },
            organizationOutcome: {
              version: 1, current: 'PUBLICATION', startedAt: '2026-11-29T10:00:00Z',
              waiting: { kind: 'TARGET_CONFLICT' },
              targetConflictReview: {
                storageNodeId: 'node-1', plannedDestination: '/小说/连续裁决样本.txt', canonicalDestination: '/20/swapped-333',
                fileName: '连续裁决样本.txt', inputHash: 'c'.repeat(64), incomingSize: 2048, incomingModifiedAt: '2026-11-29T10:00:00Z',
                existingSize: 4096, existingModifiedAt: '2026-11-29T10:01:00Z', contentMatches: true, decision: 'PENDING',
              },
            },
          }),
          asset: { id: `asset-${taskIdChain}`, title: '连续裁决样本', coverUrl: null, summary: null },
          creators: [], tags: [], categories: [], externalIds: [],
        })
      }
      return json(route, {
        task: baseTask(taskIdChain, {
          status: 'PENDING_ARBITRATION',
          currentAttemptNo: 1,
          displayFileName: '连续裁决样本.txt',
          resultSummary: { attempt: 1, title: '连续裁决样本', authors: ['甲'], fileName: '连续裁决样本.txt', format: 'TXT' },
          organizationOutcome: {
            version: 1, current: 'METADATA', startedAt: '2026-11-29T10:00:00Z',
            waiting: { kind: 'METADATA', fields: ['author'] },
          },
        }),
        asset: { id: `asset-${taskIdChain}`, title: '连续裁决样本', coverUrl: null, summary: null },
        creators: [], tags: [], categories: [], externalIds: [],
      })
    }
    if (path === `/api/pipeline/tasks/${taskIdChain}/target-conflict`) {
      if (stage === 0) stage = 1
      else if (stage === 2) stage = 3
      else if (stage === 3) stage = 4
      return json(route, { dispatchAccepted: true, queued: false, choice: 'OVERWRITE' })
    }
    if (path === `/api/scrape/tasks/${taskIdChain}/metadata-decision`) {
      return json(route, { status: 'PENDING', decisionId: 'meta-d-1', missingFields: [{ field: 'author', label: '作者', coverSlot: false }] })
    }
    if (path === `/api/scrape/tasks/${taskIdChain}/metadata-decision/waive`) {
      if (metadataFailOnce) {
        metadataFailOnce = false
        return json(route, { message: '资料裁决校验冲突，请重试' }, 409)
      }
      stage = 5
      return json(route, { dispatchAccepted: true, queued: false })
    }
    if (path === `/api/pipeline/tasks/${taskIdChain}/neighbors`) {
      return json(route, {
        previous: null, next: null, previousPending: null,
        nextPending: { id: taskIdOtherNext, filePath: '/books/下条待裁决.txt', status: 'PENDING_ARBITRATION', displayFileName: '下条待裁决.txt' },
        remainingPendingCount: 1,
      })
    }
    if (path === `/api/pipeline/tasks/${taskIdOtherNext}/detail`) {
      return json(route, {
        task: baseTask(taskIdOtherNext, {
          status: 'PENDING_ARBITRATION',
          displayFileName: '下条待裁决.txt',
          resultSummary: { attempt: 1, title: '下条待裁决', authors: ['乙'], fileName: '下条待裁决.txt', format: 'TXT' },
          organizationOutcome: {
            version: 1, current: 'READ', waiting: { kind: 'DOCUMENT_PURPOSE' },
            purposeReview: { inputHash: 'f'.repeat(64), kind: 'RESOURCE_LINK', reasons: ['含外链'], decision: 'PENDING' },
          },
        }),
        asset: { id: `asset-${taskIdOtherNext}`, title: '下条待裁决', coverUrl: null, summary: null },
        creators: [], tags: [], categories: [], externalIds: [],
      })
    }
    if (path.endsWith('/neighbors')) return json(route, { previous: null, next: null, previousPending: null, nextPending: null, remainingPendingCount: 0 })
    if (path.endsWith('/asset-decisions')) return json(route, [])
    if (/\/api\/pipeline\/jobs\/[^/]+$/.test(path)) return json(route, { id: 'job-a01-b04', name: 'B04连续裁决', status: 'PENDING_ARBITRATION' })
    if (path.startsWith('/api/collections/by-asset/')) return json(route, [])
    if (path.startsWith('/api/dictionaries')) return json(route, [])
    return json(route, {})
  })

  // 1) 提交目标冲突 #1，首次详情仍返回同一旧冲突 → 保持「已提交」，冲突面板隐藏防重提交
  await page.goto(`/workshop/pipeline/tasks/${taskIdChain}`)
  await expect(page.locator('[data-test="target-conflict-panel"]')).toContainText('1.0 KB')
  await page.getByTestId('target-conflict-overwrite').click()
  await expect(page.getByTestId('task-status-badge')).toHaveText('已提交')
  await expect(page.getByTestId('task-decision-submitted')).toBeVisible()
  await expect(page.locator('[data-test="target-conflict-panel"]')).toHaveCount(0)

  // 2) 不重载页面、跳过 RUNNING，同一实例刷新读到目标大小变化的新冲突 #2（4.0 KB）→ 立刻撤掉旧「已提交」并展示新冲突面板
  stage = 2
  await page.getByTestId('task-decision-refresh').click()
  await expect(page.locator('[data-test="target-conflict-panel"]')).toContainText('4.0 KB')
  await expect(page.getByTestId('task-decision-submitted')).toHaveCount(0)

  // 3) 提交冲突 #2 后，详情直接返回同大小同时间但对象标识与核对依据变化的新冲突 #3（contentMatches=true）→ 立刻展示「复用现有」入口，不被上一轮「已提交」挡住
  await page.getByTestId('target-conflict-overwrite').click()
  await expect(page.getByTestId('target-conflict-reuse')).toBeVisible()
  await expect(page.getByTestId('task-decision-submitted')).toHaveCount(0)

  // 4) 提交冲突 #3 后，详情直接返回新等待类型 METADATA（跳过 RUNNING）→ 立刻展示资料裁决面板
  await page.getByTestId('target-conflict-reuse').click()
  await expect(page.locator('[data-test="metadata-arbitration-panel"]')).toBeVisible()
  await expect(page.getByTestId('task-decision-submitted')).toHaveCount(0)

  // 5) METADATA 提交失败（409）→ 留在当前条并显示具体错误，再提交成功 → 显示「已提交」并可直跳「下一条待裁决」
  await page.locator('[data-test="metadata-waive-button"]').click()
  await expect(page.getByTestId('metadata-arbitration-error')).toContainText('资料裁决校验冲突')
  await expect(page).toHaveURL(new RegExp(taskIdChain))
  await page.locator('[data-test="metadata-waive-button"]').click()
  await expect(page.getByTestId('task-status-badge')).toHaveText('已提交')
  await page.getByTestId('next-pending-arbitration-btn').click()
  await expect(page).toHaveURL(new RegExp(taskIdOtherNext))
  await expect(page.locator('[data-test="document-purpose-panel"]')).toBeVisible()
})
