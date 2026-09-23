import { onBeforeUnmount } from 'vue'
import { subscribe } from './useStompClient'

/**
 * Pipeline WebSocket 事件类型。
 */
export type WsEventType = 'nodeLog' | 'statusChanged' | 'logsCleared' | 'scrapeStatusChanged'
    | 'taskStatusChanged' | 'jobStatusChanged'

export interface WsEvent {
    type: WsEventType
    taskId?: string
    jobId?: string
    data?: any
    status?: string
    scrapeStatus?: string
    errorMessage?: string
    timestamp?: number
}

/**
 * Pipeline WS composable — 基于 useStompClient 单例管理器。
 *
 * 用法不变：
 *   const { connect, disconnect } = usePipelineWs()
 *   connect('/topic/task/xxx', (event) => { ... })
 *   disconnect()
 *
 * 区别：底层共享同一个 STOMP Client，支持同时订阅多个 topic。
 */
export function usePipelineWs() {
    let unsub: (() => void) | null = null

    function connect(topic: string, onEvent: (event: WsEvent) => void) {
        // 如果之前有订阅，先取消
        disconnect()
        unsub = subscribe(topic, onEvent as (body: any) => void)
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
