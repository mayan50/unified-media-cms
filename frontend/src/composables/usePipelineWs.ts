import { onUnmounted } from 'vue'
import { Client } from '@stomp/stompjs'

type WsEventType = 'nodeLog' | 'statusChanged' | 'logsCleared' | 'scrapeStatusChanged'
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

export function usePipelineWs() {
    let stompClient: Client | null = null
    const handlers = new Map<string, (event: WsEvent) => void>()

    function connect(topic: string, onEvent: (event: WsEvent) => void) {
        if (stompClient) stompClient.deactivate()

        handlers.clear()
        handlers.set(topic, onEvent)

        const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
        stompClient = new Client({
            brokerURL: proto + '//' + location.host + '/ws',
            reconnectDelay: 3000,
            onConnect: () => {
                stompClient!.subscribe(topic, (msg) => {
                    try {
                        const body = JSON.parse(msg.body) as WsEvent
                        const handler = handlers.get(topic)
                        if (handler) handler(body)
                    } catch (e) {
                        console.warn('[WS] Failed to parse message', e)
                    }
                })
            },
        })
        stompClient.activate()
    }

    function disconnect() {
        if (stompClient) {
            stompClient.deactivate()
            stompClient = null
        }
        handlers.clear()
    }

    onUnmounted(() => disconnect())

    return { connect, disconnect }
}