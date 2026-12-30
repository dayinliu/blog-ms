import { createRouter, createWebHistory } from 'vue-router'
import { getToken } from '@/api/request'

const routes = [
  { path: '/', name: 'home', component: () => import('@/views/Home.vue'), meta: { title: '首页' } },
  {
    path: '/article/:id',
    name: 'article-detail',
    component: () => import('@/views/ArticleDetail.vue'),
    meta: { title: '文章详情' }
  },
  { path: '/archives', name: 'archives', component: () => import('@/views/Archives.vue'), meta: { title: '归档' } },
  { path: '/search', name: 'search', component: () => import('@/views/Search.vue'), meta: { title: '搜索' } },
  { path: '/login', name: 'login', component: () => import('@/views/Login.vue'), meta: { title: '登录' } },
  { path: '/register', name: 'register', component: () => import('@/views/Register.vue'), meta: { title: '注册' } },
  {
    // 公开个人主页：游客与登录用户均可访问
    path: '/user/:id',
    name: 'user-profile',
    component: () => import('@/views/UserProfile.vue'),
    meta: { title: '个人主页' }
  },
  {
    path: '/notifications',
    name: 'notifications',
    component: () => import('@/views/Notifications.vue'),
    meta: { title: '消息通知', requiresAuth: true }
  },
  {
    path: '/messages',
    name: 'messages',
    component: () => import('@/views/Messages.vue'),
    meta: { title: '私信', requiresAuth: true }
  },
  {
    path: '/messages/:conversationId',
    name: 'message-detail',
    component: () => import('@/views/Messages.vue'),
    meta: { title: '私信会话', requiresAuth: true }
  },
  {
    path: '/creator',
    name: 'creator-center',
    component: () => import('@/views/creator/CreatorCenter.vue'),
    meta: { title: '创作者中心', requiresAuth: true }
  },
  {
    path: '/creator/editor',
    name: 'article-editor-new',
    component: () => import('@/views/creator/ArticleEditor.vue'),
    meta: { title: '写文章', requiresAuth: true }
  },
  {
    path: '/creator/editor/:id',
    name: 'article-editor',
    component: () => import('@/views/creator/ArticleEditor.vue'),
    meta: { title: '编辑文章', requiresAuth: true }
  },
  {
    path: '/me',
    name: 'me',
    component: () => import('@/views/Me.vue'),
    meta: { title: '个人设置', requiresAuth: true }
  },
  { path: '/:pathMatch(.*)*', redirect: '/' }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior() {
    return { top: 0 }
  }
})

router.beforeEach((to) => {
  if (to.meta.requiresAuth && !getToken()) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 云栖小筑` : '云栖小筑'
})

export default router
