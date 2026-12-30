<script setup>
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { ArrowLeft, MoreFilled, RefreshLeft, Warning } from '@element-plus/icons-vue'
import DmImage from '@/components/dm/DmImage.vue'
import { isWithinRecallWindow } from '@/utils/dm'

const props = defineProps({
  conversation: { type: Object, default: null },
  peer: { type: Object, default: null },
  messages: { type: Array, default: () => [] },
  pendingMessages: { type: Array, default: () => [] },
  currentUserId: { type: String, default: '' },
  loading: { type: Boolean, default: false },
  loadingMore: { type: Boolean, default: false },
  hasMore: { type: Boolean, default: false },
  isBlockedByMe: { type: Boolean, default: false },
  showBackButton: { type: Boolean, default: false },
  notFoundMessage: { type: String, default: '' }
})

const emit = defineEmits([
  'back',
  'load-more',
  'recall',
  'report',
  'toggle-block',
  'delete-conversation',
  'open-profile'
])

const scrollRef = ref(null)
const nowTick = ref(Date.now())
let tickTimer = null

onMounted(() => {
  tickTimer = setInterval(() => {
    nowTick.value = Date.now()
  }, 15000)
})

onUnmounted(() => {
  if (tickTimer) clearInterval(tickTimer)
})

const peerId = computed(() =>
  String(props.peer?.id ?? props.conversation?.peerId ?? '')
)

const peerName = computed(
  () =>
    props.peer?.nickname ||
    props.peer?.username ||
    props.conversation?.peerName ||
    (peerId.value ? `用户 ${peerId.value}` : '')
)

const peerAvatar = computed(
  () => props.peer?.avatarUrl || props.conversation?.peerAvatar || undefined
)

function isMine(msg) {
  return String(msg?.senderId ?? '') === String(props.currentUserId ?? '')
}

function canRecall(msg) {
  return isMine(msg) && !msg?.recalledAt && isWithinRecallWindow(msg, nowTick.value)
}

function recalledText(msg) {
  return isMine(msg) ? '你撤回了一条消息' : '对方撤回了一条消息'
}

function formatMessageTime(value) {
  if (!value) return ''
  const s = String(value)
  if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(s)) {
    return `${s.slice(5, 10)} ${s.slice(11, 16)}`
  }
  return ''
}

function showTimeDivider(index) {
  if (index === 0) return true
  const prev = props.messages[index - 1]
  const curr = props.messages[index]
  const tPrev = Date.parse(prev?.createdAt || '')
  const tCurr = Date.parse(curr?.createdAt || '')
  if (Number.isNaN(tPrev) || Number.isNaN(tCurr)) return false
  return tCurr - tPrev >= 5 * 60 * 1000
}

function onHeaderCommand(command) {
  if (command === 'profile' && peerId.value) emit('open-profile', peerId.value)
  else if (command === 'block') emit('toggle-block')
  else if (command === 'delete') emit('delete-conversation')
}

async function scrollToBottom(behavior = 'auto') {
  await nextTick()
  const el = scrollRef.value
  if (!el) return
  if (behavior === 'smooth' && typeof el.scrollTo === 'function') {
    el.scrollTo({ top: el.scrollHeight, behavior: 'smooth' })
  } else {
    el.scrollTop = el.scrollHeight
  }
}

function getScrollMetrics() {
  const el = scrollRef.value
  if (!el) return { scrollHeight: 0, scrollTop: 0, nearBottom: true }
  const distanceFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight
  return {
    scrollHeight: el.scrollHeight,
    scrollTop: el.scrollTop,
    nearBottom: distanceFromBottom < 120
  }
}

async function restoreAnchorAfterPrepend(prevScrollHeight, prevScrollTop) {
  await nextTick()
  const el = scrollRef.value
  if (!el) return
  el.scrollTop = prevScrollTop + (el.scrollHeight - prevScrollHeight)
}

function onScroll() {
  const el = scrollRef.value
  if (!el || !props.hasMore || props.loadingMore || props.loading) return
  if (el.scrollTop <= 36) {
    emit('load-more')
  }
}

defineExpose({ scrollToBottom, getScrollMetrics, restoreAnchorAfterPrepend })
</script>

