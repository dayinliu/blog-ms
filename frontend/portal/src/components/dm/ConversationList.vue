<script setup>
import { ref, computed } from 'vue'
import { ArrowLeft, ArrowRight, MoreFilled, Message, Refresh } from '@element-plus/icons-vue'
import { formatUnreadBadge } from '@/utils/dm'

const props = defineProps({
  conversations: { type: Array, default: () => [] },
  activeConversationId: { type: String, default: '' },
  strangerSummary: {
    type: Object,
    default: () => ({ count: 0, unreadCount: 0, latestSummary: null })
  },
  box: { type: String, default: 'PRIMARY' }, // PRIMARY | STRANGER
  loading: { type: Boolean, default: false },
  loadingMore: { type: Boolean, default: false },
  hasMore: { type: Boolean, default: false },
  wsStatus: { type: String, default: 'idle' }
})

const emit = defineEmits(['select', 'toggle-box', 'delete', 'load-more', 'refresh', 'reconnect'])

const listScrollRef = ref(null)

const strangerCount = computed(() => Number(props.strangerSummary?.count) || 0)
const strangerUnreadText = computed(() => formatUnreadBadge(props.strangerSummary?.unreadCount))

const statusMeta = computed(() => {
  if (props.wsStatus === 'connected') return { label: '实时已连接', tone: 'ok', retry: false }
  if (props.wsStatus === 'reconnecting' || props.wsStatus === 'connecting') {
    return { label: '连接中…', tone: 'warn', retry: false }
  }
  if (props.wsStatus === 'revoked') return { label: '登录已失效', tone: 'err', retry: false }
  if (props.wsStatus === 'forbidden') return { label: '权限受限', tone: 'err', retry: false }
  if (props.wsStatus === 'offline') return { label: '连接断开', tone: 'warn', retry: true }
  return null
})

function formatShortTime(value) {
  if (!value) return ''
  const s = String(value)
  if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(s)) {
    const today = new Date()
    const pad = (n) => String(n).padStart(2, '0')
    const todayStr = `${today.getFullYear()}-${pad(today.getMonth() + 1)}-${pad(today.getDate())}`
    const datePart = s.slice(0, 10)
    return datePart === todayStr ? s.slice(11, 16) : s.slice(5, 10)
  }
  return ''
}

function peerDisplayName(item) {
  return item?.peerName || (item?.peerId ? `用户 ${item.peerId}` : '未知用户')
}

function unreadText(item) {
  return formatUnreadBadge(item?.unreadCount)
}

function onStrangerKeydown(e) {
  if (e.key === 'Enter' || e.key === ' ') {
    e.preventDefault()
    emit('toggle-box', 'STRANGER')
  }
}

function onItemCommand(command, item) {
  if (command === 'delete') {
    emit('delete', item)
  }
}

function getScrollTop() {
  return listScrollRef.value?.scrollTop ?? 0
}

function setScrollTop(value) {
  if (listScrollRef.value) {
    listScrollRef.value.scrollTop = Number(value) || 0
  }
}

defineExpose({ getScrollTop, setScrollTop })
</script>

