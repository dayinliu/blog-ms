import axios from 'axios'
import { ElMessage } from 'element-plus'

/** 后端统一走 gateway；开发环境默认 http://localhost:8080，生产默认同源相对路径 ''（由 nginx /api/ 反代） */
const rawBase = import.meta.env.VITE_API_BASE
export const API_BASE = rawBase !== undefined ? rawBase : (import.meta.env.DEV ? 'http://localhost:8080' : '')

const TOKEN_KEY = 'portal_token'
const USER_KEY = 'portal_user'

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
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

// 响应拦截：剥 Result{code,message,data}，code!==0 统一报错
request.interceptors.response.use(
  (response) => {
    const body = response.data
    // 兼容无 Result 包装的响应（理论上后端全走 Result）
    if (body == null || typeof body.code === 'undefined') {
      return body
    }
    if (body.code !== 0) {
      if (body.code === 40101) {
        // 未登录/登录过期：清 token 跳登录页
        clearAuth()
        ElMessage.error(body.message || '登录已失效，请重新登录')
        goLogin()
        return Promise.reject(new Error(body.message || 'Unauthorized'))
      }
      const err = new Error(body.message || 'Request failed')
      err.bizCode = body.code
      ElMessage.error(body.message || '请求失败')
      return Promise.reject(err)
    }
    return body.data
  },
  (error) => {
    // HTTP 层错误
    const status = error.response?.status
    const data = error.response?.data
    const bizCode = data?.code
    if (status === 401) {
      clearAuth()
      ElMessage.error('登录已失效，请重新登录')
      goLogin()
    } else if (status === 429) {
      const retryRaw = error.response?.headers?.['retry-after'] ?? error.response?.headers?.['Retry-After']
      const retrySec = retryRaw !== undefined && /^\d+$/.test(String(retryRaw).trim())
        ? Number(String(retryRaw).trim())
        : null
      const baseMsg = data?.message || (bizCode === 40901 ? '发送过于频繁，请稍后再试' : '请求过于频繁，请稍后再试')
      const msg = retrySec != null && retrySec > 0 && !baseMsg.includes('秒')
        ? `${baseMsg}（请 ${retrySec} 秒后重试）`
        : baseMsg
      error.bizCode = bizCode
      error.retryAfter = retrySec
      ElMessage.warning(msg)
    } else {
      const msg =
        data?.message ||
        (status ? `请求失败（HTTP ${status}）` : '网络异常，请检查后端服务是否可用')
      if (bizCode !== undefined) {
        error.bizCode = bizCode
      }
      ElMessage.error(msg)
    }
    return Promise.reject(error)
  }
)

function goLogin() {
  if (typeof window === 'undefined') return
  const path = window.location.pathname
  if (path.startsWith('/login') || path.startsWith('/register')) return
  const redirect = encodeURIComponent(path + window.location.search)
  window.location.href = `/login?redirect=${redirect}`
}

export default request
