/**
 * 存储节点起始目录记忆（B08）。
 *
 * 共用选择器打开时的起点顺序：显式路径 > 本节点有效记忆 > 节点默认（根目录）。
 * 记忆只决定「从哪个目录开始浏览」，绝不直接成为提交值——用户仍需自己选定，
 * 避免把上次的路径静默当成这一次的输出位置。
 *
 * 只按节点存一份最近选定目录，条目上限 40，任何损坏数据都视为无记忆。
 */
const STORAGE_KEY = 'umcms.storage.startDirectory.v1'
const MAX_NODES = 40
const MAX_PATH_LENGTH = 1024

type Store = Record<string, string>

/** 有效记忆：绝对路径、无控制字符、长度可控，且不是根（根即默认起点，不必记）。 */
export function isValidStartDirectory(path: unknown): path is string {
  return typeof path === 'string'
    && path.startsWith('/')
    && path.length > 1
    && path.length <= MAX_PATH_LENGTH
    && !/[\u0000-\u001f\u007f]/.test(path)
}

function readStore(): Store {
  try {
    const raw = JSON.parse(globalThis.localStorage?.getItem(STORAGE_KEY) ?? 'null')
    if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return {}
    const store: Store = {}
    for (const [nodeId, path] of Object.entries(raw as Record<string, unknown>)) {
      // 节点 ID 与后端一致用不透明字符串；只做形状校验收窄，不猜测具体格式。
      if (!nodeId || nodeId.length > 128 || /[\u0000-\u001f\u007f]/.test(nodeId)) continue
      if (isValidStartDirectory(path)) store[nodeId] = path
    }
    return store
  } catch {
    return {}
  }
}

function writeStore(store: Store): void {
  try {
    const entries = Object.entries(store).slice(-MAX_NODES)
    globalThis.localStorage?.setItem(STORAGE_KEY, JSON.stringify(Object.fromEntries(entries)))
  } catch {
    /* 浏览器存储不可用（隐私模式/配额满）时退化为每次从默认起点开始，不影响选择。 */
  }
}

/** 读取节点最近选定的目录；无记忆或数据损坏返回 null。 */
export function readStartDirectory(nodeId: string | null | undefined): string | null {
  if (!nodeId) return null
  const path = readStore()[nodeId]
  return isValidStartDirectory(path) ? path : null
}

/** 记住节点最近选定的目录；根目录与无效路径不记。 */
export function rememberStartDirectory(nodeId: string | null | undefined, path: unknown): void {
  if (!nodeId || !isValidStartDirectory(path)) return
  const store = readStore()
  if (store[nodeId] === path) return
  // 重插到末尾，让最近使用的节点在裁剪时保留。
  delete store[nodeId]
  store[nodeId] = path
  writeStore(store)
}

/**
 * 忘掉某个节点的记忆（读失败时调用）：避免每次打开都落回同一个读不出来的目录。
 * 传 path 时只在记忆仍等于该路径时删除，防止慢响应回来把用户刚选的新记忆抹掉。
 */
export function forgetStartDirectory(nodeId: string | null | undefined, path?: string): void {
  if (!nodeId) return
  const store = readStore()
  if (!(nodeId in store)) return
  if (path !== undefined && store[nodeId] !== path) return
  delete store[nodeId]
  writeStore(store)
}

/** 起点决策（纯函数，便于单测）：显式路径优先，其次有效记忆，最后节点默认根目录。 */
export function resolveStartDirectory(
  explicitPath: string | null | undefined,
  rememberedPath: string | null | undefined,
): string {
  if (typeof explicitPath === 'string' && explicitPath.trim()) return explicitPath
  return isValidStartDirectory(rememberedPath) ? rememberedPath : '/'
}
