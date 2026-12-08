import { Client, type IMessage } from '@stomp/stompjs'

/**
 * 单例 STOMP WebSocket 管理器。
 *
 * - 全应用共享一个 STOMP Client，避免多连接、多重连、资源浪费
 * - 支持多 topic 同时订阅，每个 topic 可注册多个 handler
 * - 惰性连接：首次 subscribe 时才建立连接
 * - 自动重连：STOMP Client 内置 reconnectDelay
 * - 引用计数：所有订阅取消后自动断开连接
 */

// ─── 订阅句柄 ───
interface Subscription {
  stompSub: { unsubscribe: () => void }
  handlers: Set<(body: unknown) => void>
}

// ─── 单例状态 ───
let stompClient: Client | null = null
let activeSubscriptions = new Map<string, Subscription>() // topic → Subscription
let connectionPromise: Promise<void> | null = null
let connectionResolvers: { resolve: () => void; reject: (err: unknown) => void }[] = []
/** 连接状态监听（B06）：重连后补读错过的事件。 */
const connectionHandlers = new Set<(connected: boolean) => void>()

function notifyConnection(connected: boolean) {
  connectionHandlers.forEach(handler => {
    try { handler(connected) } catch (e) {
      if (import.meta.env.DEV) console.warn('[WS] Connection handler error', e)
    }
  })
}

/** 订阅连接状态变化；返回取消函数。仅通知本次订阅之后的连接变化。 */
export function onConnectionChange(handler: (connected: boolean) => void): () => void {
  connectionHandlers.add(handler)
  return () => { connectionHandlers.delete(handler) }
}

export function pipelineConnected(): boolean {
  return !!stompClient?.connected
}

function getBrokerURL(): string {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
  return proto + '//' + location.host + '/ws'
}

/** 确保客户端已连接（惰性连接 + 复用） */
function ensureConnected(): Promise<void> {
  if (stompClient?.active) return Promise.resolve()

  if (connectionPromise) return connectionPromise

  connectionPromise = new Promise<void>((resolve, reject) => {
    connectionResolvers.push({ resolve, reject })

    // 如果旧 Client 存在但已断开，先清理
    if (stompClient) {
      try { stompClient.deactivate() } catch { /* ignore */ }
      stompClient = null
    }

    stompClient = new Client({
        brokerURL: getBrokerURL(),
        reconnectDelay: 3000,
        onConnect: () => {
          if (import.meta.env.DEV) console.log('[WS] Connected')
          // 连接成功后重新订阅所有 topic
          for (const [topic, sub] of activeSubscriptions) {
            try {
              const stompSub = stompClient!.subscribe(topic, (msg: IMessage) => {
                dispatchMessage(topic, msg)
              })
              sub.stompSub = stompSub
            } catch (e) {
              if (import.meta.env.DEV) console.warn('[WS] Re-subscribe failed for', topic, e)
            }
          }
          resolvePending('connect')
          // 断线期间的事件不会补发，页面据此重读当前状态。
          notifyConnection(true)
        },
        onDisconnect: () => {
          if (import.meta.env.DEV) console.log('[WS] Disconnected')
          notifyConnection(false)
        },
        onStompError: (frame) => {
          if (import.meta.env.DEV) console.error('[WS] STOMP error', frame.headers?.message)
          rejectPending(new Error(frame.headers?.message || 'STOMP error'))
        },
        onWebSocketClose: () => {
          notifyConnection(false)
          // 连接关闭后，如果没有任何订阅了，彻底清理客户端
          if (activeSubscriptions.size === 0) {
            destroyClient()
          }
        },
      })

    stompClient.activate()
  })

  return connectionPromise
}

function resolvePending(_type: string) {
  connectionPromise = null
  const resolvers = connectionResolvers
  connectionResolvers = []
  resolvers.forEach(r => r.resolve())
}

function rejectPending(err: unknown) {
  connectionPromise = null
  const resolvers = connectionResolvers
  connectionResolvers = []
  resolvers.forEach(r => r.reject(err))
}

function destroyClient() {
  if (stompClient) {
    try { stompClient.deactivate() } catch { /* ignore */ }
    stompClient = null
  }
  connectionPromise = null
  connectionResolvers = []
}

/** 将收到的消息分发给该 topic 的所有 handler */
function dispatchMessage(topic: string, msg: IMessage) {
  const sub = activeSubscriptions.get(topic)
  if (!sub) return
  try {
    const body = JSON.parse(msg.body)
    sub.handlers.forEach(handler => {
      try { handler(body) } catch (e) {
        if (import.meta.env.DEV) console.warn('[WS] Handler error for', topic, e)
      }
    })
  } catch (e) {
    if (import.meta.env.DEV) console.warn('[WS] Failed to parse message on', topic, e)
  }
}

// ─── 公共 API ───

/**
 * 订阅一个 STOMP topic。
 *
 * @param topic  STOMP destination，如 `/topic/task/xxx`
 * @param handler  消息回调，接收解析后的 JSON body
 * @returns 取消订阅函数
 */
export function subscribe(topic: string, handler: (body: unknown) => void): () => void {
  let sub = activeSubscriptions.get(topic)

  if (sub) {
    // topic 已订阅，只添加 handler
    sub.handlers.add(handler)
  } else {
    // 新 topic：创建订阅
    sub = { stompSub: { unsubscribe: () => {} }, handlers: new Set([handler]) }
    activeSubscriptions.set(topic, sub)

    // 如果客户端已连接，立即订阅 STOMP topic
    if (stompClient?.connected) {
      const stompSub = stompClient.subscribe(topic, (msg: IMessage) => {
        dispatchMessage(topic, msg)
      })
      sub.stompSub = stompSub
    } else {
      // 惰性连接，连接成功后 onConnect 会自动订阅
      ensureConnected().catch(e => {
        if (import.meta.env.DEV) console.warn('[WS] Connection failed, subscription pending for', topic, e)
      })
    }
  }

  // 返回取消订阅函数
  return () => {
    const current = activeSubscriptions.get(topic)
    if (!current) return

    current.handlers.delete(handler)

    // 如果该 topic 没有剩余 handler，取消 STOMP 订阅
    if (current.handlers.size === 0) {
      try { current.stompSub.unsubscribe() } catch { /* ignore */ }
      activeSubscriptions.delete(topic)
    }

    // 如果没有任何订阅了，延迟断开连接（避免与后续 subscribe 竞态）
    if (activeSubscriptions.size === 0 && stompClient?.active) {
      setTimeout(() => {
        if (activeSubscriptions.size === 0 && stompClient?.active) {
          stompClient.deactivate()
        }
      }, 0)
    }
  }
}

/**
 * 强制断开连接（通常不需要手动调用，订阅全部取消后会自动断开）。
 */
export function disconnectAll() {
  for (const [, sub] of activeSubscriptions) {
    try { sub.stompSub.unsubscribe() } catch { /* ignore */ }
  }
  activeSubscriptions.clear()
  destroyClient()
}
