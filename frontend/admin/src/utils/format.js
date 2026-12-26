/** 通用格式化工具 */

function toDate(value) {
  if (!value) return null
  if (value instanceof Date) return value
  if (typeof value === 'number') return new Date(value)
  // 兼容 "2026-01-01T08:00:00" 与 "2026-01-01 08:00:00"
  const normalized = typeof value === 'string' ? value.replace('T', ' ').replace(/\.\d+$/, '') : value
  const d = new Date(normalized)
  return Number.isNaN(d.getTime()) ? null : d
}

function pad(n) {
  return String(n).padStart(2, '0')
}

/** yyyy-MM-dd HH:mm */
export function formatDateTime(value) {
  const d = toDate(value)
  if (!d) return '-'
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/** yyyy-MM-dd */
export function formatDate(value) {
  const d = toDate(value)
  if (!d) return '-'
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

/** 字节数 → 可读大小 */
export function formatSize(bytes) {
  if (bytes == null || Number.isNaN(Number(bytes))) return '-'
  let n = Number(bytes)
  if (n < 1024) return `${n} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let i = -1
  do {
    n /= 1024
    i += 1
  } while (n >= 1024 && i < units.length - 1)
  return `${n.toFixed(n >= 100 ? 0 : 1)} ${units[i]}`
}

/** 数字 → 概数展示（11000 → 1.1万，1.2亿），用于平台运营大盘 */
export function formatCount(value) {
  const n = Number(value)
  if (!Number.isFinite(n)) return '-'
  if (n >= 100000000) {
    return `${(n / 100000000).toFixed(n >= 1000000000 ? 0 : 1)}亿`
  }
  if (n >= 10000) {
    return `${(n / 10000).toFixed(n >= 100000 ? 0 : 1)}万`
  }
  return String(n)
}
