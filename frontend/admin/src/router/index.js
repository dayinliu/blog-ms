import { createRouter, createWebHistory } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getToken, loadStoredUser } from '@/api/request'

const ADMIN_LAYOUT = () => import('@/layouts/AdminLayout.vue')

const routes = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/Login.vue'),
    meta: { title: '登录', public: true }
  },
  {
    path: '/',
    component: ADMIN_LAYOUT,
    children: [
      { path: '', redirect: '/dashboard' },
      {
        path: 'dashboard',
        name: 'dashboard',
        component: () => import('@/views/Dashboard.vue'),
        meta: { title: '仪表盘', requiresAuth: true }
      },
      {
        path: 'articles',
        name: 'articles',
        component: () => import('@/views/Articles.vue'),
        meta: { title: '文章管理', requiresAuth: true }
      },
      {
        path: 'articles/new',
        name: 'article-new',
        component: () => import('@/views/ArticleEditor.vue'),
        meta: { title: '新建文章', requiresAuth: true }
      },
      {
        path: 'articles/:id/edit',
        name: 'article-edit',
        component: () => import('@/views/ArticleEditor.vue'),
        meta: { title: '编辑文章', requiresAuth: true }
      },
      {
        path: 'comments',
        name: 'comments',
        component: () => import('@/views/Comments.vue'),
        meta: { title: '评论审核', requiresAuth: true }
      },
      {
        path: 'reports',
        name: 'reports',
        component: () => import('@/views/Reports.vue'),
        meta: { title: '举报管理', requiresAuth: true }
      },
      {
        path: 'media',
        name: 'media',
        component: () => import('@/views/Media.vue'),
        meta: { title: '媒体库', requiresAuth: true }
      },
      {
        path: 'users',
        name: 'users',
        component: () => import('@/views/Users.vue'),
        meta: { title: '用户管理', requiresAuth: true }
      }
    ]
  },
  { path: '/:pathMatch(.*)*', redirect: '/dashboard' }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior() {
    return { top: 0 }
  }
})

// 路由守卫：未登录跳 /login；已登录但非 ADMIN 拦截（清态回登录页）
router.beforeEach((to) => {
  if (to.meta.public) {
    // 已登录管理员访问登录页时直接进仪表盘
    if (to.name === 'login' && getToken() && loadStoredUser()?.role === 'ADMIN') {
      return { name: 'dashboard' }
    }
    return true
  }
  if (to.meta.requiresAuth && !getToken()) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  const role = loadStoredUser()?.role
  if (to.meta.requiresAuth && role !== 'ADMIN') {
    ElMessage.error('仅管理员可进入后台')
    return { name: 'login' }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · blog-ms 管理端` : 'blog-ms 管理端'
})

export default router
