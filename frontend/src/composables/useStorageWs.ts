import { onUnmounted } from 'vue'
import { Client } from '@stomp/stompjs'

export interface StorageWsEvent {
    type: 'storageStatsRefreshed' | 'storageStatChanged'
    data?: any
    reason?: string
    nodeId?: string
    taskId?: string
}

export function useStorageWs() {
    let stompClient: Client | null = null

    function connect(onEvent: (event: StorageWsEvent) => void) {
        if (stompClient) stompClient.deactivate()

        const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
        stompClient = new Client({
            brokerURL: proto + '//' + location.host + '/ws',
            reconnectDelay: 3000,
            onConnect: () => {
                stompClient!.subscribe('/topic/storage/stats', (msg) => {
                    try {
                        const body = JSON.parse(msg.body) as StorageWsEvent
                        onEvent(body)
                    } catch (e) {
                        console.warn('[WS-Storage] Failed to parse message', e)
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
    }

    onUnmounted(() => disconnect())

    return { connect, disconnect }
}
