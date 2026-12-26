<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getNotificationList, markRead, markAllRead } from '@/api/notification'
import { formatDateTime } from '@/utils/format'
import { useNotificationStore } from '@/stores/notification'

const router = useRouter()
const notificationStore = useNotificationStore()

const PAGE_SIZE = 10

/* ---- 分类 Tab（契约 §3.5：ALL|COMMENT|INTERACTION|FOLLOW|SYSTEM） ---- */
const TABS = [
  { key: 'ALL', label: '全部' },
  { key: 'COMMENT', label: '评论' },
  { key: 'INTERACTION', label: '点赞收藏' },
  { key: 'FOLLOW', label: '关注' },
  { key: 'SYSTEM', label: '系统' }
]

const activeTab = ref('ALL')
const notifLoading = ref(false)
const notifications = ref([])
const notifTotal = ref(0)
const notifPage = ref(1)

const unreadCount = computed(() => notificationStore.unread)

async function loadNotifications() {
  notifLoading.value = true
  try {
    const data = await getNotificationList({
      page: notifPage.value,
      size: PAGE_SIZE,
      category: activeTab.value
    })
    notifications.value = data?.list || []
    notifTotal.value = Number(data?.total) || 0
  } catch {
    notifications.value = []
    notifTotal.value = 0
  } finally {
    notifLoading.value = false
  }
}

function switchTab(tab) {
  activeTab.value = tab
  notifPage.value = 1
  loadNotifications()
}

function onPageChange(p) {
  notifPage.value = p
  loadNotifications()
}

/* ---- 类型徽标 ---- */
const TYPE_META = {
  COMMENT: { label: '评论', tag: 'primary' },
  REPLY: { label: '回复', tag: 'primary' },
  LIKE: { label: '点赞', tag: 'danger' },
  FAVORITE: { label: '收藏', tag: 'warning' },
  FOLLOW: { label: '关注', tag: 'success' },
  ARTICLE: { label: '文章', tag: 'info' },
  TAKEDOWN: { label: '下架', tag: 'danger' },
  REPORT_RESULT: { label: '举报结果', tag: 'warning' },
  SYSTEM: { label: '系统', tag: 'info' }
}

function typeMeta(type) {
  return TYPE_META[type] || { label: type || '通知', tag: 'info' }
}

/** 可跳转类型：LIKE/FAVORITE/ARTICLE/TAKEDOWN → 文章；FOLLOW → 主页。COMMENT/REPLY 的 refId 为评论 id（无公开查询），仅标记已读 */
function jumpTarget(item) {
  if (item.type === 'FOLLOW' && item.refType === 'USER' && Number(item.refId) > 0) {
    return `/user/${item.refId}`
  }
  if (['LIKE', 'FAVORITE', 'ARTICLE', 'TAKEDOWN'].includes(item.type) && item.refType === 'ARTICLE' && Number(item.refId) > 0) {
    return `/article/${item.refId}`
  }
  return null
}

async function onNotificationClick(item) {
  if (!item.read) {
    try {
      await markRead(item.id)
      item.read = true
      notificationStore.refresh()
    } catch {
      /* 拦截器已提示 */
    }
  }
  const target = jumpTarget(item)
  if (target) {
    router.push(target)
  }
}

async function onMarkRead(item) {
  try {
    await markRead(item.id)
    item.read = true
    notificationStore.refresh()
  } catch {
    /* 拦截器已提示 */
  }
}

async function onMarkAllRead() {
  try {
    await markAllRead()
    await notificationStore.refresh()
    loadNotifications()
    ElMessage.success('已全部标记为已读')
  } catch {
    /* 拦截器已提示 */
  }
}

onMounted(loadNotifications)
</script>

