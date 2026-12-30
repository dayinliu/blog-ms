<script setup>
import { ref, computed, watch, nextTick, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import ConversationList from '@/components/dm/ConversationList.vue'
import MessageThread from '@/components/dm/MessageThread.vue'
import MessageComposer from '@/components/dm/MessageComposer.vue'
import ReportDialog from '@/components/ReportDialog.vue'
import {
  getConversations,
  getStrangerSummary,
  getMessages,
  clearConversation,
  getPermission,
  sendMessage,
  recallMessage,
  markConversationRead,
  getDmBlocks,
  blockUser,
  unblockUser,
  uploadDmImage
} from '@/api/dm'
import { loadDmSticker } from '@/utils/dmEmoji'
import { getToken } from '@/api/request'
import { getPublicUser } from '@/api/user'
import { useAuthStore } from '@/stores/auth'
import { useDmStore } from '@/stores/dm'
import {
  asIdString,
  compareDecimalId,
  generateClientMsgId,
  mergeMessagesAscending,
  filterMessagesAfterClearMark,
  reconcileRevalidatedMessages,
  DM_MAX_COMPENSATE_PAGES,
  getDmErrorStatus,
  getDmErrorCode
} from '@/utils/dm'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const dmStore = useDmStore()

const convListRef = ref(null)
const threadRef = ref(null)

const currentUserId = computed(() => String(auth.user?.id ?? ''))

/* ---- 视口检测（桌面双栏 / 移动单列） ---- */
const isMobile = ref(typeof window !== 'undefined' ? window.innerWidth <= 768 : false)
function updateViewport() {
  isMobile.value = window.innerWidth <= 768
}

/* ---- 会话列表与陌生人折叠状态 ---- */
const box = ref('PRIMARY') // PRIMARY | STRANGER
const conversations = ref([])
const convCursor = ref(null)
const convHasMore = ref(false)
const convLoading = ref(false)
const convLoadingMore = ref(false)
const strangerSummary = ref({ count: 0, unreadCount: 0, latestSummary: null })
const savedListScrollTop = ref(0)

/* ---- 黑名单缓存（用于头部「拉黑/解除拉黑」文案） ---- */
const blockedIds = ref(new Set())

/* ---- 当前激活会话 / 新建私信草稿 ---- */
const activeConversationId = ref('')
const activeConversation = ref(null)
const activePeerId = ref('')
const activePeer = ref(null)
const activePermission = ref({ canText: false, canImage: false, reason: null, unlocked: false })
const threadNotFound = ref('')

const messages = ref([])
const messagesLoading = ref(false)
const messagesLoadingMore = ref(false)
const messagesHasMore = ref(false)
const oldestMessageId = ref('')

const drafts = new Map()
const draftText = ref('')
const sending = ref(false)
const uploading = ref(false)
const pendingRetry = ref(null)
const pendingMessages = ref([])

/* ---- 举报弹窗 ---- */
const reportVisible = ref(false)
const reportTargetId = ref('')
const reportTargetLabel = ref('')

let threadSeq = 0
let convSeq = 0
let skipNextRouteOpenConvId = ''
let listUnsub = null
let reconnUnsub = null

const hasActivePane = computed(() => Boolean(activeConversationId.value || activePeerId.value || threadNotFound.value))
const showMobileDetail = computed(() => isMobile.value && hasActivePane.value)
const showMobileList = computed(() => !isMobile.value || !hasActivePane.value)
const isBlockedByMe = computed(() => activePeerId.value ? blockedIds.value.has(activePeerId.value) : false)

function draftKey() {
  if (activePeerId.value) return `peer:${activePeerId.value}`
  if (activeConversationId.value) return `conv:${activeConversationId.value}`
  return ''
}

function saveCurrentDraft() {
  const key = draftKey()
  if (!key) return
  if (draftText.value) drafts.set(key, draftText.value)
  else drafts.delete(key)
}

function loadDraftFor(key) {
  draftText.value = key ? (drafts.get(key) || '') : ''
}

/* ---- 清理会话态（切号/登出/删除） ---- */
function clearActiveThread({ clearDraft = false } = {}) {
  threadSeq += 1
  if (clearDraft) {
    const key = draftKey()
    if (key) drafts.delete(key)
    draftText.value = ''
  }
  activeConversationId.value = ''
  activeConversation.value = null
  activePeerId.value = ''
  activePeer.value = null
  activePermission.value = { canText: false, canImage: false, reason: null, unlocked: false }
  threadNotFound.value = ''
  messages.value = []
  messagesHasMore.value = false
  oldestMessageId.value = ''
  pendingRetry.value = null
  pendingMessages.value = []
  sending.value = false
  uploading.value = false
}

function clearAllState() {
  drafts.clear()
  clearActiveThread({ clearDraft: true })
  conversations.value = []
  convCursor.value = null
  convHasMore.value = false
  strangerSummary.value = { count: 0, unreadCount: 0, latestSummary: null }
  blockedIds.value = new Set()
  box.value = 'PRIMARY'
  savedListScrollTop.value = 0
}

/* ---- 拉取列表 / 摘要 / 黑名单 ---- */
async function loadStrangerSummary() {
  try {
    const data = await getStrangerSummary()
    strangerSummary.value = {
      count: Number(data?.count) || 0,
      unreadCount: Number(data?.unreadCount) || 0,
      latestSummary: data?.latestSummary || null
    }
  } catch {
    /* 静默 */
  }
}

async function loadBlockedIds() {
  const nextSet = new Set()
  try {
    let cursor = undefined
    for (let i = 0; i < 5; i += 1) {
      const data = await getDmBlocks({ cursor, size: 100 })
      const list = Array.isArray(data?.list) ? data.list : []
      for (const item of list) {
        if (item?.blockedId != null) nextSet.add(String(item.blockedId))
      }
      if (!data?.hasMore || !data?.nextCursor) break
      cursor = data.nextCursor
    }
    blockedIds.value = nextSet
  } catch {
    /* 静默 */
  }
}

async function loadConversations({ append = false, targetBox = box.value } = {}) {
  const seq = ++convSeq
  if (append) {
    if (!convHasMore.value || !convCursor.value || convLoadingMore.value) return
    convLoadingMore.value = true
  } else {
    convLoading.value = true
  }
  try {
    const data = await getConversations({
      box: targetBox,
      cursor: append ? convCursor.value : undefined,
      size: 20
    })
    if (seq !== convSeq) return
    const list = Array.isArray(data?.list) ? data.list : []
    if (append) {
      const seen = new Set(conversations.value.map((c) => String(c.conversationId)))
      conversations.value = [...conversations.value, ...list.filter((c) => !seen.has(String(c.conversationId)))]
    } else {
      conversations.value = list
    }
    convCursor.value = data?.nextCursor || null
    convHasMore.value = Boolean(data?.hasMore)

    if (activeConversationId.value) {
      const matched = conversations.value.find(
        (c) => String(c.conversationId) === activeConversationId.value
      )
      if (matched) {
        activeConversation.value = matched
        if (!activePeerId.value && matched.peerId != null) {
          activePeerId.value = String(matched.peerId)
        }
        if (matched.clearedUpToId != null && messages.value.length) {
          const filtered = filterMessagesAfterClearMark(messages.value, matched.clearedUpToId)
          if (filtered.length !== messages.value.length) {
            messages.value = filtered
            oldestMessageId.value = filtered[0]?.id != null ? String(filtered[0].id) : ''
          }
        }
      }
    }
  } catch {
    /* 拦截器已提示 */
  } finally {
    if (seq === convSeq) {
      convLoading.value = false
      convLoadingMore.value = false
    }
  }
}

async function findConversationByIdAcrossBoxes(convId) {
  const local = conversations.value.find((c) => String(c.conversationId) === convId)
  if (local) return local
  for (const targetBox of ['PRIMARY', 'STRANGER']) {
    try {
      const data = await getConversations({ box: targetBox, size: 100 })
      const hit = (data?.list || []).find((c) => String(c.conversationId) === convId)
      if (hit) return hit
    } catch {
      /* ignore */
    }
  }
  return null
}

async function findConversationByPeerId(peerId) {
  const local = conversations.value.find((c) => String(c.peerId) === peerId)
  if (local) return local
  for (const targetBox of ['PRIMARY', 'STRANGER']) {
    try {
      const data = await getConversations({ box: targetBox, size: 100 })
      const hit = (data?.list || []).find((c) => String(c.peerId) === peerId)
      if (hit) return hit
    } catch {
      /* ignore */
    }
  }
  return null
}

async function loadPeerInfo(peerId) {
  if (!peerId) return
  try {
    const data = await getPublicUser(peerId)
    if (activePeerId.value === peerId) {
      activePeer.value = data
    }
  } catch {
    /* 允许退回 conversation 自带昵称/头像 */
  }
}

async function loadPermission(peerId) {
  if (!peerId) return
  try {
    const data = await getPermission(peerId)
    if (activePeerId.value === peerId) {
      activePermission.value = {
        canText: Boolean(data?.canText),
        canImage: Boolean(data?.canImage),
        reason: data?.reason || null,
        unlocked: Boolean(data?.unlocked)
      }
    }
  } catch (err) {
    if (activePeerId.value === peerId) {
      activePermission.value = {
        canText: false,
        canImage: false,
        reason: err?.response?.data?.message || err?.message || '当前无法发送消息',
        unlocked: false
      }
    }
  }
}

/* ---- 阅读游标 ---- */
async function markReadIfNeeded(convId, list) {
  if (!convId || !Array.isArray(list) || !list.length) return
  const latest = list[list.length - 1]
  const latestId = latest?.id != null ? String(latest.id) : ''
  if (!latestId) return
  const conv = activeConversation.value
  const lastReadId = conv?.lastReadId != null ? String(conv.lastReadId) : '0'
  if (compareDecimalId(latestId, lastReadId) <= 0 && !(Number(conv?.unreadCount) > 0)) {
    return
  }
  try {
    const result = await markConversationRead(convId, latestId)
    if (activeConversation.value && String(activeConversation.value.conversationId) === convId) {
      activeConversation.value.lastReadId = String(result?.lastReadId ?? latestId)
      activeConversation.value.unreadCount = Number(result?.unreadCount) || 0
    }
    const row = conversations.value.find((c) => String(c.conversationId) === convId)
    if (row) {
      row.lastReadId = String(result?.lastReadId ?? latestId)
      row.unreadCount = Number(result?.unreadCount) || 0
    }
    loadStrangerSummary()
    dmStore.refreshUnread()
  } catch {
    /* 静默 */
  }
}

/* ---- 加载会话详情与历史 ---- */
async function openConversationById(rawConvId) {
  let convId = ''
  try {
    convId = asIdString(rawConvId)
  } catch {
    convId = ''
  }
  if (!convId) {
    clearActiveThread()
    threadNotFound.value = '会话不存在或地址无效'
    return
  }

  saveCurrentDraft()
  const seq = ++threadSeq
  activePermission.value = { canText: false, canImage: false, reason: null, unlocked: false }
  activeConversationId.value = convId
  activeConversation.value = conversations.value.find((c) => String(c.conversationId) === convId) || null
  activePeerId.value = activeConversation.value?.peerId ? String(activeConversation.value.peerId) : ''
  activePeer.value = null
  threadNotFound.value = ''
  messages.value = []
  messagesHasMore.value = false
  oldestMessageId.value = ''
  pendingRetry.value = null
  pendingMessages.value = []
  sending.value = false
  uploading.value = false
  messagesLoading.value = true

  try {
    const page = await getMessages(convId, { size: 30 })
    if (seq !== threadSeq) return
    const list = mergeMessagesAscending([], page?.list || [])
    messages.value = list
    messagesHasMore.value = Boolean(page?.hasMore)
    oldestMessageId.value = page?.nextCursor ? String(page.nextCursor) : (list[0]?.id ? String(list[0].id) : '')

    // 若列表尚未含此会话，补查两分组元数据（用于获取 peerId、昵称、状态）
    if (!activeConversation.value) {
      const found = await findConversationByIdAcrossBoxes(convId)
      if (seq !== threadSeq) return
      if (found) {
        activeConversation.value = found
        activePeerId.value = found.peerId != null ? String(found.peerId) : ''
      }
    }
    // 仍无 peerId 时从历史消息推导
    if (!activePeerId.value && list.length) {
      const sample = list[0]
      activePeerId.value =
        String(sample.senderId) === currentUserId.value
          ? String(sample.recipientId)
          : String(sample.senderId)
    }

    loadDraftFor(draftKey())
    await threadRef.value?.scrollToBottom('auto')
    if (activePeerId.value) {
      loadPeerInfo(activePeerId.value)
      loadPermission(activePeerId.value)
    }
    markReadIfNeeded(convId, list)
  } catch (err) {
    if (seq !== threadSeq) return
    const status = getDmErrorStatus(err)
    const code = getDmErrorCode(err)
    messages.value = []
    activeConversation.value = null
    activePeerId.value = ''
    if (status === 404 || code === 40401) {
      threadNotFound.value = '会话不存在或无权查看'
    } else {
      threadNotFound.value = err?.response?.data?.message || err?.message || '加载会话失败'
    }
  } finally {
    if (seq === threadSeq) {
      messagesLoading.value = false
    }
  }
}

async function openDraftForPeer(rawPeerId) {
  let peerId = ''
  try {
    peerId = asIdString(rawPeerId)
  } catch {
    peerId = ''
  }
  if (!peerId) {
    clearActiveThread()
    return
  }
  if (peerId === currentUserId.value) {
    ElMessage.warning('不能给自己发送私信')
    router.replace('/messages')
    return
  }

  saveCurrentDraft()
  const lookupSeq = ++threadSeq
  const existing = await findConversationByPeerId(peerId)
  if (lookupSeq !== threadSeq) return
  if (existing?.conversationId) {
    router.replace(`/messages/${existing.conversationId}`)
    return
  }

  clearActiveThread()
  const mySeq = threadSeq
  activePeerId.value = peerId
  activePermission.value = { canText: false, canImage: false, reason: null, unlocked: false }
  loadDraftFor(`peer:${peerId}`)
  await Promise.all([loadPeerInfo(peerId), loadPermission(peerId)])
  if (mySeq !== threadSeq) return
}

async function loadEarlierMessages() {
  if (!activeConversationId.value || !messagesHasMore.value || messagesLoadingMore.value || !oldestMessageId.value) {
    return
  }
  const seq = threadSeq
  const convId = activeConversationId.value
  const metrics = threadRef.value?.getScrollMetrics() || { scrollHeight: 0, scrollTop: 0 }
  messagesLoadingMore.value = true
  try {
    const page = await getMessages(convId, { beforeId: oldestMessageId.value, size: 30 })
    if (seq !== threadSeq || activeConversationId.value !== convId) return
    const incoming = page?.list || []
    messages.value = mergeMessagesAscending(messages.value, incoming)
    messagesHasMore.value = Boolean(page?.hasMore)
    oldestMessageId.value = page?.nextCursor
      ? String(page.nextCursor)
      : (messages.value[0]?.id ? String(messages.value[0].id) : '')
    await threadRef.value?.restoreAnchorAfterPrepend(metrics.scrollHeight, metrics.scrollTop)
  } catch {
    /* 拦截器已提示 */
  } finally {
    if (seq === threadSeq) {
      messagesLoadingMore.value = false
    }
  }
}

async function compensateActiveConversation({ revalidateLatest = false } = {}) {
  const convId = activeConversationId.value
  if (!convId || threadNotFound.value) return
  const seq = threadSeq
  const metrics = threadRef.value?.getScrollMetrics() || { nearBottom: true }
  try {
    const lastId = messages.value.length ? String(messages.value[messages.value.length - 1].id) : ''
    if (lastId) {
      let cursorId = lastId
      let hasNewIncoming = false
      for (let p = 0; p < DM_MAX_COMPENSATE_PAGES; p += 1) {
        const page = await getMessages(convId, { afterId: cursorId, size: 100 })
        if (seq !== threadSeq || activeConversationId.value !== convId) return
        const incoming = Array.isArray(page?.list) ? page.list : []
        if (!incoming.length) break
        hasNewIncoming = true
        messages.value = mergeMessagesAscending(messages.value, incoming)
        const tailId = incoming[incoming.length - 1]?.id != null ? String(incoming[incoming.length - 1].id) : ''
        if (!tailId || compareDecimalId(tailId, cursorId) <= 0) break
        cursorId = tailId
        if (page?.hasMore !== true) break
      }
      if (hasNewIncoming) {
        if (metrics.nearBottom) {
          await threadRef.value?.scrollToBottom('smooth')
        }
        markReadIfNeeded(convId, messages.value)
      }
    } else if (!revalidateLatest) {
      // 当前已打开会话 messages 为空且收到 MESSAGE_CREATED 等补偿信号时，直接拉取最新消息页
      const latestPage = await getMessages(convId, { size: 30 })
      if (seq !== threadSeq || activeConversationId.value !== convId) return
      const incoming = Array.isArray(latestPage?.list) ? latestPage.list : []
      if (incoming.length) {
        messages.value = mergeMessagesAscending([], incoming)
        messagesHasMore.value = Boolean(latestPage?.hasMore)
        oldestMessageId.value = latestPage?.nextCursor
          ? String(latestPage.nextCursor)
          : (messages.value[0]?.id ? String(messages.value[0].id) : '')
        await threadRef.value?.scrollToBottom('smooth')
        markReadIfNeeded(convId, messages.value)
      }
    }
    if (revalidateLatest) {
      const latestPage = await getMessages(convId, { size: 30 })
      if (seq !== threadSeq || activeConversationId.value !== convId) return
      const reconciled = reconcileRevalidatedMessages(messages.value, latestPage)
      if (reconciled.cleared) {
        const prevPeerId = activePeerId.value
        drafts.delete(`conv:${convId}`)
        if (prevPeerId) drafts.delete(`peer:${prevPeerId}`)
        conversations.value = conversations.value.filter((c) => String(c.conversationId) !== convId)
        clearActiveThread({ clearDraft: true })
        await Promise.all([loadStrangerSummary(), dmStore.refreshUnread(), loadConversations({ targetBox: box.value })])
        router.replace('/messages')
        return
      }
      const filtered = filterMessagesAfterClearMark(
        reconciled.messages,
        activeConversation.value?.clearedUpToId
      )
      const changedByClearMark = filtered.length !== reconciled.messages.length
      messages.value = filtered
      if (reconciled.reset || changedByClearMark) {
        messagesHasMore.value = Boolean(latestPage?.hasMore)
        oldestMessageId.value = latestPage?.nextCursor && !changedByClearMark
          ? String(latestPage.nextCursor)
          : (filtered[0]?.id ? String(filtered[0].id) : '')
      }
      markReadIfNeeded(convId, messages.value)
    }
  } catch (err) {
    const status = getDmErrorStatus(err)
    const code = getDmErrorCode(err)
    if ((status === 404 || code === 40401) && seq === threadSeq && activeConversationId.value === convId) {
      messages.value = []
      activeConversation.value = null
      threadNotFound.value = '会话已被删除或不可访问'
    }
  }
}

/* ---- 交互：选择会话 / 切换陌生人分组 / 返回 ---- */
function onSelectConversation(item) {
  if (!item?.conversationId) return
  if (isMobile.value) {
    savedListScrollTop.value = convListRef.value?.getScrollTop?.() || 0
  }
  const convId = String(item.conversationId)
  if (String(route.params.conversationId || '') === convId) {
    openConversationById(convId)
    return
  }
  router.push(`/messages/${convId}`)
}

async function onToggleBox(nextBox) {
  if (nextBox !== 'PRIMARY' && nextBox !== 'STRANGER') return
  box.value = nextBox
  convCursor.value = null
  convHasMore.value = false
  await loadConversations({ targetBox: nextBox })
  if (nextBox === 'PRIMARY') {
    loadStrangerSummary()
  }
  // discipline: 展开陌生人列表绝不清除未读
}

function onBackToList() {
  saveCurrentDraft()
  clearActiveThread()
  router.push('/messages').then(() => {
    nextTick(() => {
      convListRef.value?.setScrollTop?.(savedListScrollTop.value)
    })
  })
}

async function refreshAllLists() {
  await Promise.all([
    loadConversations({ targetBox: box.value }),
    loadStrangerSummary(),
    dmStore.refreshUnread(),
    loadBlockedIds()
  ])
  if (activePeerId.value) {
    loadPermission(activePeerId.value)
  }
}

/* ---- 发送与幂等重试 ---- */
function upsertPending(item) {
  const idx = pendingMessages.value.findIndex((p) => p.clientMsgId === item.clientMsgId)
  if (idx >= 0) pendingMessages.value.splice(idx, 1, item)
  else pendingMessages.value.push(item)
}

function removePending(clientMsgId) {
  pendingMessages.value = pendingMessages.value.filter((p) => p.clientMsgId !== clientMsgId)
}

// 请求拦截器从 localStorage 读取凭据，其他标签页可能已切换账号。
function isCurrentSession() {
  if (auth.token && auth.token === getToken()) return true
  ElMessage.warning('登录状态已变化，请刷新页面后重试')
  return false
}

async function executeSend(attempt) {
  const seq = threadSeq
  const targetConvId = activeConversationId.value
  const targetPeerId = String(attempt.peerId || '')
  const targetDraftKey = targetPeerId
    ? `peer:${targetPeerId}`
    : (targetConvId ? `conv:${targetConvId}` : '')
  const isStillActive = () => seq === threadSeq

  sending.value = true
  pendingRetry.value = null
  upsertPending({ ...attempt, failed: false })
  await threadRef.value?.scrollToBottom('smooth')

  try {
    if (!isStillActive()) return
    if (!isCurrentSession()) {
      removePending(attempt.clientMsgId)
      return
    }
    const sent = await sendMessage({
      peerId: attempt.peerId,
      clientMsgId: attempt.clientMsgId,
      type: attempt.type,
      ...(attempt.type === 'TEXT' ? { text: attempt.text } : { mediaId: attempt.mediaId })
    })
    if (attempt.type === 'TEXT' && targetDraftKey) {
      drafts.delete(targetDraftKey)
    }
    if (!isStillActive()) {
      // 用户已切换至其他会话：严禁修改当前会话的 messages / draftText / pendingRetry
      await Promise.all([
        loadConversations({ targetBox: box.value }),
        loadStrangerSummary(),
        dmStore.refreshUnread()
      ])
      return
    }
    removePending(attempt.clientMsgId)
    if (attempt.type === 'TEXT') {
      draftText.value = ''
    }
    const convId = sent?.conversationId ? String(sent.conversationId) : targetConvId
    if (sent?.id != null) {
      messages.value = mergeMessagesAscending(messages.value, [sent])
      await threadRef.value?.scrollToBottom('smooth')
    }
    // 陌生人回复后自动晋升主列表；刷新会话列表、摘要、未读与权限
    if (!activeConversationId.value && convId) {
      activeConversationId.value = convId
      skipNextRouteOpenConvId = convId
      try {
        await router.replace(`/messages/${convId}`)
        await nextTick()
      } finally {
        if (skipNextRouteOpenConvId === convId) {
          skipNextRouteOpenConvId = ''
        }
      }
    }
    await Promise.all([
      loadConversations({ targetBox: box.value }),
      loadStrangerSummary(),
      dmStore.refreshUnread(),
      loadPermission(targetPeerId)
    ])
  } catch (err) {
    if (!isStillActive()) {
      // 切走会话后绝不把原会话的失败气泡或重试条挂到新会话
      return
    }
    const msg = err?.response?.data?.message || err?.message || '发送失败，请重试'
    upsertPending({ ...attempt, failed: true })
    pendingRetry.value = { ...attempt, error: msg }
    // 若因权限变化（等待/拉黑/隐私）被拒，即时刷新权限
    const status = getDmErrorStatus(err)
    const code = getDmErrorCode(err)
    if (status === 403 || code === 40301) {
      loadPermission(targetPeerId)
    }
  } finally {
    if (isStillActive()) {
      sending.value = false
    }
  }
}

async function onSendText(rawText) {
  if (!activePeerId.value || sending.value || uploading.value || pendingRetry.value) return
  const text = String(rawText ?? '').replace(/\r\n?/g, '\n')
  if (!text.trim()) return
  const attempt = {
    peerId: activePeerId.value,
    clientMsgId: generateClientMsgId(),
    type: 'TEXT',
    text
  }
  await executeSend(attempt)
}

async function onSendSticker(id) {
  if (!activePermission.value.canImage) return
  if (!activePeerId.value || sending.value || uploading.value || pendingRetry.value) return
  const seq = threadSeq
  const peerId = activePeerId.value
  const isStillActive = () => seq === threadSeq
  uploading.value = true
  try {
    let file
    try {
      file = await loadDmSticker(id)
    } catch {
      if (isStillActive()) ElMessage.error('表情包加载失败，请重试')
      return
    }
    if (!isStillActive() || !activePermission.value.canImage || !isCurrentSession()) return
    const uploaded = await uploadDmImage(file, peerId)
    if (!isStillActive() || !activePermission.value.canImage || !isCurrentSession()) return
    const mediaId = uploaded?.mediaId != null ? String(uploaded.mediaId) : ''
    if (!mediaId) {
      ElMessage.error('表情包上传失败，请重试')
      return
    }
    uploading.value = false
    await executeSend({
      peerId,
      clientMsgId: generateClientMsgId(),
      type: 'IMAGE',
      mediaId
    })
  } catch (err) {
    if (!isStillActive()) return
    const status = getDmErrorStatus(err)
    const code = getDmErrorCode(err)
    if (status === 403 || code === 40301) {
      loadPermission(peerId)
    }
  } finally {
    if (isStillActive()) {
      uploading.value = false
    }
  }
}

async function onRetrySend() {
  if (!pendingRetry.value || sending.value || uploading.value) return
  // 严格沿用失败前的同一 clientMsgId
  await executeSend({
    peerId: pendingRetry.value.peerId,
    clientMsgId: pendingRetry.value.clientMsgId,
    type: pendingRetry.value.type,
    ...(pendingRetry.value.type === 'TEXT'
      ? { text: pendingRetry.value.text }
      : { mediaId: pendingRetry.value.mediaId })
  })
}

function onDiscardRetry() {
  if (!pendingRetry.value) return
  removePending(pendingRetry.value.clientMsgId)
  pendingRetry.value = null
}

/* ---- 撤回 / 举报 / 拉黑 / 单侧删除 ---- */
async function onRecallMessage(msg) {
  const id = msg?.id != null ? String(msg.id) : ''
  if (!id) return
  try {
    await ElMessageBox.confirm('确定撤回该条消息吗？撤回后双方将仅看到撤回提示。', '撤回消息', {
      confirmButtonText: '撤回',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }

  try {
    const placeholder = await recallMessage(id)
    applyRecalledLocally(id, placeholder)
    await Promise.all([loadConversations({ targetBox: box.value }), dmStore.refreshUnread()])
    ElMessage.success('消息已撤回')
  } catch {
    /* 拦截器已提示（超过 120 秒等） */
  }
}

function applyRecalledLocally(messageId, placeholder = null) {
  const targetId = String(messageId)
  const idx = messages.value.findIndex((m) => String(m.id) === targetId)
  if (idx >= 0) {
    const prev = messages.value[idx]
    messages.value.splice(idx, 1, {
      ...prev,
      ...(placeholder || {}),
      text: null,
      mediaId: null,
      imageUrl: null,
      recallDeadline: null,
      recalledAt: placeholder?.recalledAt || new Date().toISOString()
    })
  }
}

function onReportMessage(msg) {
  const id = msg?.id != null ? String(msg.id) : ''
  if (!id) return
  reportTargetId.value = id
  reportTargetLabel.value = ''
  reportVisible.value = true
}

async function onToggleBlock() {
  const peerId = activePeerId.value
  if (!peerId) return
  const blocking = !blockedIds.value.has(peerId)
  const label = activePeer.value?.nickname || activeConversation.value?.peerName || `用户 ${peerId}`
  try {
    await ElMessageBox.confirm(
      blocking
        ? `拉黑 ${label} 后，双方将无法互发私信或关注（会解除现有双向关注）。确定继续吗？`
        : `确定解除对 ${label} 的拉黑吗？（不会自动恢复历史关注）`,
      blocking ? '拉黑对方' : '解除拉黑',
      {
        confirmButtonText: blocking ? '拉黑' : '解除拉黑',
        cancelButtonText: '取消',
        type: blocking ? 'warning' : 'info'
      }
    )
  } catch {
    return
  }

  try {
    if (blocking) {
      await blockUser(peerId)
      const next = new Set(blockedIds.value)
      next.add(peerId)
      blockedIds.value = next
      ElMessage.success('已拉黑对方')
    } else {
      await unblockUser(peerId)
      const next = new Set(blockedIds.value)
      next.delete(peerId)
      blockedIds.value = next
      ElMessage.success('已解除拉黑')
    }
    await Promise.all([loadPermission(peerId), loadConversations({ targetBox: box.value })])
  } catch {
    /* 拦截器已提示 */
  }
}

async function onDeleteConversation(item) {
  const convId = String(item?.conversationId ?? activeConversationId.value ?? '')
  if (!convId) return
  try {
    await ElMessageBox.confirm(
      '仅删除你这边的聊天记录，对方仍可查看。收到新消息后会话会重新出现。',
      '删除会话',
      {
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        type: 'warning'
      }
    )
  } catch {
    return
  }

  try {
    await clearConversation(convId)
    conversations.value = conversations.value.filter((c) => String(c.conversationId) !== convId)
    if (activeConversationId.value === convId) {
      clearActiveThread({ clearDraft: true })
      router.replace('/messages')
    }
    await Promise.all([loadStrangerSummary(), dmStore.refreshUnread(), loadConversations({ targetBox: box.value })])
    ElMessage.success('已删除会话')
  } catch {
    /* 失败保留原会话与用户输入 */
  }
}

function onOpenProfile(peerId) {
  if (!peerId) return
  router.push(`/user/${peerId}`)
}

/* ---- WS 实时事件响应 ---- */
function handleWsEvent(event) {
  const type = String(event?.type || '').toUpperCase()
  const convId = event?.conversationId ? String(event.conversationId) : ''
  const msgId = event?.messageId ? String(event.messageId) : ''

  if (type === 'SESSION_REVOKED') {
    clearAllState()
    return
  }
  if (type === 'MESSAGE_RECALLED') {
    if (msgId) applyRecalledLocally(msgId, { recalledAt: event?.occurredAt || new Date().toISOString() })
    loadConversations({ targetBox: box.value })
    loadStrangerSummary()
    return
  }
  if (type === 'CONVERSATION_CLEARED') {
    if (convId) {
      conversations.value = conversations.value.filter((c) => String(c.conversationId) !== convId)
      if (activeConversationId.value === convId) {
        clearActiveThread({ clearDraft: true })
        router.replace('/messages')
      }
    }
    loadStrangerSummary()
    return
  }
  if (type === 'MESSAGE_CREATED') {
    loadConversations({ targetBox: box.value })
    loadStrangerSummary()
    if (convId && convId === activeConversationId.value) {
      compensateActiveConversation()
      if (activePeerId.value) loadPermission(activePeerId.value)
    }
    return
  }
  if (type === 'READ_UPDATED') {
    loadConversations({ targetBox: box.value })
    loadStrangerSummary()
    return
  }
  if (type === 'PERMISSION_CHANGED') {
    loadBlockedIds()
    loadConversations({ targetBox: box.value })
    loadStrangerSummary()
    if (activePeerId.value) loadPermission(activePeerId.value)
  }
}

function handleWsReconnect() {
  refreshAllLists()
  if (activeConversationId.value) {
    compensateActiveConversation({ revalidateLatest: true })
  }
}

/* ---- 路由与登录态同步 ---- */
watch(
  () => [route.params.conversationId, route.query.peerId],
  ([convId, peerId]) => {
    if (convId) {
      const normalizedConvId = String(convId)
      if (skipNextRouteOpenConvId && skipNextRouteOpenConvId === normalizedConvId) {
        skipNextRouteOpenConvId = ''
        return
      }
      if (
        normalizedConvId === activeConversationId.value &&
        !messagesLoading.value &&
        !threadNotFound.value
      ) {
        return
      }
      openConversationById(convId)
    } else if (peerId) {
      openDraftForPeer(peerId)
    } else {
      saveCurrentDraft()
      clearActiveThread()
    }
  },
  { immediate: true }
)

watch(
  () => [auth.user?.id, auth.token],
  ([newUid, newToken], [oldUid, oldToken]) => {
    if (!newToken || (oldToken && (newToken !== oldToken || String(newUid ?? '') !== String(oldUid ?? '')))) {
      clearAllState()
    }
  }
)

onMounted(() => {
  window.addEventListener('resize', updateViewport)
  loadConversations({ targetBox: box.value })
  loadStrangerSummary()
  loadBlockedIds()
  dmStore.refreshUnread()
  listUnsub = dmStore.onEvent(handleWsEvent)
  reconnUnsub = dmStore.onReconnect(handleWsReconnect)
})

onBeforeUnmount(() => {
  threadSeq += 1
  if (typeof window !== 'undefined') {
    window.removeEventListener('resize', updateViewport)
  }
  if (listUnsub) listUnsub()
  if (reconnUnsub) reconnUnsub()
  drafts.clear()
})
</script>

<template>
  <div class="portal-container">
    <div class="dm-shell" :class="{ 'is-mobile-detail': showMobileDetail }">
      <ConversationList
        v-show="showMobileList"
        ref="convListRef"
        class="dm-shell__list"
        :conversations="conversations"
        :active-conversation-id="activeConversationId"
        :stranger-summary="strangerSummary"
        :box="box"
        :loading="convLoading"
        :loading-more="convLoadingMore"
        :has-more="convHasMore"
        :ws-status="dmStore.wsStatus"
        @select="onSelectConversation"
        @toggle-box="onToggleBox"
        @delete="onDeleteConversation"
        @load-more="loadConversations({ append: true, targetBox: box })"
        @refresh="refreshAllLists"
        @reconnect="dmStore.manualReconnect()"
      />

      <div v-show="!isMobile || showMobileDetail" class="dm-shell__detail">
        <MessageThread
          ref="threadRef"
          :conversation="activeConversation"
          :peer="activePeer"
          :messages="messages"
          :pending-messages="pendingMessages"
          :current-user-id="currentUserId"
          :loading="messagesLoading"
          :loading-more="messagesLoadingMore"
          :has-more="messagesHasMore"
          :is-blocked-by-me="isBlockedByMe"
          :show-back-button="isMobile"
          :not-found-message="threadNotFound"
          @back="onBackToList"
          @load-more="loadEarlierMessages"
          @recall="onRecallMessage"
          @report="onReportMessage"
          @toggle-block="onToggleBlock"
          @delete-conversation="onDeleteConversation(activeConversation)"
          @open-profile="onOpenProfile"
        />

        <MessageComposer
          v-if="activePeerId && !threadNotFound"
          v-model:draft="draftText"
          :peer-id="activePeerId"
          :permission="activePermission"
          :sending="sending"
          :uploading="uploading"
          :pending-retry="pendingRetry"
          :is-mobile="isMobile"
          @send-text="onSendText"
          @send-sticker="onSendSticker"
          @retry="onRetrySend"
          @discard-retry="onDiscardRetry"
        />
      </div>
    </div>

    <ReportDialog
      v-model="reportVisible"
      target-type="MESSAGE"
      :target-id="reportTargetId"
      :target-label="reportTargetLabel"
    />
  </div>
</template>

<style scoped>
.dm-shell {
  display: grid;
  grid-template-columns: 320px minmax(0, 1fr);
  max-width: 1200px;
  height: clamp(520px, calc(100dvh - 140px), 780px);
  margin: 0 auto;
  border: 1px solid #e4ebe9;
  border-radius: 14px;
  background: #fff;
  overflow: hidden;
  box-shadow: 0 2px 10px rgba(15, 46, 42, 0.04);
}

.dm-shell__list {
  min-width: 0;
  min-height: 0;
}

.dm-shell__detail {
  container-type: size;
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  height: 100%;
  overflow: hidden;
}

@media (max-width: 768px) {
  .dm-shell {
    grid-template-columns: minmax(0, 1fr);
    height: calc(100dvh - 124px);
    min-height: 460px;
    border-radius: 12px;
  }
}

@media (max-width: 359px) {
  .dm-shell.is-mobile-detail {
    height: calc(100dvh - 164px);
  }
}
</style>
