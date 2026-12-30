import { ref, onUnmounted } from 'vue'
import { requestWsTicket } from '@/api/dm'
import {
  buildDmWsUrl,
  buildDmWsProtocols,
  computeReconnectDelay,
  createEventDeduper,
  DM_PING_INTERVAL_MS,
  DM_HEARTBEAT_TIMEOUT_MS,
  getDmErrorStatus,
  getDmErrorCode
} from '@/utils/dm'

/**
 * 私信 WebSocket 实时客户端 composable。
 *
 * 纪律：
 * - 先调用 POST /api/v1/interaction/dm/ws-ticket 获取一次性票据；
 * - 使用子协议 ['dm.v1', 'ticket.' + ticket] 建连，严禁把 JWT 或 ticket 放入 URL query 或 console；
 * - 25s 发送 {"type":"PING"}，60s 无有效响应断开重连；
 * - 指数退避重连 1/2/4/8/16/30s + 抖动；401 / 403 / SESSION_REVOKED 停止盲重试；
 * - 按 eventId 去重，重连成功后触发 onReconnect 回调做 REST 补偿。
 */
export function useDmSocket(options = {}) {
  const {
    onEvent = () => {},
    onReconnect = () => {},
    onStatusChange = () => {},
    ticketFetcher = requestWsTicket,
    WebSocketImpl = typeof globalThis.WebSocket === 'function' ? globalThis.WebSocket : null,
    getLocation = () => globalThis.location,
    setTimer = (fn, ms) => setTimeout(fn, ms),
    clearTimer = (id) => clearTimeout(id),
    setIntervalFn = (fn, ms) => setInterval(fn, ms),
    clearIntervalFn = (id) => clearInterval(id),
    autoCleanup = true
  } = options

  // status: idle | connecting | connected | reconnecting | offline | revoked | forbidden
  const status = ref('idle')
  const connected = ref(false)
  const deduper = createEventDeduper()

  let socket = null
  let active = false
  let stoppedByAuth = false
  let reconnectAttempt = 0
  let reconnectTimer = null
  let pingTimer = null
  let lastPongAt = 0
  let hasConnectedOnce = false
  let sessionEpoch = 0

  function setStatus(next) {
    status.value = next
    connected.value = next === 'connected'
    onStatusChange(next)
  }

  function clearTimers() {
    if (reconnectTimer !== null) {
      clearTimer(reconnectTimer)
      reconnectTimer = null
    }
    if (pingTimer !== null) {
      clearIntervalFn(pingTimer)
      pingTimer = null
    }
  }

  function closeSocketOnly() {
    if (!socket) return
    const ws = socket
    socket = null
    ws.onopen = null
    ws.onmessage = null
    ws.onerror = null
    ws.onclose = null
    try {
      if (ws.readyState === 0 || ws.readyState === 1) {
        ws.close(1000, 'client_close')
      }
    } catch {
      /* ignore */
    }
  }

  function startHeartbeat(myEpoch) {
    if (pingTimer !== null) {
      clearIntervalFn(pingTimer)
      pingTimer = null
    }
    lastPongAt = Date.now()
    pingTimer = setIntervalFn(() => {
      if (!active || myEpoch !== sessionEpoch || !socket) return
      if (Date.now() - lastPongAt > DM_HEARTBEAT_TIMEOUT_MS) {
        // 心跳超时：关闭触发重连
        closeSocketOnly()
        scheduleReconnect(myEpoch)
        return
      }
      if (socket.readyState === 1) {
        try {
          socket.send(JSON.stringify({ type: 'PING' }))
        } catch {
          closeSocketOnly()
          scheduleReconnect(myEpoch)
        }
      }
    }, DM_PING_INTERVAL_MS)
  }

  function scheduleReconnect(myEpoch) {
    if (!active || stoppedByAuth || myEpoch !== sessionEpoch) return
    if (reconnectTimer !== null) return
    const delay = computeReconnectDelay(reconnectAttempt)
    reconnectAttempt += 1
    setStatus('reconnecting')
    reconnectTimer = setTimer(() => {
      reconnectTimer = null
      if (!active || stoppedByAuth || myEpoch !== sessionEpoch) return
      openConnection(myEpoch)
    }, delay)
  }

  function handleMessage(rawEvent, myEpoch) {
    if (!active || myEpoch !== sessionEpoch) return
    lastPongAt = Date.now()
    let data = null
    try {
      data = JSON.parse(rawEvent?.data)
    } catch {
      return
    }
    if (!data || typeof data !== 'object') return

    const type = String(data.type || '').toUpperCase()
    if (type === 'PONG') {
      return
    }
    if (data.eventId && deduper.markAndCheck(data.eventId)) {
      return
    }
    if (type === 'SESSION_REVOKED') {
      stoppedByAuth = true
      active = false
      clearTimers()
      closeSocketOnly()
      setStatus('revoked')
      onEvent(data)
      return
    }
    onEvent(data)
  }

  async function openConnection(myEpoch) {
    if (!active || stoppedByAuth || myEpoch !== sessionEpoch) return
    if (!WebSocketImpl) {
      setStatus('offline')
      return
    }
    setStatus(hasConnectedOnce ? 'reconnecting' : 'connecting')

    let ticketRes = null
    try {
      ticketRes = await ticketFetcher()
    } catch (err) {
      if (!active || myEpoch !== sessionEpoch) return
      const httpStatus = getDmErrorStatus(err)
      const bizCode = getDmErrorCode(err)
      if (httpStatus === 401 || bizCode === 40101) {
        stoppedByAuth = true
        active = false
        clearTimers()
        setStatus('revoked')
        return
      }
      if (httpStatus === 403 || bizCode === 40301) {
        stoppedByAuth = true
        active = false
        clearTimers()
        setStatus('forbidden')
        return
      }
      scheduleReconnect(myEpoch)
      return
    }

    if (!active || stoppedByAuth || myEpoch !== sessionEpoch) return
    const ticket = ticketRes?.ticket
    if (!ticket) {
      scheduleReconnect(myEpoch)
      return
    }

    let wsUrl = ''
    let protocols = null
    try {
      wsUrl = buildDmWsUrl(getLocation())
      protocols = buildDmWsProtocols(ticket)
    } catch {
      scheduleReconnect(myEpoch)
      return
    }

    let ws = null
    try {
      ws = new WebSocketImpl(wsUrl, protocols)
    } catch {
      scheduleReconnect(myEpoch)
      return
    }

    socket = ws
    ws.onopen = () => {
      if (!active || myEpoch !== sessionEpoch || socket !== ws) {
        try {
          ws.close(1000, 'stale')
        } catch {
          /* ignore */
        }
        return
      }
      const isReconnect = hasConnectedOnce
      hasConnectedOnce = true
      reconnectAttempt = 0
      setStatus('connected')
      startHeartbeat(myEpoch)
      if (isReconnect) {
        onReconnect()
      }
    }

    ws.onmessage = (event) => handleMessage(event, myEpoch)

    ws.onerror = () => {
      /* 具体状态由 onclose 处理，严禁打印凭据或原始握手信息 */
    }

    ws.onclose = (event) => {
      if (socket === ws) socket = null
      if (pingTimer !== null) {
        clearIntervalFn(pingTimer)
        pingTimer = null
      }
      if (!active || myEpoch !== sessionEpoch) return
      const code = event?.code
      // 1008/4401/4403 等鉴权/策略拒绝停止盲重试
      if (code === 1008 || code === 4401 || code === 4403) {
        stoppedByAuth = true
        active = false
        setStatus(code === 4401 ? 'revoked' : 'forbidden')
        return
      }
      scheduleReconnect(myEpoch)
    }
  }

  function connect() {
    if (active && (socket || reconnectTimer !== null)) return
    sessionEpoch += 1
    active = true
    stoppedByAuth = false
    reconnectAttempt = 0
    openConnection(sessionEpoch)
  }

  function disconnect() {
    sessionEpoch += 1
    active = false
    stoppedByAuth = false
    hasConnectedOnce = false
    reconnectAttempt = 0
    clearTimers()
    closeSocketOnly()
    deduper.clear()
    setStatus('idle')
  }

  function manualReconnect() {
    sessionEpoch += 1
    active = true
    stoppedByAuth = false
    reconnectAttempt = 0
    clearTimers()
    closeSocketOnly()
    openConnection(sessionEpoch)
  }

  if (autoCleanup) {
    onUnmounted(() => {
      disconnect()
    })
  }

  return {
    status,
    connected,
    connect,
    disconnect,
    stop: disconnect,
    manualReconnect
  }
}
