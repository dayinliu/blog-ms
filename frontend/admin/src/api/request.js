import axios from 'axios'
import { ElMessage } from 'element-plus'

/** 后端统一走 gateway；开发环境默认 http://localhost:8080，生产默认同源相对路径 ''（由 nginx /api/ 反代） */
const rawBase = import.meta.env.VITE_API_BASE
export const API_BASE = rawBase !== undefined ? rawBase : (import.meta.env.DEV ? 'http://localhost:8080' : '')

export const TOKEN_KEY = 'admin_token'
export const USER_KEY = 'admin_user'

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function loadStoredUser() {
  try {
    const raw = localStorage.getItem(USER_KEY)
    return raw ? JSON.parse(raw) : null
  } catch {
    return null
  }
}

export function clearAuth() {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(USER_KEY)
}

const request = axios.create({
  baseURL: API_BASE,
  timeout: 15000
})

// 请求拦截：统一带上 Bearer token
request.interceptors.request.use((config) => {
  const token = getToken()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

// 响应拦截：剥 Result{code,message,data}；code===0 返回 data，其余统一报错
request.interceptors.response.use(
  (response) => {
    const body = response.data
    // 兼容无 Result 包装的响应（理论上后端全走 Result）
    if (body == null || typeof body.code === 'undefined') {
      return body
    }
    if (body.code !== 0) {
      if (body.code === 40101) {
        // 未登录/登录过期：清理登录态并跳转 /login
        clearAuth()
        ElMessage.error(body.message || '登录已失效，请重新登录')
        goLogin()
        return Promise.reject(new Error(body.message || 'Unauthorized'))
      }
      if (body.code === 40301) {
        ElMessage.error(body.message || '无权限执行该操作')
        return Promise.reject(new Error(body.message || 'Forbidden'))
      }
      ElMessage.error(body.message || '请求失败')
      return Promise.reject(new Error(body.message || 'Request failed'))
    }
    return body.data
  },
  (error) => {
    // HTTP 层错误
    const status = error.response?.status
    if (status === 401) {
      clearAuth()
      ElMessage.error('登录已失效，请重新登录')
      goLogin()
    } else if (status === 403) {
      ElMessage.error('无权限执行该操作')
    } else {
      const msg =
        error.response?.data?.message ||
        (status ? `请求失败（HTTP ${status}）` : '网络异常，请检查后端服务是否可用')
      ElMessage.error(msg)
    }
    return Promise.reject(error)
  }
)

function goLogin() {
  if (typeof window === 'undefined') return
  const path = window.location.pathname
  if (path.startsWith('/login')) return
  const redirect = encodeURIComponent(path + window.location.search)
  window.location.href = `/login?redirect=${redirect}`
}

export default request
