import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { getToken, clearAuth } from '@/api/request'

const TOKEN_KEY = 'portal_token'
const USER_KEY = 'portal_user'

function loadUser() {
  try {
    const raw = localStorage.getItem(USER_KEY)
    return raw ? JSON.parse(raw) : null
  } catch {
    return null
  }
}

export const useAuthStore = defineStore('auth', () => {
  const token = ref(getToken())
  const user = ref(loadUser())

  const isLoggedIn = computed(() => Boolean(token.value))
  const isAdmin = computed(() => user.value?.role === 'ADMIN')

  function setAuth(newToken, newUser) {
    token.value = newToken
    user.value = newUser || null
    localStorage.setItem(TOKEN_KEY, newToken)
    if (newUser) {
      localStorage.setItem(USER_KEY, JSON.stringify(newUser))
    } else {
      localStorage.removeItem(USER_KEY)
    }
  }

  /** 资料修改后同步本地缓存 */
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

  return { token, user, isLoggedIn, isAdmin, setAuth, updateUser, logout }
})
