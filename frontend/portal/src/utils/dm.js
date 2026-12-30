/**
 * 私信纯逻辑工具集（无 Vue / Element Plus 依赖，供运行期与 Node 单测共用）。
 * 严禁把明文 JWT、WS 票据或私信正文写入日志或 URL query。
 */

export const DM_WS_PATH = '/api/v1/interaction/dm/ws'
export const DM_WS_PROTOCOL = 'dm.v1'
export const DM_MAX_TEXT_LENGTH = 1000
export const DM_MAX_IMAGE_BYTES = 5 * 1024 * 1024
export const DM_ALLOWED_IMAGE_EXT = new Set(['jpg', 'jpeg', 'png', 'webp', 'gif'])
export const DM_ALLOWED_IMAGE_MIME = new Set(['image/jpeg', 'image/png', 'image/webp', 'image/gif'])
export const DM_RECONNECT_DELAYS_MS = [1000, 2000, 4000, 8000, 16000, 30000]
export const DM_PING_INTERVAL_MS = 25000
export const DM_HEARTBEAT_TIMEOUT_MS = 60000
export const DM_EVENT_DEDUPE_MAX = 500
export const DM_RECALL_WINDOW_MS = 120 * 1000
export const DM_MAX_COMPENSATE_PAGES = 20
export const DM_MAX_BLOB_ERROR_BYTES = 65536

/**
 * 统一把 ID 规范化为十进制字符串（绝不做 Number() 强转，防 JS 安全整数精度丢失）。
 */
export function asIdString(value) {
  if (value === null || value === undefined) return ''
  const s = String(value).trim()
  if (!s) return ''
  if (!/^\d+$/.test(s)) {
    throw new Error('非法 ID 格式')
  }
  return s
}

/**
 * 比较两个十进制正整数字符串 ID：返回 -1 / 0 / 1。
 */
export function compareDecimalId(a, b) {
  const sa = String(a ?? '').trim()
  const sb = String(b ?? '').trim()
  if (!sa && !sb) return 0
  if (!sa) return -1
  if (!sb) return 1
  if (/^\d+$/.test(sa) && /^\d+$/.test(sb)) {
    const ba = BigInt(sa)
    const bb = BigInt(sb)
    if (ba < bb) return -1
    if (ba > bb) return 1
    return 0
  }
  return sa.localeCompare(sb)
}

/**
 * 统计 Unicode 码点数（与后端 String.codePointCount 对齐）。
 */
export function countCodePoints(text) {
  if (!text) return 0
  return Array.from(text).length
}

/**
 * 严格构造发送消息请求体：仅允许协议字段，绝不附加多余/越权字段。
 */
export function buildSendPayload({ peerId, clientMsgId, type, text, mediaId }) {
  const cleanPeerId = asIdString(peerId)
  if (!cleanPeerId) {
    throw new Error('peerId 不能为空')
  }
  const cleanClientMsgId = String(clientMsgId || '').trim().toLowerCase()
  if (!cleanClientMsgId) {
    throw new Error('clientMsgId 不能为空')
  }
  const normalizedType = String(type || '').trim().toUpperCase()
  if (normalizedType === 'TEXT') {
    const normalizedText = String(text ?? '').replace(/\r\n?/g, '\n')
    return {
      peerId: cleanPeerId,
      clientMsgId: cleanClientMsgId,
      type: 'TEXT',
      text: normalizedText
    }
  }
  if (normalizedType === 'IMAGE') {
    const cleanMediaId = asIdString(mediaId)
    if (!cleanMediaId) {
      throw new Error('mediaId 不能为空')
    }
    return {
      peerId: cleanPeerId,
      clientMsgId: cleanClientMsgId,
      type: 'IMAGE',
      mediaId: cleanMediaId
    }
  }
  throw new Error('不支持的消息类型')
}

/**
 * 生成客户端幂等 UUID（小写标准格式）。
 */