<template>
  <div class="portal-container">
    <div class="notif-page">
      <div class="notif-page__header">
        <h2 class="notif-page__title">
          <span class="notif-page__bar"></span>
          消息通知
          <span v-if="unreadCount > 0" class="notif-page__badge">{{ unreadCount }} 未读</span>
        </h2>
        <el-button
          type="primary"
          plain
          round
          size="small"
          :disabled="unreadCount <= 0"
          @click="onMarkAllRead"
        >
          全部已读
        </el-button>
      </div>

      <div class="notif-tabs">
        <div
          v-for="tab in TABS"
          :key="tab.key"
          class="notif-tabs__item"
          :class="{ active: activeTab === tab.key }"
          @click="switchTab(tab.key)"
        >
          {{ tab.label }}
        </div>
      </div>

      <div v-loading="notifLoading" class="notif-body">
        <template v-if="notifications.length">
          <div
            v-for="item in notifications"
            :key="item.id"
            class="notif-item"
            :class="{ 'notif-item--unread': !item.read, 'notif-item--jump': Boolean(jumpTarget(item)) }"
            @click="onNotificationClick(item)"
          >
            <div class="notif-item__header">
              <el-tag size="small" :type="typeMeta(item.type).tag" effect="light" round>
                {{ typeMeta(item.type).label }}
              </el-tag>
              <span class="notif-item__title">{{ item.title }}</span>
              <span v-if="!item.read" class="notif-item__dot" title="未读"></span>
              <span class="notif-item__time">{{ formatDateTime(item.createdAt) }}</span>
            </div>
            <div class="notif-item__content">{{ item.content }}</div>
            <div class="notif-item__actions">
              <span v-if="jumpTarget(item)" class="notif-item__goto">点击查看 →</span>
              <el-button
                v-if="!item.read"
                link
                type="primary"
                size="small"
                @click.stop="onMarkRead(item)"
              >标记已读</el-button>
              <span v-else class="notif-item__read">已读</span>
            </div>
          </div>
        </template>
        <el-empty
          v-else-if="!notifLoading"
          :description="activeTab === 'ALL' ? '暂无通知' : '该分类下暂无通知'"
          :image-size="72"
        />
      </div>

      <div class="pager-wrap">
        <el-pagination
          :current-page="notifPage"
          :page-size="PAGE_SIZE"
          :total="notifTotal"
          layout="prev, pager, next, total"
          background
          hide-on-single-page
          @current-change="onPageChange"
        />
      </div>
    </div>
  </div>
</template>

<style scoped>
.notif-page {
  --yx-line: #e8eeec;
  --yx-tint: rgba(8, 126, 112, 0.06);
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 20px 26px 14px;
  max-width: 920px;
  margin: 0 auto;
}

.notif-page__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
  gap: 12px;
}

.notif-page__title {
  font-size: 19px;
  font-weight: 700;
  margin: 0;
  display: flex;
  align-items: center;
  gap: 10px;
  color: var(--portal-text-primary, #2e3135);
}

.notif-page__bar {
  width: 4px;
  height: 16px;
  border-radius: 2px;
  background: var(--el-color-primary);
}

.notif-page__badge {
  font-size: 12px;
  font-weight: 500;
  color: var(--el-color-primary);
  background: var(--yx-tint);
  padding: 3px 10px;
  border-radius: 999px;
}

.notif-tabs {
  display: flex;
  gap: 4px;
  border-bottom: 1px solid var(--yx-line);
  margin-bottom: 4px;
  flex-wrap: wrap;
}

.notif-tabs__item {
  padding: 10px 16px;
  font-size: 14px;
  color: var(--portal-text-secondary, #5b5c60);
  cursor: pointer;
  position: relative;
  font-weight: 500;
  white-space: nowrap;
  border-radius: 8px 8px 0 0;
}

.notif-tabs__item:hover {
  color: var(--el-color-primary);
  background: var(--yx-tint);
}

.notif-tabs__item.active {
  color: var(--el-color-primary);
  font-weight: 600;
}

.notif-tabs__item.active::after {
  content: '';
  position: absolute;
  left: 14px;
  right: 14px;
  bottom: 0;
  height: 2.5px;
  background: var(--el-color-primary);
  border-radius: 2px;
}

.notif-body {
  min-height: 160px;
}

.notif-item {
  position: relative;
  padding: 13px 14px;
  border-bottom: 1px solid #f0f4f3;
  border-radius: 10px;
  transition: background 0.15s ease;
}

.notif-item--jump {
  cursor: pointer;
}

.notif-item--unread {
  background: linear-gradient(90deg, rgba(8, 126, 112, 0.05), transparent 55%);
}

.notif-item:hover {
  background: var(--yx-tint);
}


.notif-item--unread::before {
  content: '';
  position: absolute;
  left: 0;
  top: 12px;
  bottom: 12px;
  width: 3px;
  border-radius: 2px;
  background: var(--el-color-primary);
}

.notif-item--unread .notif-item__title {
  font-weight: 700;
}

.notif-item__header {
  display: flex;
  align-items: center;
  gap: 10px;
}

.notif-item__title {
  flex: 1;
  min-width: 0;
  font-size: 14px;
  color: var(--portal-text-primary, #2e3135);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.notif-item__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--el-color-primary);
  box-shadow: 0 0 0 3px var(--yx-tint);
  flex-shrink: 0;
}

.notif-item__time {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
  flex-shrink: 0;
}

.notif-item__content {
  margin-top: 6px;
  font-size: 13px;
  color: var(--portal-text-secondary, #5b5c60);
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.notif-item__actions {
  margin-top: 4px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.notif-item__goto {
  font-size: 12px;
  color: var(--el-color-primary);
}

.notif-item__read {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
}

@media (max-width: 640px) {
  .notif-page {
    padding: 16px 14px 10px;
    border-radius: 12px;
  }

  .notif-item__time {
    display: none;
  }

  .notif-tabs__item {
    padding: 9px 12px;
    font-size: 13px;
  }
}
</style>
