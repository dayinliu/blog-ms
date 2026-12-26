import request from './request'

/** 创建草稿 → ArticleDetailDTO（title/content 必填，可先以占位标题建稿） */
export function createArticle(data) {
  return request.post('/api/v1/article', data)
}

/** 更新文章（OWNER|ADMIN）→ ArticleDetailDTO */
export function updateArticle(id, data) {
  return request.put(`/api/v1/article/${id}`, data)
}

/** 自动保存（可空字段增量更新，标题空时服务端回退「无标题草稿」）→ ArticleDetailDTO */
export function autosaveArticle(id, data) {
  return request.put(`/api/v1/article/${id}/autosave`, data)
}

/** 发布 DRAFT/OFFLINE → PUBLISHED（先发后审） */
export function publishArticle(id) {
  return request.post(`/api/v1/article/${id}/publish`)
}

/** 作者自主下架 PUBLISHED → OFFLINE */
export function withdrawArticle(id) {
  return request.post(`/api/v1/article/${id}/withdraw`)
}

/** 违规整改申诉 TAKEDOWN → PENDING_REVIEW */
export function appealArticle(id) {
  return request.post(`/api/v1/article/${id}/appeal`)
}

/** 删除文章（逻辑删除） */
export function deleteArticle(id) {
  return request.delete(`/api/v1/article/${id}`)
}

/** 创作者中心我的文章/草稿分页 ?page&size&status&keyword */
export function getMyArticles(params) {
  return request.get('/api/v1/article/my', { params })
}

/** 创作数据统计 → CreatorStatsDTO */
export function getCreatorStats() {
  return request.get('/api/v1/article/my/stats')
}

/** 关注动态文章流 ?page&size（需登录） */
export function getFollowingFeed(params) {
  return request.get('/api/v1/article/following', { params })
}