export function generateClientMsgId() {
  if (typeof globalThis.crypto?.randomUUID === 'function') {
    return globalThis.crypto.randomUUID().toLowerCase()
  }
  // 兼容无 randomUUID 环境，使用 getRandomValues
  const bytes = new Uint8Array(16)
  if (typeof globalThis.crypto?.getRandomValues === 'function') {
    globalThis.crypto.getRandomValues(bytes)
  } else {
    for (let i = 0; i < 16; i += 1) {
      bytes[i] = Math.floor(Math.random() * 256)
    }
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}

/**
 * 校验待上传私信图片文件（扩展名、MIME、大小）。
 */
export function validateDmImageFile(file) {
  if (!file) return { ok: false, message: '请选择图片文件' }
  const name = String(file.name || '')
  const dot = name.lastIndexOf('.')
  const ext = dot >= 0 ? name.slice(dot + 1).toLowerCase() : ''
  if (!ext || !DM_ALLOWED_IMAGE_EXT.has(ext)) {
    return { ok: false, message: '仅支持 jpg、jpeg、png、webp、gif 格式图片' }
  }
  const mime = String(file.type || '').toLowerCase()
  if (!DM_ALLOWED_IMAGE_MIME.has(mime)) {
    return { ok: false, message: '不支持的图片类型，请上传标准图片文件' }
  }
  if (!Number.isFinite(file.size) || file.size <= 0) {
    return { ok: false, message: '图片文件为空' }
  }
  if (file.size > DM_MAX_IMAGE_BYTES) {
    return { ok: false, message: '图片大小不能超过 5MB' }
  }
  return { ok: true, message: '' }
}

/**
 * 校验私有图片 Blob 响应（严格收敛至允许的位图 MIME 白名单，拒绝 SVG 与 JSON/空 Blob）。
 */
export function isValidImageBlobResponse(res) {
  if (!res || res.status !== 200) return false
  const blob = res.data
  if (!blob) return false
  const blobType = String(blob.type || '').toLowerCase().trim()
  if (!DM_ALLOWED_IMAGE_MIME.has(blobType)) return false
  if (typeof blob.size === 'number' && blob.size <= 0) return false
  return true
}

/**
 * 安全解析错误 Blob JSON（超过 64 KiB 上限直接返回降级错误对象，避免内存/解析放大）。
 */
export async function parseBlobError(blob, maxBytes = DM_MAX_BLOB_ERROR_BYTES) {
  if (!blob || typeof blob.text !== 'function') return null
  if (typeof blob.size === 'number' && blob.size > maxBytes) {
    return { code: null, message: '图片暂不可用' }
  }
  const type = String(blob.type || '').toLowerCase().trim()
  if (!type.includes('json') && !type.startsWith('text/')) return null
  try {
    const raw = await blob.text()
    if (raw.length > maxBytes) {
      return { code: null, message: '图片暂不可用' }
    }
    const parsed = JSON.parse(raw)
    if (parsed && typeof parsed === 'object') {
      return { code: parsed.code ?? null, message: parsed.message || '' }
    }
  } catch {
    return null
  }
  return null
}

/**
 * 构造同源 WebSocket 地址（严禁附加任何查询串/JWT/票据）。
 */
export function buildDmWsUrl(loc = globalThis.location) {
  const protocol = loc?.protocol === 'https:' ? 'wss:' : 'ws:'
  const host = loc?.host || 'localhost:5173'
  return `${protocol}//${host}${DM_WS_PATH}`
}

/**
 * 构造 WebSocket 子协议数组（仅包含 dm.v1 与一次性票据 ticket.<ticket>）。
 */
export function buildDmWsProtocols(ticket) {
  const clean = String(ticket || '').trim()
  if (!clean || /\s/.test(clean)) {
    throw new Error('WS 票据无效')
  }
  return [DM_WS_PROTOCOL, `ticket.${clean}`]
}

/**
 * 指数退避重连间隔（1/2/4/8/16/30s + ±20% 随机抖动）。
 */
export function computeReconnectDelay(attempt, randomFn = Math.random) {
  const idx = Math.min(Math.max(0, attempt), DM_RECONNECT_DELAYS_MS.length - 1)
  const base = DM_RECONNECT_DELAYS_MS[idx]
  const jitter = (randomFn() * 0.4 - 0.2) * base
  return Math.max(200, Math.round(base + jitter))
}

/**
 * 基于有限容量集合的 eventId 去重器。
 */
export function createEventDeduper(maxSize = DM_EVENT_DEDUPE_MAX) {
  const seen = new Set()
  const order = []
  return {
    markAndCheck(eventId) {
      if (!eventId) return false
      const key = String(eventId)
      if (seen.has(key)) return true
      seen.add(key)
      order.push(key)
      if (order.length > maxSize) {
        const oldest = order.shift()
        seen.delete(oldest)
      }
      return false
    },
    clear() {
      seen.clear()
      order.length = 0
    },
    size() {
      return seen.size
    }
  }
}

/**
 * 举报目标 ID 透传：纯数字字符串保持字符串原样，避免 > MAX_SAFE_INTEGER 精度丢失。
 */
export function normalizeReportTargetId(targetId) {
  if (typeof targetId === 'string') {
    return targetId.trim()
  }
  return targetId
}

/**
 * 未读角标文案：0 隐藏，>99 封顶 99+。
 */
export function formatUnreadBadge(count) {
  const n = Number(count) || 0
  if (n <= 0) return ''
  return n > 99 ? '99+' : String(Math.floor(n))
}

/**
 * 判断消息当前是否仍处于撤回窗口内（以服务端下发的 recallDeadline 为准）。
 */
export function isWithinRecallWindow(msg, nowMs = Date.now()) {
  if (!msg || msg.recalledAt) return false
  if (msg.recallDeadline) {
    const deadlineMs = Date.parse(msg.recallDeadline)
    if (!Number.isNaN(deadlineMs)) {
      return nowMs <= deadlineMs
    }
  }
  if (msg.createdAt) {
    const createdMs = Date.parse(msg.createdAt)
    if (!Number.isNaN(createdMs)) {
      return nowMs - createdMs <= DM_RECALL_WINDOW_MS
    }
  }
  return false
}

/**
 * 合并消息列表并按十进制 ID 正序排列，确保撤回状态绝不被迟到的未撤回创建数据覆盖。
 */
export function mergeMessagesAscending(existing, incoming) {
  const map = new Map()
  for (const item of existing || []) {
    if (item?.id != null) {
      map.set(String(item.id), item)
    }
  }
  for (const item of incoming || []) {
    if (item?.id == null) continue
    const key = String(item.id)
    const prev = map.get(key)
    if (prev?.recalledAt && !item.recalledAt) {
      // 撤回状态优先，拒绝回退
      continue
    }
    map.set(key, item)
  }
  return Array.from(map.values()).sort((a, b) => compareDecimalId(a.id, b.id))
}

/**
 * 依据单侧清除水位（clearedUpToId）过滤本地残留旧消息：保留 ID 严格大于水位的消息。
 */
export function filterMessagesAfterClearMark(messages, clearedUpToId) {
  if (!Array.isArray(messages) || messages.length === 0) return []
  const mark = String(clearedUpToId ?? '').trim()
  if (!mark || !/^\d+$/.test(mark) || BigInt(mark) <= 0n) {
    return messages
  }
  return messages.filter((m) => m?.id != null && compareDecimalId(m.id, mark) > 0)
}

/**
 * 断线重连 / 跨端状态校验时的可见消息集收敛纯函数：
 * - 服务端返回空页（list.length === 0）：说明会话已在另一端单侧清除/隐藏，返回 cleared: true；
 * - 服务端 hasMore === false：以服务端权威全量可见页重置，剔除本地残留的已清除旧历史；
 * - 服务端 hasMore === true：
 *   - 若本地最新消息早于服务端最旧可见消息（存在断层），或本地在服务端窗口区间内出现已消失的消息（跨端清除水位变化），以服务端最新页重置；
 *   - 否则保留已上拉加载的更早历史并正序合并。
 */
export function reconcileRevalidatedMessages(existing, latestPage) {
  const safeExisting = Array.isArray(existing) ? existing : []
  const latestList = mergeMessagesAscending([], latestPage?.list || [])
  const hasMore = Boolean(latestPage?.hasMore)

  if (latestList.length === 0) {
    return { cleared: true, reset: true, messages: [] }
  }

  const latestIds = new Set(latestList.map((m) => String(m.id)))

  if (!hasMore) {
    const overlappingExisting = safeExisting.filter((m) => m?.id != null && latestIds.has(String(m.id)))
    return {
      cleared: false,
      reset: true,
      messages: mergeMessagesAscending(overlappingExisting, latestList)
    }
  }

  if (safeExisting.length === 0) {
    return { cleared: false, reset: true, messages: latestList }
  }

  const sortedExisting = mergeMessagesAscending([], safeExisting)
  const earliestServerId = String(latestList[0].id)
  const latestServerId = String(latestList[latestList.length - 1].id)
  const latestLocalId = String(sortedExisting[sortedExisting.length - 1].id)

  const hasWindowGap = compareDecimalId(latestLocalId, earliestServerId) < 0
  const hasMissingInServerWindow = sortedExisting.some((m) => {
    const id = String(m.id)
    return (
      compareDecimalId(id, earliestServerId) >= 0 &&
      compareDecimalId(id, latestServerId) <= 0 &&
      !latestIds.has(id)
    )
  })

  if (hasWindowGap || hasMissingInServerWindow) {
    const overlappingExisting = sortedExisting.filter((m) => latestIds.has(String(m.id)))
    return {
      cleared: false,
      reset: true,
      messages: mergeMessagesAscending(overlappingExisting, latestList)
    }
  }

  return {
    cleared: false,
    reset: false,
    messages: mergeMessagesAscending(sortedExisting, latestList)
  }
}

/**
 * 将后端错误码/HTTP 状态映射为友好的私信提示。
 */
export function getDmErrorStatus(err) {
  return err?.response?.status ?? null
}

export function getDmErrorCode(err) {
  return err?.bizCode ?? err?.response?.data?.code ?? null
}
