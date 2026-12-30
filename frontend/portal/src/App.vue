<script setup>
import { ref, computed, watch, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Search, Bell, ChatLineRound, EditPen, Aim, UserFilled, Setting } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { useNotificationStore } from '@/stores/notification'
import { useDmStore } from '@/stores/dm'
import { suggest } from '@/api/search'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const notificationStore = useNotificationStore()
const dmStore = useDmStore()

const keyword = ref('')
const suggestions = ref([])
let suggestTimer = null

const siteName = '云栖小筑'

function onSearch() {
  const q = keyword.value.trim()
  if (!q) {
    ElMessage.warning('请输入搜索关键词')
    return
  }
  if (route.name === 'search' && route.query.q === q) return
  router.push({ name: 'search', query: { q } })
}

function onSuggestInput(value) {
  clearTimeout(suggestTimer)
  const q = (value || '').trim()
  if (!q) {
    suggestions.value = []
    return
  }
  suggestTimer = setTimeout(async () => {
    try {
      suggestions.value = (await suggest(q)) || []
    } catch {
      suggestions.value = []
    }
  }, 300)
}

function writeArticle() {
  if (!auth.isLoggedIn) {
    ElMessage.warning('登录后即可创作文章')
    router.push({ path: '/login', query: { redirect: '/creator/editor' } })
    return
  }
  router.push('/creator/editor')
}

const displayName = computed(() => auth.user?.nickname || auth.user?.username || '用户')

function onUserCommand(command) {
  if (command === 'profile') {
    router.push(`/user/${auth.user?.id}`)
  } else if (command === 'creator') {
    router.push('/creator')
  } else if (command === 'settings') {
    router.push('/me')
  } else if (command === 'logout') {
    auth.logout()
    stopPolling()
    notificationStore.reset()
    dmStore.reset()
    ElMessage.success('已退出登录')
    if (route.meta.requiresAuth) {
      router.push('/login')
    }
  }
}

/* ---- 未读消息 30s 轮询（计数存于 notification store，与通知中心共享） ---- */
let pollTimer = null

function pollUnread() {
  notificationStore.refresh()
}

function startPolling() {
  if (pollTimer) return
  pollUnread()
  pollTimer = setInterval(pollUnread, 30000)
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

watch(
  () => auth.isLoggedIn,
  (loggedIn) => {
    if (loggedIn) {
      startPolling()
      dmStore.start()
    } else {
      stopPolling()
      notificationStore.reset()
      dmStore.reset()
    }
  },
  { immediate: true }
)

watch(
  () => [auth.user?.id, auth.token],
  ([newUid, newToken], [oldUid, oldToken]) => {
    if (!auth.isLoggedIn || !newToken) return
    if (oldToken && (newToken !== oldToken || String(newUid ?? '') !== String(oldUid ?? ''))) {
      dmStore.reset()
      dmStore.start()
    }
  }
)

onUnmounted(() => {
  clearTimeout(suggestTimer)
  stopPolling()
  dmStore.reset()
})

const activeNav = computed(() => {
  if (route.path === '/' || route.path.startsWith('/article/')) return 'home'
  if (route.path.startsWith('/archives')) return 'archives'
  if (route.path.startsWith('/creator')) return 'creator'
  return ''
})
</script>

<template>
  <header class="portal-header">
    <div class="portal-header__inner">
      <RouterLink to="/" class="portal-logo">
        <img src="/favicon.svg" width="36" height="36" alt="" />
        {{ siteName }}
      </RouterLink>

      <nav class="portal-nav">
        <RouterLink to="/" :class="{ 'router-link-active': activeNav === 'home' }">首页</RouterLink>
        <RouterLink
          to="/archives"
          :class="{ 'router-link-active': activeNav === 'archives' }"
        >归档</RouterLink>
        <RouterLink
          to="/creator"
          :class="{ 'router-link-active': activeNav === 'creator' }"
        >创作者中心</RouterLink>
      </nav>

      <el-autocomplete
        v-model="keyword"
        class="portal-search-box"
        placeholder="搜索文章、话题…"
        :trigger-on-focus="false"
        :fetch-suggestions="(_q, cb) => cb(suggestions.map((s) => ({ value: s })))"
        value-key="value"
        clearable
        @input="onSuggestInput"
        @select="(item) => router.push({ name: 'search', query: { q: item.value } })"
        @keyup.enter="onSearch"
      >
        <template #prefix>
          <el-icon><Search /></el-icon>
        </template>
      </el-autocomplete>

      <div class="header-actions">
        <button type="button" class="write-btn" @click="writeArticle">
          <el-icon><EditPen /></el-icon>
          写文章
        </button>

        <template v-if="auth.isLoggedIn">
          <el-badge
            class="dm-header-badge"
            :value="dmStore.unread"
            :hidden="dmStore.unread <= 0"
            :max="99"
          >
            <button
              type="button"
              class="bell-btn dm-entry-btn"
              title="私信"
              aria-label="私信"
              @click="router.push('/messages')"
            >
              <el-icon><ChatLineRound /></el-icon>
            </button>
          </el-badge>

          <el-badge
            class="bell-header-badge"
            :value="notificationStore.unread"
            :hidden="notificationStore.unread <= 0"
            :max="99"
          >
            <button
              type="button"
              class="bell-btn"
              title="消息通知"
              aria-label="通知"
              @click="router.push('/notifications')"
            >
              <el-icon><Bell /></el-icon>
            </button>
          </el-badge>

          <el-dropdown trigger="click" @command="onUserCommand">
            <span class="user-entry">
              <el-avatar :size="32" :src="auth.user?.avatarUrl || undefined">
                {{ displayName.slice(0, 1).toUpperCase() }}
              </el-avatar>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>
                  <span class="dropdown-name">{{ displayName }}</span>
                </el-dropdown-item>
                <el-dropdown-item divided command="profile">
                  <el-icon><UserFilled /></el-icon> 我的主页
                </el-dropdown-item>
                <el-dropdown-item command="creator">
                  <el-icon><Aim /></el-icon> 创作者中心
                </el-dropdown-item>
                <el-dropdown-item command="settings">
                  <el-icon><Setting /></el-icon> 个人设置
                </el-dropdown-item>
                <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </template>

        <template v-else>
          <RouterLink to="/login">
            <el-button text>登录</el-button>
          </RouterLink>
          <RouterLink to="/register">
            <el-button type="primary" plain>注册</el-button>
          </RouterLink>
        </template>
      </div>
    </div>
  </header>

  <main class="page-main">
    <RouterView />
  </main>

  <footer class="portal-footer">
    <span class="portal-footer__inner">
      {{ siteName }} · 技术、生活与旅行
    </span>
  </footer>
</template>

<style scoped>
.user-entry {
  display: flex;
  align-items: center;
  cursor: pointer;
  outline: none;
}

.dropdown-name {
  font-weight: 600;
  color: var(--portal-text-primary);
}

.write-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 10px 17px;
  border: none;
  border-radius: 9px;
  background: var(--el-color-primary);
  color: #fff;
  font-size: 14px;
  cursor: pointer;
  transition: opacity 0.2s;
  white-space: nowrap;
}

.write-btn:hover {
  opacity: 0.88;
}
</style>