<template>
  <section class="dm-thread" aria-label="会话消息详情">
    <!-- 头部 -->
    <header v-if="peerId || conversation" class="dm-thread-head">
      <div class="dm-thread-head__left">
        <button
          v-if="showBackButton"
          type="button"
          class="dm-head-icon-btn"
          aria-label="返回会话列表"
          @click="emit('back')"
        >
          <el-icon><ArrowLeft /></el-icon>
        </button>

        <button
          type="button"
          class="dm-peer-trigger"
          :disabled="!peerId"
          @click="peerId && emit('open-profile', peerId)"
        >
          <el-avatar :size="36" :src="peerAvatar">
            {{ (peerName || 'U').slice(0, 1).toUpperCase() }}
          </el-avatar>
          <span class="dm-peer-meta">
            <span class="dm-peer-name">{{ peerName }}</span>
            <span v-if="conversation?.state === 'BLOCKED'" class="dm-peer-tag is-blocked">已拉黑</span>
            <span v-else-if="conversation?.waitingForReply" class="dm-peer-tag is-wait">等待对方回复</span>
          </span>
        </button>
      </div>

      <el-dropdown
        v-if="peerId || conversation"
        trigger="click"
        placement="bottom-end"
        @command="onHeaderCommand"
      >
        <button type="button" class="dm-head-icon-btn" aria-label="更多操作">
          <el-icon><MoreFilled /></el-icon>
        </button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item v-if="peerId" command="profile">查看个人主页</el-dropdown-item>
            <el-dropdown-item v-if="peerId" command="block">
              {{ isBlockedByMe ? '解除拉黑' : '拉黑对方' }}
            </el-dropdown-item>
            <el-dropdown-item v-if="conversation?.conversationId" divided command="delete">
              <span class="dm-danger-text">删除会话</span>
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </header>

    <!-- 消息滚动区 -->
    <div ref="scrollRef" v-loading="loading" class="dm-thread-scroll" @scroll="onScroll">
      <div v-if="notFoundMessage" class="dm-thread-empty">
        <el-empty :description="notFoundMessage" :image-size="72">
          <el-button type="primary" plain round @click="emit('back')">返回私信列表</el-button>
        </el-empty>
      </div>

      <template v-else-if="peerId || conversation">
        <div v-if="hasMore" class="dm-history-more">
          <el-button text type="primary" size="small" :loading="loadingMore" @click="emit('load-more')">
            加载更早的消息
          </el-button>
        </div>
        <div v-else-if="messages.length" class="dm-history-end">已显示全部可见消息</div>

        <div v-if="!messages.length && !pendingMessages.length && !loading" class="dm-thread-empty">
          <el-empty description="还没有消息，发一句打个招呼吧" :image-size="64" />
        </div>

        <div class="dm-msg-list">
          <template v-for="(msg, idx) in messages" :key="msg.id">
            <div v-if="showTimeDivider(idx)" class="dm-time-divider">
              {{ formatMessageTime(msg.createdAt) }}
            </div>

            <!-- 撤回占位（绝不展示原文与图片） -->
            <div v-if="msg.recalledAt" class="dm-recalled-row">
              <span class="dm-recalled-pill">{{ recalledText(msg) }}</span>
              <button
                v-if="!isMine(msg)"
                type="button"
                class="dm-msg-action dm-msg-action--inline"
                title="举报该消息"
                aria-label="举报该消息"
                @click="emit('report', msg)"
              >
                <el-icon><Warning /></el-icon>
                <span>举报</span>
              </button>
            </div>

            <!-- 正常消息气泡 -->
            <div v-else class="dm-msg-row" :class="{ 'is-mine': isMine(msg) }">
              <div class="dm-bubble-group">
                <div class="dm-bubble" :class="[isMine(msg) ? 'is-mine' : 'is-peer', `is-${String(msg.type || '').toLowerCase()}`]">
                  <p v-if="msg.type === 'TEXT'" class="dm-bubble__text">{{ msg.text }}</p>
                  <DmImage
                    v-else-if="msg.type === 'IMAGE'"
                    :message-id="String(msg.id)"
                    :recalled="Boolean(msg.recalledAt)"
                    :alt="isMine(msg) ? '我发送的图片' : `${peerName || '对方'}发送的图片`"
                  />
                </div>

                <div class="dm-msg-actions">
                  <button
                    v-if="canRecall(msg)"
                    type="button"
                    class="dm-msg-action"
                    title="撤回消息（发送后 120 秒内）"
                    aria-label="撤回消息"
                    @click="emit('recall', msg)"
                  >
                    <el-icon><RefreshLeft /></el-icon>
                    <span>撤回</span>
                  </button>
                  <button
                    v-if="!isMine(msg)"
                    type="button"
                    class="dm-msg-action"
                    title="举报消息"
                    aria-label="举报消息"
                    @click="emit('report', msg)"
                  >
                    <el-icon><Warning /></el-icon>
                    <span>举报</span>
                  </button>
                </div>
              </div>
            </div>
          </template>

          <!-- 本端发送中/失败占位 -->
          <div v-for="item in pendingMessages" :key="item.clientMsgId" class="dm-msg-row is-mine">
            <div class="dm-bubble-group">
              <div class="dm-bubble is-mine is-pending">
                <p v-if="item.type === 'TEXT'" class="dm-bubble__text">{{ item.text }}</p>
                <p v-else class="dm-bubble__text">[图片消息发送中]</p>
              </div>
              <div class="dm-pending-status" :class="{ 'is-err': item.failed }">
                {{ item.failed ? '发送失败' : '发送中…' }}
              </div>
            </div>
          </div>
        </div>
      </template>

      <div v-else class="dm-thread-empty">
        <el-empty description="请选择左侧会话开始聊天" :image-size="76" />
      </div>
    </div>
  </section>