<template>
  <aside class="dm-conv-pane" aria-label="会话列表">
    <header class="dm-conv-head">
      <div class="dm-conv-head__left">
        <button
          v-if="box === 'STRANGER'"
          type="button"
          class="dm-icon-btn"
          aria-label="返回主列表"
          @click="emit('toggle-box', 'PRIMARY')"
        >
          <el-icon><ArrowLeft /></el-icon>
        </button>
        <h2 class="dm-conv-title">{{ box === 'STRANGER' ? '陌生人消息' : '私信' }}</h2>
      </div>

      <div class="dm-conv-head__right">
        <span
          v-if="statusMeta"
          class="dm-ws-pill"
          :class="`is-${statusMeta.tone}`"
          role="status"
        >
          {{ statusMeta.label }}
        </span>
        <button
          type="button"
          class="dm-icon-btn"
          title="刷新会话"
          aria-label="刷新会话"
          @click="statusMeta?.retry ? emit('reconnect') : emit('refresh')"
        >
          <el-icon><Refresh /></el-icon>
        </button>
      </div>
    </header>

    <!-- 陌生人折叠入口（仅在主列表展示，展开不清除未读） -->
    <div
      v-if="box === 'PRIMARY' && strangerCount > 0"
      class="dm-stranger-entry"
      role="button"
      tabindex="0"
      :aria-expanded="false"
      :aria-label="`陌生人消息，${strangerCount} 个会话，未读 ${strangerSummary.unreadCount || 0} 条`"
      @click="emit('toggle-box', 'STRANGER')"
      @keydown="onStrangerKeydown"
    >
      <div class="dm-stranger-entry__icon" aria-hidden="true">
        <el-icon><Message /></el-icon>
      </div>
      <div class="dm-stranger-entry__body">
        <div class="dm-stranger-entry__top">
          <span class="dm-stranger-entry__title">陌生人消息（{{ strangerCount }}）</span>
          <span v-if="strangerUnreadText" class="dm-badge">{{ strangerUnreadText }}</span>
        </div>
        <div class="dm-stranger-entry__summary">
          {{ strangerSummary.latestSummary || '收到一条陌生人消息' }}
        </div>
      </div>
      <el-icon class="dm-stranger-entry__arrow" aria-hidden="true"><ArrowRight /></el-icon>
    </div>

    <div ref="listScrollRef" class="dm-conv-scroll">
      <!-- 骨架加载 -->
      <div v-if="loading && !conversations.length" class="dm-conv-skeleton">
        <div v-for="n in 4" :key="n" class="dm-skeleton-row">
          <div class="dm-skeleton-avatar"></div>
          <div class="dm-skeleton-lines">
            <div class="dm-skeleton-line is-short"></div>
            <div class="dm-skeleton-line"></div>
          </div>
        </div>
      </div>

      <div v-else-if="conversations.length" class="dm-conv-items">
        <div
          v-for="item in conversations"
          :key="item.conversationId"
          class="dm-conv-row"
          :class="{ 'is-active': String(item.conversationId) === String(activeConversationId) }"
        >
          <button
            type="button"
            class="dm-conv-item"
            :aria-current="String(item.conversationId) === String(activeConversationId) ? 'true' : undefined"
            @click="emit('select', item)"
          >
            <div class="dm-conv-avatar-wrap">
              <el-avatar :size="44" :src="item.peerAvatar || undefined">
                {{ peerDisplayName(item).slice(0, 1).toUpperCase() }}
              </el-avatar>
              <span v-if="unreadText(item)" class="dm-badge dm-badge--dot">{{ unreadText(item) }}</span>
            </div>

            <div class="dm-conv-item__body">
              <div class="dm-conv-item__top">
                <span class="dm-conv-item__name">{{ peerDisplayName(item) }}</span>
                <span class="dm-conv-item__time">{{ formatShortTime(item.lastMessageAt) }}</span>
              </div>

              <div class="dm-conv-item__bottom">
                <span class="dm-conv-item__summary">{{ item.latestSummary || '暂无消息' }}</span>
                <span v-if="item.state === 'BLOCKED'" class="dm-state-tag is-blocked">已拉黑</span>
                <span v-else-if="item.waitingForReply" class="dm-state-tag is-wait">等待回复</span>
              </div>
            </div>
          </button>

          <el-dropdown
            trigger="click"
            placement="bottom-end"
            class="dm-conv-more"
            @command="(cmd) => onItemCommand(cmd, item)"
          >
            <button
              type="button"
              class="dm-more-btn"
              aria-label="会话更多操作"
              @click.stop
            >
              <el-icon><MoreFilled /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="delete">
                  <span class="dm-danger-text">删除会话</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>

        <div v-if="hasMore" class="dm-conv-more-wrap">
          <el-button text type="primary" :loading="loadingMore" @click="emit('load-more')">
            加载更多会话
          </el-button>
        </div>
      </div>

      <el-empty
        v-else
        :description="box === 'STRANGER' ? '暂无陌生人消息' : '还没有私信会话'"
        :image-size="64"
      />
    </div>
  </aside>
</template>

<style scoped>
.dm-conv-pane {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  min-width: 0;
  background: #fff;
  border-right: 1px solid #e8eeec;
}

.dm-conv-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 58px;
  padding: 10px 14px;
  border-bottom: 1px solid #e8eeec;
  background: rgba(8, 126, 112, 0.04);
  flex-shrink: 0;
}

.dm-conv-head__left,
.dm-conv-head__right {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.dm-conv-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--portal-text-primary, #152e2d);
  white-space: nowrap;
}

.dm-ws-pill {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  white-space: nowrap;
}

