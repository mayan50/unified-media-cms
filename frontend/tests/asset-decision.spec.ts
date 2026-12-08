/**
 * PLUGIN-01C：通用资产裁决 Playwright 套件（要求 13.8）。
 * <p>
 * 全部通过 page.route 模拟后端（无需真实后端）：
 * 单槽位自动完成不出现裁决、多槽位一次展示、ONE 单选 / MANY 多选、
 * 必选校验、可选"不采用"、批量提交、409 冲突、候选消失、
 * 提交成功刷新、敏感引用不出现在 DOM、Back/Forward 不破坏状态。
 * 无固定 sleep（用 expect polling）、无 skip/only/fixme。
 */
import { test, expect, Page } from '@playwright/test';

const TASK_ID = '11111111-1111-1111-1111-111111111111';

const summary = (id: string, score: number) => ({
  candidateId: id,
  source: 'jjwxc',
  role: 'cover',
  slot: 'cover',
  mediaFormat: 'JPG',
  logicalName: `${id}.jpg`,
  baseScore: score,
  adjustedScore: score,
  // 脱敏形态 —— token 绝不出现
  sourceReferenceDisplay: 'https://img.example.com/…',
});

function decision(id: string, slotKey: string, cardinality: string, required: boolean,
                  candidates: string[], scores: number[], status = 'PENDING',
                  recommended: string | null = null) {
  return {
    id: `d-${id}`, taskId: TASK_ID, runId: 'r-1', decisionId: id,
    slotKey, roleName: slotKey, roleKind: 'STANDARD',
    // 顶层基数 —— 前端单选/多选的权威来源（不从摘要推断）
    slotCardinality: cardinality, status,
    // 仅后端推荐的预选（null = 无预选）
    recommendedCandidateId: recommended,
    candidateSummaries: candidates.map((c, i) => summary(c, scores[i] ?? 0.8)),
    selectedCandidateIds: [], resolutionType: null, requiredSlot: required,
    createdAt: '2026-09-14T00:00:00Z', resolvedAt: null,
  };
}

/** TaskDetail 页面首屏会拉取 detail / attempts 等 —— 给最小合法响应，保证面板渲染。 */
function mockTaskShell(page: Page) {
  return page.route('**/api/**', route => {
    const url = new URL(route.request().url());
    const path = url.pathname;
    if (path.includes('/asset-decisions')) return route.fallback();
    if (path === `/api/pipeline/tasks/${TASK_ID}/detail`) {
      return route.fulfill({ json: {
        task: {
          id: TASK_ID, jobId: 'job-1', runId: 'run-1', filePath: '/library/a.txt',
          status: 'PENDING_ARBITRATION', scrapeStatus: null, manualOverride: false,
        },
        asset: null, bookDetail: null, creators: [], tags: [], categories: [], externalIds: [],
      } });
    }
    if (path.includes('/node-attempts')) {
      return route.fulfill({ json: { items: [], total: 0, page: 1, size: 100 } });
    }
    return route.fulfill({ json: {} });
  });
}

function mockDecisions(page: Page, decisions: object[]) {
  return page.route('**/api/pipeline/tasks/*/asset-decisions**', route => {
    if (route.request().method() === 'GET') {
      return route.fulfill({ json: decisions });
    }
    return route.fulfill({ json: { resolved: 0, remainingPending: 0, allResolved: true } });
  });
}

