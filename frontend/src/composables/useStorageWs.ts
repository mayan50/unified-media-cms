import { onBeforeUnmount } from 'vue'
import { subscribe } from './useStompClient'
import type { StorageMetrics } from '../api/types'

/**
 * 存储 WS 事件类型。
 */
export interface StorageWsEvent {
    type: 'storageStatsRefreshed' | 'storageStatChanged'
    data?: Array<{ nodeId: string; metrics: StorageMetrics }>
    reason?: string
    nodeId?: string
    taskId?: string
}

/**
 * Storage WS composable — 基于 useStompClient 单例管理器。
 *
 * 用法不变：
 *   const { connect, disconnect } = useStorageWs()
 *   connect((event) => { ... })
 *   disconnect()
 */
export function useStorageWs() {
    let unsub: (() => void) | null = null

    function connect(onEvent: (event: StorageWsEvent) => void) {
        disconnect()
        unsub = subscribe('/topic/storage/stats', onEvent as (body: any) => void)
    }

    function disconnect() {
        if (unsub) {
            unsub()
            unsub = null
        }
    }

    onBeforeUnmount(() => disconnect())

    return { connect, disconnect }
}
