/**
 * PLUGIN-03B.1 五：来源裁决前端决策纯函数（与 ScrapeSearchPanel 同一逻辑，
 * 便于定向测试；不发请求 —— 请求顺序由调用方按返回值执行）。
 */
import type { SourceArbitrationRowDto } from '@/api/endpoints'

/** PLUGIN-03B.2 九：来源裁决面板状态机（显式区分，不靠 pendingSource===null 猜测）。 */
export type SourceArbitrationPanelState =
  | { kind: 'SOURCE_PENDING'; source: string }
  | { kind: 'SOURCE_UNAVAILABLE'; pendingSource: string }
  | { kind: 'SOURCE_INCONSISTENT'; pendingCount: number }
  | { kind: 'NO_SOURCE_ARBITRATION' }

/**
 * 由后端权威来源状态行推导面板状态：
 * - 恰一个 PENDING 且在可用列表 → SOURCE_PENDING（可操作）；
 * - 恰一个 PENDING 但不在可用列表 → SOURCE_UNAVAILABLE（禁用提交，展示错误）；
 * - 多个 PENDING → SOURCE_INCONSISTENT（异常，仅允许刷新）；
 * - 无 PENDING → NO_SOURCE_ARBITRATION（不得伪装成自动 resume）。
 */
export function derivePanelState(
  rows: SourceArbitrationRowDto[] | null | undefined,
  availableSources: Array<{ source: string }>,
): SourceArbitrationPanelState {
  const pending = (rows || []).filter(r => r.status === 'PENDING')
  if (pending.length > 1) {
    return { kind: 'SOURCE_INCONSISTENT', pendingCount: pending.length }
  }
  if (pending.length === 1) {
    const src = pending[0].source
    return availableSources.some(s => s.source === src)
      ? { kind: 'SOURCE_PENDING', source: src }
      : { kind: 'SOURCE_UNAVAILABLE', pendingSource: src }
  }
  return { kind: 'NO_SOURCE_ARBITRATION' }
}

/** 当前 PENDING 来源：后端权威状态中唯一的 PENDING 行；无/多个 → null。 */
export function currentPendingSource(rows: SourceArbitrationRowDto[] | null | undefined): string | null {
  const pending = (rows || []).filter(r => r.status === 'PENDING')
  return pending.length === 1 ? pending[0].source : null
}

/**
 * 裁决面板初始选择：后端记录的 PENDING source 优先（不猜来源列表第一项）；
 * 无 PENDING 或该来源不在列表 → null（调用方回退列表第一项）。
 */
export function initialSelectedSource(
  rows: SourceArbitrationRowDto[] | null | undefined,
  availableSources: Array<{ source: string }>,
): string | null {
  const pending = currentPendingSource(rows)
  if (pending && availableSources.some(s => s.source === pending)) return pending
  return null
}

/** 三种操作的精确请求顺序（纯决策，不发请求）。 */
export type ArbitrationStep =
  | { kind: 'skip-current'; source: string; dispatchMode: 'skip' | 'ai' }
  | { kind: 'skip-all'; dispatchMode: 'skip' }

export function skipCurrentThenResumeSteps(pendingSource: string | null): ArbitrationStep[] | null {
  // 后端 skip 命令在事务提交后派发唯一一次 resume；前端绝不可再调用 /resume。
  // 没有唯一 PENDING 来源时 fail closed，资产槽位裁决由专属面板处理。
  if (!pendingSource) return null
  return [{ kind: 'skip-current', source: pendingSource, dispatchMode: 'skip' }]
}

export function skipAllSteps(): ArbitrationStep[] {
  // 后端 skip-all 命令在事务提交后派发唯一一次 resume。
  return [{ kind: 'skip-all', dispatchMode: 'skip' }]
}

export function letAiHandleSteps(pendingSource: string | null): ArbitrationStep[] | null {
  // AI 模式必须随 skip 命令提交，不能先普通恢复再补发 AI 恢复。
  if (!pendingSource) return null
  return [{ kind: 'skip-current', source: pendingSource, dispatchMode: 'ai' }]
}

/** 409 后：刷新权威状态（调用方拉取 rows 后调用本函数重置 pendingSource）。 */
export function isConflict(e: unknown): boolean {
  return e != null && typeof e === 'object' && 'response' in e
    && (e as { response?: { status?: number } }).response?.status === 409
}
