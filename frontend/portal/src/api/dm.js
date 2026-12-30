import axios from 'axios'
import request, { API_BASE, getToken, clearAuth } from './request'
import {
  asIdString,
  buildSendPayload,
  isValidImageBlobResponse,
  parseBlobError
} from '@/utils/dm'

const DM_BASE = '/api/v1/interaction/dm'

/**
 * 会话列表（box: PRIMARY | STRANGER）。
 * 全部 ID 保持十进制字符串。
 */
export function getConversations({ box = 'PRIMARY', cursor, size = 20 } = {}) {
  const params = { box, size }
  if (cursor) params.cursor = String(cursor)
  return request.get(`${DM_BASE}/conversations`, { params })
}

/** 陌生人折叠摘要 → { count, unreadCount, latestSummary } */
export function getStrangerSummary() {
  return request.get(`${DM_BASE}/conversations/stranger-summary`)
}

/**
 * 历史消息与断线补偿（beforeId 与 afterId 互斥）。
 * beforeId 分页后端倒序返回；afterId 补偿后端正序返回。
 */
export function getMessages(conversationId, { beforeId, afterId, size = 30 } = {}) {
  const id = asIdString(conversationId)
  if (!id) return Promise.reject(new Error('会话 ID 不能为空'))
  if (beforeId != null && afterId != null) {
    return Promise.reject(new Error('beforeId 与 afterId 不能同时传递'))
  }
  const params = { size }
  if (beforeId != null && beforeId !== '') params.beforeId = asIdString(beforeId)
  if (afterId != null && afterId !== '') params.afterId = asIdString(afterId)
  return request.get(`${DM_BASE}/conversations/${id}/messages`, { params })
}

/** 单侧删除会话（幂等，绝不自动重放） */
export function clearConversation(conversationId) {
  const id = asIdString(conversationId)
  if (!id) return Promise.reject(new Error('会话 ID 不能为空'))
  return request.delete(`${DM_BASE}/conversations/${id}`)
}

/** 权限预览（零副作用）→ { canText, canImage, reason, unlocked } */
export function getPermission(peerId) {
  const id = asIdString(peerId)
  if (!id) return Promise.reject(new Error('用户 ID 不能为空'))
  return request.get(`${DM_BASE}/permissions/${id}`)
}

/**
 * 发送私信（TEXT / IMAGE）。
 * 仅传协议允许字段 { peerId, clientMsgId, type, text? | mediaId? }，严禁多余字段。
 */
export function sendMessage(payload) {
  const body = buildSendPayload(payload)
  return request.post(`${DM_BASE}/messages`, body)
}

/** 撤回消息（≤120s 数据库同源时间） */
export function recallMessage(messageId) {
  const id = asIdString(messageId)
  if (!id) return Promise.reject(new Error('消息 ID 不能为空'))
  return request.post(`${DM_BASE}/messages/${id}/recall`)
}

/** 单调推进阅读游标 → { lastReadId, unreadCount } */
export function markConversationRead(conversationId, lastReadId) {
  const id = asIdString(conversationId)
  const readId = asIdString(lastReadId)
  if (!id) return Promise.reject(new Error('会话 ID 不能为空'))
  if (!readId) return Promise.reject(new Error('lastReadId 不能为空'))
  return request.put(`${DM_BASE}/conversations/${id}/read`, { lastReadId: readId })
}

/** 总未读与分组分项 → { count, primaryUnreadCount, strangerUnreadCount } */
export function getDmUnreadCount() {
  return request.get(`${DM_BASE}/unread-count`)
}

/** 获取接收隐私设置 → { receivePolicy } */
export function getDmSettings() {
  return request.get(`${DM_BASE}/settings`)
}

/** 更新接收隐私设置 { receivePolicy: 'ALL' | 'FOLLOWING_ONLY' | 'NONE' } */
export function updateDmSettings(receivePolicy) {
  return request.put(`${DM_BASE}/settings`, { receivePolicy })
}

