import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getUnreadCount } from '@/api/notification'

/**
 * 未读站内信计数（App.vue 顶栏轮询 + Me.vue 已读操作共享同一份状态）
 */
export const useNotificationStore = defineStore('notification', () => {
  const unread = ref(0)

  async function refresh() {
    try {
      const data = await getUnreadCount()
      unread.value = Number(data?.count) || 0
    } catch {
      /* 静默失败，不打扰用户 */
    }
  }

  function reset() {
    unread.value = 0
  }

  return { unread, refresh, reset }
})
