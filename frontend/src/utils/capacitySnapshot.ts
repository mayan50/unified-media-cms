import type { StorageMetrics } from '../api/types'

/**
 * 选择页面展示的容量快照。HTTP（页面查询/手动刷新）与 WS 推送共用后端展示缓存，
 * 两边可能同时持有同一次成功采集的结果；此时以「最近一次刷新尝试」为准，
 * 不能因为先到的旧成功快照让新的失败提示消失。
 *
 * 规则：
 * 1. capturedAt 较新者胜（真实的成功采集时间，不伪造）。
 * 2. 同一 capturedAt 时，带 stale/refreshFailed 标记的一方胜：该标记只能来自更晚的刷新尝试。
 * 3. 其余同值情况取 HTTP 结果（后端查询的直接响应）。
 */
export function pickCapacitySnapshot(
  ws?: StorageMetrics,
  http?: StorageMetrics,
): StorageMetrics | undefined {
  if (!ws) return http
  if (!http) return ws
  const wsAt = ws.capturedAt ?? 0
  const httpAt = http.capturedAt ?? 0
  if (wsAt !== httpAt) return wsAt > httpAt ? ws : http
  const wsFailed = failed(ws)
  const httpFailed = failed(http)
  if (wsFailed !== httpFailed) return httpFailed ? http : ws
  return http
}

/** 该快照是否在报告一次失败的刷新尝试（stale 或 refreshFailed）。 */
export function failed(snapshot?: StorageMetrics): boolean {
  return !!(snapshot?.stale || snapshot?.refreshFailed)
}