/** 黑名单分页列表 → { list, nextCursor, hasMore } */
export function getDmBlocks({ cursor, size = 20 } = {}) {
  const params = { size }
  if (cursor) params.cursor = String(cursor)
  return request.get(`${DM_BASE}/blocks`, { params })
}

/** 幂等拉黑并同事务删除双向关注 */
export function blockUser(peerId) {
  const id = asIdString(peerId)
  if (!id) return Promise.reject(new Error('用户 ID 不能为空'))
  return request.put(`${DM_BASE}/blocks/${id}`)
}

/** 幂等解除本人对目标用户的拉黑 */
export function unblockUser(peerId) {
  const id = asIdString(peerId)
  if (!id) return Promise.reject(new Error('用户 ID 不能为空'))
  return request.delete(`${DM_BASE}/blocks/${id}`)
}

/** 上传私信图片（multipart: file, peerId）→ { mediaId, expiresAt } */
export function uploadDmImage(file, peerId) {
  const id = asIdString(peerId)
  if (!id) return Promise.reject(new Error('用户 ID 不能为空'))
  const form = new FormData()
  form.append('file', file)
  form.append('peerId', id)
  return request.post(`${DM_BASE}/image-uploads`, form)
}

/** 向 Gateway 申请一次性 WebSocket 握手票据（严禁打印 ticket） */
export function requestWsTicket() {
  return request.post(`${DM_BASE}/ws-ticket`)
}

function redirectToLogin() {
  if (typeof window === 'undefined') return
  const path = window.location.pathname
  if (path.startsWith('/login') || path.startsWith('/register')) return
  const redirect = encodeURIComponent(path + window.location.search)
  window.location.href = `/login?redirect=${redirect}`
}

/**
 * 鉴权读取私信图片为 Blob URL。
 * 严格校验 HTTP 200 且 Blob MIME 命中允许的位图白名单；支持传入 AbortSignal 中断在途下载。
 * 调用方在卸载、撤回、切换账号或登出时必须调用 revokeDmImageUrl(url)。
 */
export async function loadDmImage(messageId, { signal } = {}) {
  const id = asIdString(messageId)
  if (!id) {
    const err = new Error('消息 ID 无效')
    err.status = 400
    throw err
  }
  const token = getToken()
  const headers = token ? { Authorization: `Bearer ${token}` } : {}
  const res = await axios.get(`${API_BASE}${DM_BASE}/messages/${id}/image`, {
    responseType: 'blob',
    headers,
    signal,
    validateStatus: () => true,
    timeout: 20000
  })

  if (isValidImageBlobResponse(res)) {
    const url = URL.createObjectURL(res.data)
    return {
      url,
      contentType: String(res.data.type || '').toLowerCase(),
      size: res.data.size
    }
  }

  const parsed = await parseBlobError(res?.data)
  if (res?.status === 401 || parsed?.code === 40101) {
    clearAuth()
    redirectToLogin()
    const err = new Error(parsed?.message || '登录已失效，请重新登录')
    err.status = 401
    err.code = 40101
    throw err
  }

  let fallbackMsg = '图片暂不可用'
  if (res?.status === 403) fallbackMsg = '无权查看该图片'
  else if (res?.status === 404) fallbackMsg = '图片已撤回或不存在'
  else if (res?.status === 503) fallbackMsg = '图片服务暂不可用'

  const err = new Error(parsed?.message || fallbackMsg)
  err.status = res?.status ?? null
  err.code = parsed?.code ?? null
  throw err
}

/** 安全释放 Blob URL */
export function revokeDmImageUrl(url) {
  if (typeof url === 'string' && url.startsWith('blob:') && typeof URL?.revokeObjectURL === 'function') {
    try {
      URL.revokeObjectURL(url)
    } catch {
      /* ignore */
    }
  }
}
