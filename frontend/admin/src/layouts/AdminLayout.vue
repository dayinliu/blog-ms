<template>
  <el-container class="admin-layout">
    <!-- 左侧导航栏 -->
    <el-aside ref="sidebar" width="220px" class="admin-aside">
      <div class="brand">
        <span class="brand-badge">A</span>
        <span class="brand-text">blog-ms 管理端</span>
      </div>
      <el-menu
        :default-active="activeMenu"
        router
        class="admin-menu"
        background-color="#001529"
        text-color="rgba(255,255,255,0.68)"
        active-text-color="#ffffff"
      >
        <el-menu-item index="/dashboard">
          <el-icon><Odometer /></el-icon><span>仪表盘</span>
        </el-menu-item>
        <el-menu-item index="/articles">
          <el-icon><Document /></el-icon><span>文章管理</span>
        </el-menu-item>
        <el-menu-item index="/comments">
          <el-icon><ChatDotRound /></el-icon><span>评论审核</span>
        </el-menu-item>
        <el-menu-item index="/reports">
          <el-icon><Warning /></el-icon>
          <el-badge
            :is-dot="pendingReports > 0"
            :value="pendingReports > 99 ? '99+' : pendingReports"
            :hidden="pendingReports === 0"
            class="menu-badge"
          >
            <span>举报管理</span>
          </el-badge>
        </el-menu-item>
        <el-menu-item index="/media">
          <el-icon><Picture /></el-icon><span>媒体库</span>
        </el-menu-item>
        <el-menu-item index="/users">
          <el-icon><User /></el-icon><span>用户管理</span>
        </el-menu-item>
      </el-menu>
    </el-aside>

    <el-container class="admin-main-wrap">
      <!-- 顶栏 -->
      <el-header class="admin-header" height="56px">
        <div class="header-title">{{ route.meta.title || '管理端' }}</div>
        <div class="header-right">
          <el-tag v-if="auth.user?.role" type="warning" effect="plain" size="small">
            {{ auth.user.role }}
          </el-tag>
          <el-dropdown @command="onCommand">
            <span class="header-user">
              <el-avatar :size="28" class="user-avatar">{{ avatarText }}</el-avatar>
              <span class="user-name">{{ auth.displayName }}</span>
              <el-icon><ArrowDown /></el-icon>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="password">修改密码</el-dropdown-item>
                <el-dropdown-item command="logout">
                  <el-icon><SwitchButton /></el-icon>退出登录
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>
      <PasswordDialog v-model="editingPassword" @changed="onCommand('logout')" />

      <!-- 页面内容 -->
      <el-main class="admin-main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { getDashboard } from '@/api/admin'
import PasswordDialog from '@/components/PasswordDialog.vue'

const editingPassword = ref(false)

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const activeMenu = computed(() => {
  const path = route.path
  // 文章新建/编辑高亮"文章管理"
  if (path.startsWith('/articles')) return '/articles'
  return path
})

const avatarText = computed(() => auth.displayName.slice(0, 1).toUpperCase())

// 侧边栏待处理举报红点：真实数据取自运营看板聚合（切换页面时刷新）
const pendingReports = ref(0)

async function loadPendingReports() {
  try {
    const data = await getDashboard()
    pendingReports.value = Number(data?.pendingReports || 0)
  } catch {
    // 看板接口失败不影响导航使用，红点保持原值
  }
}

watch(
  () => route.path,
  () => {
    loadPendingReports()
  }
)

// 举报处置页/看板快捷处置成功后广播，实时刷新红点
window.addEventListener('reports:changed', loadPendingReports)

const sidebar = ref(null)
function revealActiveMenu() {
  const nav = sidebar.value?.$el
  if (nav && nav.scrollWidth > nav.clientWidth) {
    nav.querySelector('.el-menu-item.is-active')?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  }
}
onMounted(revealActiveMenu)
watch(activeMenu, revealActiveMenu, { flush: 'post' })
onMounted(loadPendingReports)

onBeforeUnmount(() => {
  window.removeEventListener('reports:changed', loadPendingReports)
})

async function onCommand(command) {
  if (command === 'password') {
    editingPassword.value = true
    return
  }
  if (command !== 'logout') return
  auth.logout()
  router.replace({ name: 'login' })
}
</script>

<style scoped>
.admin-layout {
  height: 100vh;
}

.admin-aside {
  background-color: #001529;
  display: flex;
  flex-direction: column;
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  height: 56px;
  padding: 0 20px;
  color: #fff;
  flex-shrink: 0;
}

.brand-badge {
  width: 28px;
  height: 28px;
  border-radius: 6px;
  background: #406eff;
  color: #fff;
  font-size: 15px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
}

.brand-text {
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.5px;
}

.admin-menu {
  border-right: none;
  flex: 1;
}

.admin-menu :deep(.el-menu-item.is-active) {
  background-color: #406eff;
}

/* 菜单内联徽标：覆盖 el-badge 默认定位，贴合文字 */
.menu-badge {
  vertical-align: unset;
}

.menu-badge :deep(.el-badge__content) {
  position: static;
  transform: none;
  margin-left: 6px;
  vertical-align: middle;
}

.admin-main-wrap {
  min-width: 0;
}

.admin-header {
  background: #fff;
  border-bottom: 1px solid #e8e8e8;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.header-title {
  font-size: 16px;
  font-weight: 600;
  color: #262626;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 14px;
}

.header-user {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  outline: none;
}

.user-avatar {
  background: #406eff;
  color: #fff;
  font-size: 13px;
}

.user-name {
  font-size: 14px;
  color: #262626;
}

.admin-main {
  background: #f0f2f5;
  overflow-y: auto;
}
@media (max-width: 720px) {
  .admin-layout { flex-direction: column; }
  .admin-aside { width: 100%; overflow-x: auto; }
  .brand { display: none; }
  .admin-menu { display: flex; width: max-content; }
  .admin-menu :deep(.el-menu-item) { height: 44px; padding: 0 12px; }
  .admin-main-wrap { min-height: 0; }
  .admin-main { padding: 10px; }
  .admin-main :deep(.page-card) { padding: 12px; }
  .admin-main :deep(.pager) { justify-content: flex-start; overflow-x: auto; }
}
</style>
