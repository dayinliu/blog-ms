/** 后端时间多为 "yyyy-MM-ddTHH:mm:ss" 或 ISO；统一显示 "yyyy-MM-dd HH:mm" */
export function formatDateTime(value) {
  if (!value) return '-'
  const s = String(value)
  if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(s)) {
    return s.slice(0, 16).replace('T', ' ')
  }
  if (/^\d{4}-\d{2}-\d{2}$/.test(s)) {
    return s
  }
  const d = new Date(s)
  if (Number.isNaN(d.getTime())) return s
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

export function formatDate(value) {
  return formatDateTime(value).slice(0, 10)
}

/** 数字简化显示：1234 → 1.2k */
export function formatCount(n) {
  const num = Number(n) || 0
  if (num >= 10000) return `${(num / 10000).toFixed(1)}w`
  if (num >= 1000) return `${(num / 1000).toFixed(1)}k`
  return String(num)
}
