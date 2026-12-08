import { ref, watch, type Ref } from 'vue'
import { browseStorageNode } from '../api/endpoints'
import { isOpaqueNumericLocator } from './locators'

export { isOpaqueNumericLocator }

/**
 * 网盘目录的可读名称解析。
 *
 * 115/夸克等网盘的 canonical 路径是平台文件 ID（如 `/3541069542321030618/3565185804659590913`），
 * 直接回显就是一串数字。回显必须走浏览接口返回的面包屑名称链（`/我的网盘/书籍`）；
 * 原始 ID 路径仍是接口契约与实际保存值，只在 title 提示与复制按钮里保留。
 *
 * LOCAL/WEBDAV 的路径本身就是名称，调用方按节点类型决定是否解析。
 * 模块级缓存：同一会话内同一路径只解析一次，解析失败回退原始路径（不抛错、不阻塞渲染）。
 */
const displayCache = new Map<string, string>()
const inflight = new Map<string, Promise<string | null>>()

const cacheKey = (nodeId: string, path: string) => `${nodeId}:${path}`

/** Unresolved provider locators are useful for navigation and copying, never as a directory label. */
export function readableCloudDirectory(path: string | null | undefined, ...labels: (string | null | undefined)[]): string | undefined {
  const isLocator = isOpaqueNumericLocator(path)
  return labels.find(label => label && (!isLocator || label !== path)) ?? (isLocator ? undefined : path ?? undefined)
}

export function cachedDirectoryDisplay(nodeId: string, path: string): string | undefined {
  return displayCache.get(cacheKey(nodeId, path))
}

export async function resolveDirectoryDisplayPath(nodeId: string, path: string): Promise<string | null> {
  if (!nodeId || !path || path === '/') return null
  const key = cacheKey(nodeId, path)
  const hit = displayCache.get(key)
  if (hit !== undefined) return hit
  const pending = inflight.get(key)
  if (pending) return pending
  const task = browseStorageNode(nodeId, path)
    .then(({ breadcrumbs }) => {
      const names = (breadcrumbs ?? []).map(crumb => crumb.name).filter(Boolean)
      if (!names.length) return null
      const display = '/' + names.join('/')
      displayCache.set(key, display)
      return display
    })
    .catch(() => null)
    .finally(() => { inflight.delete(key) })
  inflight.set(key, task)
  return task
}

/** 响应式回显：先显示原始路径，解析完成后换成可读名称；失败或未解析前保持原始值。 */
export function useDirectoryDisplayPath(nodeId: () => string, path: () => string, resolve: () => boolean): Readonly<Ref<string>> {
  const display = ref('')
  const refresh = async () => {
    const [node, raw] = [nodeId(), path()]
    display.value = raw
    if (!raw || !resolve()) return
    const resolved = await resolveDirectoryDisplayPath(node, raw)
    // 连接和路径均须匹配，连接完成加载后才启用目录解析。
    if (resolved && nodeId() === node && path() === raw && resolve()) display.value = resolved
  }
  watch([nodeId, path, resolve], () => { void refresh() }, { immediate: true })
  return display
}
