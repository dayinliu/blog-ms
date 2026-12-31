/**
 * 举报目标类型统一映射（V3 契约：ARTICLE / COMMENT / MESSAGE）
 * 供举报管理、看板与处置弹窗共用，避免各页散落三元判断遗漏 MESSAGE。
 */
export const TARGET_TYPE_TEXT = {
  ARTICLE: '文章',
  COMMENT: '评论',
  MESSAGE: '私信'
}

export const TARGET_TYPE_TAG = {
  ARTICLE: 'primary',
  COMMENT: 'warning',
  MESSAGE: 'danger'
}

/** 目标类型展示文案（未知类型原样回显） */
export function targetTypeText(type) {
  return TARGET_TYPE_TEXT[type] || type || '-'
}

/** 目标类型标签色 */
export function targetTypeTag(type) {
  return TARGET_TYPE_TAG[type] || 'info'
}
