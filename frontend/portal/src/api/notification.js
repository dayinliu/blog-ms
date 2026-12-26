import request from './request'

/** 我的站内信（时间倒序） ?page&size&category(ALL|COMMENT|INTERACTION|FOLLOW|SYSTEM) */
export function getNotificationList(params) {
  return request.get('/api/v1/notification/list', { params })
}

/** 未读数 → {count} */
export function getUnreadCount() {
  return request.get('/api/v1/notification/unread-count')
}

/** 单条已读 */
export function markRead(id) {
  return request.put(`/api/v1/notification/${id}/read`)
}

/** 全部已读 */
export function markAllRead() {
  return request.put('/api/v1/notification/read-all')
}