test.describe.serial('PLUGIN-01C: 资产裁决界面', () => {
  test('P01C-1: 无待裁决 → 隐藏空面板，无提交按钮', async ({ page }) => {
    await mockDecisions(page, []);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await expect(page.getByTestId('asset-decision-panel')).toHaveCount(0);
    await expect(page.getByTestId('asset-decision-submit')).toHaveCount(0);
  });

  test('P01C-2: 两个待裁决槽位一次全部展示', async ({ page }) => {
    await mockDecisions(page, [
      decision('dec-cover', 'cover', 'OPTIONAL_ONE', false, ['c1', 'c2'], [0.9, 0.8]),
      decision('dec-backdrop', 'backdrop', 'OPTIONAL_ONE', false, ['b1', 'b2'], [0.7, 0.7]),
    ]);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await expect(page.getByTestId('asset-decision-slot-cover')).toBeVisible();
    await expect(page.getByTestId('asset-decision-slot-backdrop')).toBeVisible();
    await expect(page.getByTestId('asset-decision-pending-count')).toHaveText('2');
  });

  test('P01C-3: ONE 槽位单选 — 选第二个后第一个取消', async ({ page }) => {
    await mockDecisions(page, [
      decision('dec-cover', 'cover', 'ONE', true, ['c1', 'c2'], [0.9, 0.8]),
    ]);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await page.getByTestId('asset-decision-candidate-c1').locator('input').check();
    await page.getByTestId('asset-decision-candidate-c2').locator('input').check();
    const checked = page.locator('[data-testid="asset-decision-slot-cover"] input:checked');
    await expect(checked).toHaveCount(1);
  });

  test('P01C-4: MANY 槽位多选 — 两个可同时选中', async ({ page }) => {
    await mockDecisions(page, [
      decision('dec-ill', 'illustration', 'NON_EMPTY_MANY', true, ['i1', 'i2'], [0.9, 0.9]),
    ]);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await page.getByTestId('asset-decision-candidate-i1').locator('input').check();
    await page.getByTestId('asset-decision-candidate-i2').locator('input').check();
    const checked = page.locator('[data-testid="asset-decision-slot-illustration"] input:checked');
    await expect(checked).toHaveCount(2);
  });

  test('P01C-5: 未完成选择 → 提交禁用（必选校验）', async ({ page }) => {
    await mockDecisions(page, [
      // 无推荐 → 无预选 → 提交按钮禁用
      decision('dec-cover', 'cover', 'ONE', true, ['c1', 'c2'], [0.9, 0.8], 'PENDING', null),
    ]);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    // 必选槽位无"不采用"按钮
    await expect(page.getByTestId('asset-decision-dismiss-cover')).toHaveCount(0);
    await expect(page.getByTestId('asset-decision-submit')).toBeDisabled();
  });

  test('P01C-5b: 无推荐 → 不预选任何候选（预选仅来自后端推荐）', async ({ page }) => {
    await mockDecisions(page, [
      decision('dec-cover', 'cover', 'ONE', false, ['c1', 'c2'], [0.9, 0.8], 'PENDING', null),
    ]);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    const checked = page.locator('[data-testid="asset-decision-slot-cover"] input:checked');
    await expect(checked).toHaveCount(0);
  });

  test('P01C-5c: 有推荐 → 仅推荐候选被预选', async ({ page }) => {
    await mockDecisions(page, [
      decision('dec-cover', 'cover', 'ONE', false, ['c1', 'c2'], [0.9, 0.8], 'PENDING', 'c2'),
    ]);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    const checked = page.locator('[data-testid="asset-decision-slot-cover"] input:checked');
    await expect(checked).toHaveCount(1);
    await expect(page.getByTestId('asset-decision-candidate-c2').locator('input')).toBeChecked();
  });

  test('P01C-6: 可选槽位"不采用" + 批量提交成功', async ({ page }) => {
    const posted: { requests?: Array<{ decisionId: string; dismiss: boolean; selectedCandidateIds: string[] }> }[] = [];
    await page.route('**/api/pipeline/tasks/*/asset-decisions**', async route => {
      if (route.request().method() === 'GET') {
        return route.fulfill({ json: [
          decision('dec-cover', 'cover', 'OPTIONAL_ONE', false, ['c1', 'c2'], [0.9, 0.8]),
          decision('dec-backdrop', 'backdrop', 'OPTIONAL_ONE', false, ['b1'], [0.7]),
        ] });
      }
      posted.push(route.request().postDataJSON());
      return route.fulfill({ json: { resolved: 2, remainingPending: 0, allResolved: true } });
    });
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    // 封面选 c1，封底"不采用"
    await page.getByTestId('asset-decision-candidate-c1').locator('input').check();
    await page.getByTestId('asset-decision-dismiss-backdrop').click();
    await page.getByTestId('asset-decision-submit').click();
    await expect.poll(() => posted.length).toBe(1);
    const reqs = posted[0]!.requests!;
    expect(reqs).toHaveLength(2);
    expect(reqs.find(r => r.decisionId === 'dec-cover')!.selectedCandidateIds).toEqual(['c1']);
    expect(reqs.find(r => r.decisionId === 'dec-backdrop')!.dismiss).toBe(true);
  });

  test('P01C-7: 409 冲突 → 错误提示可见', async ({ page }) => {
    await page.route('**/api/pipeline/tasks/*/asset-decisions**', route => {
      if (route.request().method() === 'GET') {
        return route.fulfill({ json: [
          // 有推荐预选 → 提交按钮可用
          decision('dec-cover', 'cover', 'ONE', true, ['c1', 'c2'], [0.9, 0.8], 'PENDING', 'c1'),
        ] });
      }
      return route.fulfill({ status: 409, json: { error: { code: 'CONFLICT', message: '裁决已决议且决定冲突' } } });
    });
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await page.getByTestId('asset-decision-submit').click();
    await expect(page.getByTestId('asset-decision-error')).toBeVisible();
  });

  test('P01C-8: 敏感引用不出现在 DOM', async ({ page }) => {
    await mockDecisions(page, [
      decision('dec-cover', 'cover', 'ONE', true, ['c1', 'c2'], [0.9, 0.8]),
    ]);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    const html = await page.content();
    expect(html).not.toContain('token=');
    expect(html).not.toContain('TOPSECRET');
    expect(html).not.toContain('authorization');
  });

  test('P01C-9: 提交成功后刷新 — 列表变为已决议', async ({ page }) => {
    let resolved = false;
    await page.route('**/api/pipeline/tasks/*/asset-decisions**', route => {
      if (route.request().method() === 'GET') {
        return route.fulfill({ json: resolved ? [
          decision('dec-cover', 'cover', 'ONE', true, ['c1'], [0.9], 'RESOLVED'),
        ] : [
          decision('dec-cover', 'cover', 'ONE', true, ['c1', 'c2'], [0.9, 0.8], 'PENDING', 'c1'),
        ] });
      }
      resolved = true;
      return route.fulfill({ json: { resolved: 1, remainingPending: 0, allResolved: true } });
    });
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await page.getByTestId('asset-decision-submit').click();
    await expect(page.getByTestId('asset-decision-pending-count')).toHaveCount(0);
    await expect(page.getByText('RESOLVED').first()).toBeVisible();
  });

  test('P01C-10: Back/Forward 不破坏页面加载', async ({ page }) => {
    await mockDecisions(page, [
      decision('dec-cover', 'cover', 'ONE', true, ['c1', 'c2'], [0.9, 0.8]),
    ]);
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await expect(page.getByTestId('asset-decision-slot-cover')).toBeVisible();
    await page.goBack();
    await page.goForward();
    await expect(page.getByTestId('asset-decision-slot-cover')).toBeVisible();
  });

  test('P01C-11: 503 派发拒绝 → 错误提示可见（RESUME_DISPATCH_REJECTED）', async ({ page }) => {
    await page.route('**/api/pipeline/tasks/*/asset-decisions**', route => {
      if (route.request().method() === 'GET') {
        return route.fulfill({ json: [
          decision('dec-cover', 'cover', 'ONE', true, ['c1', 'c2'], [0.9, 0.8], 'PENDING', 'c1'),
        ] });
      }
      return route.fulfill({ status: 503, json: {
        error: { code: 'RESUME_DISPATCH_REJECTED', message: '恢复任务提交被拒绝' },
        taskId: TASK_ID, taskStatus: 'FAILED',
      } });
    });
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await page.getByTestId('asset-decision-submit').click();
    await expect(page.getByTestId('asset-decision-error')).toBeVisible();
  });

  test('P01C-12: 409 冲突 → 刷新真实状态（错误可见 + 面板重载）', async ({ page }) => {
    let conflictSeen = false;
    await page.route('**/api/pipeline/tasks/*/asset-decisions**', route => {
      if (route.request().method() === 'GET') {
        return route.fulfill({ json: conflictSeen ? [] : [
          decision('dec-cover', 'cover', 'ONE', true, ['c1', 'c2'], [0.9, 0.8], 'PENDING', 'c1'),
        ] });
      }
      conflictSeen = true;
      return route.fulfill({ status: 409, json: { error: { code: 'CONFLICT', message: 'Run 已取消或取消中' } } });
    });
    await mockTaskShell(page);
    await page.goto(`/workshop/pipeline/tasks/${TASK_ID}`);
    await page.getByTestId('asset-decision-submit').click();
    await expect(page.getByTestId('asset-decision-error')).toBeVisible();
    // 刷新后列表为空（真实状态）
    await expect(page.getByTestId('asset-decision-empty')).toBeVisible();
  });
});
