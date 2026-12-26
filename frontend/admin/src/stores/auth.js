import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { getToken, loadStoredUser, clearAuth, TOKEN_KEY, USER_KEY } from '@/api/request'

/**
 * 管理端登录态：token 与 user 持久化到 localStorage；
 * 仅 ADMIN 角色允许进入后台，非 ADMIN 登录直接拦截。
 */
export const useAuthStore = defineStore('auth', () => {
  const token = ref(getToken())
  const user = ref(loadStoredUser())

  const isLoggedIn = computed(() => Boolean(token.value))
  const isAdmin = computed(() => user.value?.role === 'ADMIN')
  const displayName = computed(() => user.value?.nickname || user.value?.username || '管理员')

  /**
   * 保存登录态。非 ADMIN 返回 false 并不写入（登录页据此提示并拒绝进入后台）。
   */
  function setAuth(newToken, newUser) {
    if (!newUser || newUser.role !== 'ADMIN') {
      return false
    }
    token.value = newToken
    user.value = newUser
    localStorage.setItem(TOKEN_KEY, newToken)
    localStorage.setItem(USER_KEY, JSON.stringify(newUser))
    return true
  }

  /** 资料变更后同步本地缓存（如自己在用户页被降级） */
  function updateUser(patch) {
    if (!user.value) return
    user.value = { ...user.value, ...patch }
    localStorage.setItem(USER_KEY, JSON.stringify(user.value))
  }

  function logout() {
    token.value = ''
    user.value = null
    clearAuth()
  }

  return { token, user, isLoggedIn, isAdmin, displayName, setAuth, updateUser, logout }
})
