import { onBeforeUnmount } from 'vue'
import { subscribe } from './useStompClient'

/**
 * Pipeline WebSocket 事件类型。
 */
export type WsEventType = 'nodeLog' | 'statusChanged' | 'logsCleared' | 'scrapeStatusChanged'
    | 'taskStatusChanged' | 'jobStatusChanged' | 'runStatusChanged'
    | 'nodeAttemptStarted' | 'nodeAttemptFinished'

export interface WsEvent {
    type: WsEventType
    taskId?: string
    jobId?: string
    /** 所属 PipelineRun（DEV-03 起随 task/job/run 事件推送；LEGACY 不伪造） */
    runId?: string
    /** NodeAttempt 事件（DEV-05）：attempt 维度字段 */
    attemptId?: string
    taskAttemptNo?: number
    nodeId?: string
    nodeName?: string
    nodeLabel?: string
    nodeAttemptNo?: number
    sequenceNo?: number
    triggerType?: string
    startTime?: string
    endTime?: string
    durationMs?: number
    data?: unknown
    status?: string
    scrapeStatus?: string
    logOutput?: string
    errorMessage?: string
    /** PLUGIN-03A：失败策略与尝试进度（nodeAttempt 事件携带） */
    failureMode?: string
    executionTryNo?: number
    executionTryLimit?: number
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
        unsub = subscribe(topic, (body: unknown) => {
            if (isWsEvent(body)) onEvent(body)
        })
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

function isWsEvent(value: unknown): value is WsEvent {
    return typeof value === 'object' && value !== null
        && typeof (value as { type?: unknown }).type === 'string'
}
