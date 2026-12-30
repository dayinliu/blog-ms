import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getDmUnreadCount } from '@/api/dm'
import { useDmSocket } from '@/composables/useDmSocket'

/**
 * 全局私信未读计数与实时连接状态 store。
 * App.vue 维护登录态驱动的单一 WS 连接；Messages.vue 订阅实时事件与重连补偿信号。
 */
export const useDmStore = defineStore('dm', () => {
  const unread = ref(0)
  const primaryUnread = ref(0)
  const strangerUnread = ref(0)
  const wsStatus = ref('idle')
  const lastEvent = ref(null)
  const reconnectTick = ref(0)

  const eventListeners = new Set()
  const reconnectListeners = new Set()

  let unreadSeq = 0

  async function refreshUnread() {
    const seq = ++unreadSeq
    try {
      const data = await getDmUnreadCount()
      if (seq !== unreadSeq) return
      unread.value = Number(data?.count) || 0
      primaryUnread.value = Number(data?.primaryUnreadCount) || 0
      strangerUnread.value = Number(data?.strangerUnreadCount) || 0
    } catch {
      /* 静默失败，避免后台轮询打扰用户 */
    }
  }

  function applyUnreadSnapshot(snapshot) {
    if (!snapshot) return
    if (typeof snapshot.count !== 'undefined') unread.value = Number(snapshot.count) || 0
    if (typeof snapshot.primaryUnreadCount !== 'undefined') {
      primaryUnread.value = Number(snapshot.primaryUnreadCount) || 0
    }
    if (typeof snapshot.strangerUnreadCount !== 'undefined') {
      strangerUnread.value = Number(snapshot.strangerUnreadCount) || 0
    }
  }

  function onEvent(handler) {
    eventListeners.add(handler)
    return () => eventListeners.delete(handler)
  }

  function onReconnect(handler) {
    reconnectListeners.add(handler)
    return () => reconnectListeners.delete(handler)
  }

  const socket = useDmSocket({
    autoCleanup: false,
    onStatusChange: (next) => {
      wsStatus.value = next
    },
    onEvent: (event) => {
      lastEvent.value = event
      const type = String(event?.type || '').toUpperCase()
      if (
        type === 'MESSAGE_CREATED' ||
        type === 'MESSAGE_RECALLED' ||
        type === 'READ_UPDATED' ||
        type === 'CONVERSATION_CLEARED' ||
        type === 'PERMISSION_CHANGED'
      ) {
        refreshUnread()
      }
      for (const listener of eventListeners) {
        try {
          listener(event)
        } catch {
          /* 单个视图回调异常不影响全局总线 */
        }
      }
    },
    onReconnect: () => {
      reconnectTick.value += 1
      refreshUnread()
      for (const listener of reconnectListeners) {
        try {
          listener()
        } catch {
          /* ignore */
        }
      }
    }
  })

  function start() {
    refreshUnread()
    socket.connect()
  }

  function manualReconnect() {
    socket.manualReconnect()
  }

  function reset() {
    unreadSeq += 1
    socket.disconnect()
    unread.value = 0
    primaryUnread.value = 0
    strangerUnread.value = 0
    wsStatus.value = 'idle'
    lastEvent.value = null
    reconnectTick.value = 0
  }

  return {
    unread,
    primaryUnread,
    strangerUnread,
    wsStatus,
    lastEvent,
    reconnectTick,
    refreshUnread,
    applyUnreadSnapshot,
    onEvent,
    onReconnect,
    start,
    manualReconnect,
    reset
  }
})