.dm-ws-pill.is-ok {
  color: #066357;
  background: rgba(8, 126, 112, 0.12);
}

.dm-ws-pill.is-warn {
  color: #8a5a00;
  background: rgba(230, 162, 60, 0.16);
}

.dm-ws-pill.is-err {
  color: #b42318;
  background: rgba(245, 108, 108, 0.14);
}

.dm-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--portal-text-secondary, #506260);
  cursor: pointer;
}

.dm-icon-btn:hover {
  background: rgba(8, 126, 112, 0.1);
  color: var(--el-color-primary);
}

.dm-stranger-entry {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 58px;
  padding: 10px 14px;
  border-bottom: 1px solid #edf2f0;
  background: #f8fbfa;
  cursor: pointer;
  flex-shrink: 0;
  transition: background 0.15s ease;
}

.dm-stranger-entry:hover {
  background: #eef6f4;
}

.dm-stranger-entry__icon {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  border-radius: 50%;
  background: rgba(8, 126, 112, 0.12);
  color: var(--el-color-primary);
  font-size: 18px;
  flex-shrink: 0;
}

.dm-stranger-entry__body {
  flex: 1;
  min-width: 0;
}

.dm-stranger-entry__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.dm-stranger-entry__title {
  font-size: 14px;
  font-weight: 600;
  color: var(--portal-text-primary, #152e2d);
}

.dm-stranger-entry__summary {
  margin-top: 2px;
  font-size: 12px;
  color: var(--portal-text-muted, #6a7c79);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dm-stranger-entry__arrow {
  color: var(--portal-text-muted, #6a7c79);
  flex-shrink: 0;
}

.dm-conv-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.dm-conv-row {
  position: relative;
  display: flex;
  align-items: center;
  border-bottom: 1px solid #f2f6f5;
  transition: background 0.15s ease;
}

.dm-conv-row:hover {
  background: #f6faf9;
}

.dm-conv-row.is-active {
  background: rgba(8, 126, 112, 0.09);
}

.dm-conv-item {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 12px 6px 12px 14px;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.dm-conv-avatar-wrap {
  position: relative;
  flex-shrink: 0;
}

.dm-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  background: #f56c6c;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  line-height: 1;
}

.dm-badge--dot {
  position: absolute;
  top: -3px;
  right: -5px;
  box-shadow: 0 0 0 2px #fff;
}

.dm-conv-item__body {
  flex: 1;
  min-width: 0;
}

.dm-conv-item__top,
.dm-conv-item__bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.dm-conv-item__name {
  font-size: 14px;
  font-weight: 600;
  color: var(--portal-text-primary, #152e2d);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dm-conv-item__time {
  font-size: 11px;
  color: var(--portal-text-muted, #6a7c79);
  flex-shrink: 0;
}

.dm-conv-item__bottom {
  margin-top: 4px;
}

.dm-conv-item__summary {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  color: var(--portal-text-muted, #6a7c79);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dm-state-tag {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10px;
  line-height: 1.5;
}

.dm-state-tag.is-wait {
  color: #8a5a00;
  background: rgba(230, 162, 60, 0.16);
}

.dm-state-tag.is-blocked {
  color: #b42318;
  background: rgba(245, 108, 108, 0.14);
}

.dm-conv-more {
  flex-shrink: 0;
  padding-right: 6px;
}

.dm-more-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--portal-text-muted, #6a7c79);
  cursor: pointer;
}

.dm-more-btn:hover {
  background: rgba(8, 126, 112, 0.1);
  color: var(--portal-text-primary, #152e2d);
}

.dm-danger-text {
  color: var(--el-color-danger);
}

.dm-conv-more-wrap {
  display: flex;
  justify-content: center;
  padding: 10px 0 14px;
}

.dm-conv-skeleton {
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.dm-skeleton-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.dm-skeleton-avatar {
  width: 44px;
  height: 44px;
  border-radius: 50%;
  background: #edf2f0;
  flex-shrink: 0;
}

.dm-skeleton-lines {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.dm-skeleton-line {
  height: 12px;
  border-radius: 6px;
  background: #edf2f0;
}

.dm-skeleton-line.is-short {
  width: 45%;
}

@media (max-width: 768px) {
  .dm-conv-pane {
    border-right: none;
  }
  .dm-icon-btn,
  .dm-more-btn {
    width: 44px;
    height: 44px;
  }
}
</style>
