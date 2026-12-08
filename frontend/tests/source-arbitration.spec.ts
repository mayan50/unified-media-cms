/**
 * PLUGIN-03B.1 八.11：来源裁决前端定向测试（纯函数，无需浏览器/后端）。
 * 验证 pending source 选择、skip-current、skip-all、AI 与 409 刷新流程的请求顺序。
 * 运行：npx playwright test tests/source-arbitration.spec.ts
 */
import { test, expect } from '@playwright/test';
import {
  currentPendingSource,
  initialSelectedSource,
  derivePanelState,
  skipCurrentThenResumeSteps,
  skipAllSteps,
  letAiHandleSteps,
  isConflict,
} from '../src/utils/sourceArbitration';
import type { SourceArbitrationRowDto } from '../src/api/endpoints';
import { metadataSourceErrorKey } from '../src/utils/apiError';

test('来源图片下载失败只使用固定错误码文案，不显示服务原文', () => {
  const failure={isAxiosError:true,response:{status:502,data:{code:'REMOTE_ARTIFACT_FETCH_FAILED',message:'private detail'}}};
  expect(metadataSourceErrorKey(failure)).toBe('scrape.sourceFileFailed');
  expect(metadataSourceErrorKey({...failure,response:{status:502,data:{code:'UNKNOWN',message:'private detail'}}})).toBeNull();
});

const rows = (list: Array<[string, SourceArbitrationRowDto['status']]>): SourceArbitrationRowDto[] =>
  list.map(([source, status]) => ({ source, status, safeSummary: null }));

test('pending source：唯一 PENDING 行为权威；无/多个 → null（不猜列表第一项）', () => {
  expect(currentPendingSource(rows([['jjwxc', 'RESOLVED'], ['douban', 'PENDING']]))).toBe('douban');
  expect(currentPendingSource(rows([['jjwxc', 'RESOLVED'], ['douban', 'SKIPPED']]))).toBeNull();
  expect(currentPendingSource(rows([['a', 'PENDING'], ['b', 'PENDING']]))).toBeNull();
  expect(currentPendingSource(null)).toBeNull();
});

test('初始选择：PENDING source 在列表中则选中它（不是第一项）', () => {
  const sources = [{ source: 'douban' }, { source: 'jjwxc' }];
  const r = rows([['jjwxc', 'PENDING']]);
  expect(initialSelectedSource(r, sources)).toBe('jjwxc');
  // PENDING 来源不在可用列表 → 回退 null（调用方选第一项）
  expect(initialSelectedSource(rows([['xinlang', 'PENDING']]), sources)).toBeNull();
  expect(initialSelectedSource(null, sources)).toBeNull();
});

test('skip-current：单一 skip 命令携带恢复模式；无 PENDING → fail closed', () => {
  expect(skipCurrentThenResumeSteps('jjwxc')).toEqual([
    { kind: 'skip-current', source: 'jjwxc', dispatchMode: 'skip' },
  ]);
  // PLUGIN-03B.2 一.2：来源状态不明确时拒绝，绝不自动 resume
  expect(skipCurrentThenResumeSteps(null)).toBeNull();
});

test('skip-all：单一 skip-all 命令携带恢复模式（无默认值猜测）', () => {
  expect(skipAllSteps()).toEqual([
    { kind: 'skip-all', dispatchMode: 'skip' },
  ]);
});

test('AI 路径：skip 命令直接携带 ai 模式，不二次 resume；无 PENDING → fail closed', () => {
  expect(letAiHandleSteps('douban')).toEqual([
    { kind: 'skip-current', source: 'douban', dispatchMode: 'ai' },
  ]);
  expect(letAiHandleSteps(null)).toBeNull();
});

test('面板状态机：SOURCE_PENDING / SOURCE_UNAVAILABLE / SOURCE_INCONSISTENT / NO_SOURCE_ARBITRATION', () => {
  const sources = [{ source: 'douban' }, { source: 'jjwxc' }];
  expect(derivePanelState(rows([['jjwxc', 'PENDING']]), sources))
    .toEqual({ kind: 'SOURCE_PENDING', source: 'jjwxc' });
  expect(derivePanelState(rows([['xinlang', 'PENDING']]), sources))
    .toEqual({ kind: 'SOURCE_UNAVAILABLE', pendingSource: 'xinlang' });
  expect(derivePanelState(rows([['a', 'PENDING'], ['b', 'PENDING']]), sources))
    .toEqual({ kind: 'SOURCE_INCONSISTENT', pendingCount: 2 });
  expect(derivePanelState(rows([['jjwxc', 'RESOLVED']]), sources))
    .toEqual({ kind: 'NO_SOURCE_ARBITRATION' });
  expect(derivePanelState(null, sources)).toEqual({ kind: 'NO_SOURCE_ARBITRATION' });
});

test('409 识别：冲突响应触发权威状态刷新（非 409 不刷新）', () => {
  expect(isConflict({ response: { status: 409 } })).toBe(true);
  expect(isConflict({ response: { status: 400 } })).toBe(false);
  expect(isConflict(new Error('x'))).toBe(false);
  expect(isConflict(null)).toBe(false);
});