</template>

<style scoped>
.dm-thread {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  min-width: 0;
  background: #f6f9f8;
}

.dm-thread-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 58px;
  padding: 8px 14px;
  border-bottom: 1px solid #e8eeec;
  background: #fff;
  flex-shrink: 0;
}

.dm-thread-head__left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1;
}

.dm-head-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--portal-text-secondary, #506260);
  cursor: pointer;
  flex-shrink: 0;
}

.dm-head-icon-btn:hover {
  background: rgba(8, 126, 112, 0.08);
  color: var(--el-color-primary);
}

.dm-peer-trigger {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  border: none;
  background: transparent;
  padding: 2px 4px;
  border-radius: 8px;
  cursor: pointer;
  text-align: left;
}

.dm-peer-trigger:disabled {
  cursor: default;
}

.dm-peer-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.dm-peer-name {
  font-size: 15px;
  font-weight: 700;
  color: var(--portal-text-primary, #152e2d);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dm-peer-tag {
  flex-shrink: 0;
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
}

.dm-peer-tag.is-wait {
  color: #8a5a00;
  background: rgba(230, 162, 60, 0.16);
}

.dm-peer-tag.is-blocked {
  color: #b42318;
  background: rgba(245, 108, 108, 0.14);
}

.dm-thread-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  overscroll-behavior: contain;
  padding: 14px 16px 18px;
}

.dm-thread-empty {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.dm-history-more,
.dm-history-end {
  text-align: center;
  margin-bottom: 12px;
  font-size: 12px;
  color: var(--portal-text-muted, #6a7c79);
}

.dm-msg-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.dm-time-divider {
  text-align: center;
  font-size: 11px;
  color: var(--portal-text-muted, #6a7c79);
  margin: 6px 0 2px;
}

.dm-recalled-row {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  flex-wrap: wrap;
}

.dm-recalled-pill {
  padding: 3px 10px;
  border-radius: 999px;
  background: #e9efed;
  color: var(--portal-text-muted, #6a7c79);
  font-size: 12px;
}

.dm-msg-row {
  display: flex;
  justify-content: flex-start;
  min-width: 0;
}

.dm-msg-row.is-mine {
  justify-content: flex-end;
}

.dm-bubble-group {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  max-width: 70%;
  min-width: 0;
}

.dm-msg-row.is-mine .dm-bubble-group {
  align-items: flex-end;
}

.dm-bubble {
  max-width: 100%;
  padding: 10px 14px;
  border-radius: 14px;
  line-height: 1.55;
  font-size: 14px;
  word-break: break-word;
  overflow-wrap: anywhere;
}

.dm-bubble.is-peer {
  background: #fff;
  color: var(--portal-text-primary, #152e2d);
  border: 1px solid #e4ebe9;
  border-top-left-radius: 4px;
}

.dm-bubble.is-mine {
  background: var(--el-color-primary);
  color: #fff;
  border-top-right-radius: 4px;
}

.dm-bubble.is-image {
  padding: 0;
  border: none;
  background: transparent;
}

.dm-bubble.is-pending {
  opacity: 0.72;
}

.dm-bubble__text {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.dm-msg-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 3px;
  min-height: 20px;
}

.dm-msg-action {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 6px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--portal-text-muted, #6a7c79);
  font-size: 11px;
  cursor: pointer;
}

.dm-msg-action:hover {
  background: rgba(8, 126, 112, 0.08);
  color: var(--el-color-primary);
}

.dm-pending-status {
  margin-top: 3px;
  font-size: 11px;
  color: var(--portal-text-muted, #6a7c79);
}

.dm-pending-status.is-err {
  color: var(--el-color-danger);
}

.dm-danger-text {
  color: var(--el-color-danger);
}

@media (max-width: 768px) {
  .dm-head-icon-btn {
    width: 44px;
    height: 44px;
  }
  .dm-bubble-group {
    max-width: 82%;
  }
  .dm-msg-actions {
    margin-top: 0;
  }
  .dm-msg-action {
    min-height: 44px;
    min-width: 44px;
    padding: 8px 10px;
    justify-content: center;
  }
}
</style>
