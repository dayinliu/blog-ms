import request from './request'

// ============ 仪表盘（admin-service BFF 聚合） ============

/** GET /api/v1/admin/dashboard → 统计卡片 + 最近文章 + 待审评论 */
export function getDashboard() {
  return request.get('/api/v1/admin/dashboard')
}

// ============ 文章管理（admin-service 透传 article-service） ============

/** GET /api/v1/admin/articles?page&size&status(DRAFT/PUBLISHED/OFFLINE/TAKEDOWN/PENDING_REVIEW)&reviewStatus(UNREVIEWED/APPROVED/REJECTED)&keyword&authorId → PageResult<ArticleDetailDTO> */
export function listArticles(params) {
  return request.get('/api/v1/admin/articles', { params })
}

/** POST /api/v1/admin/articles {title,summary,content,categoryId?,tags,coverUrl?} → ArticleDetailDTO（DRAFT） */
export function createArticle(data) {
  return request.post('/api/v1/admin/articles', data)
}

/** PUT /api/v1/admin/articles/{id} → ArticleDetailDTO */
export function updateArticle(id, data) {
  return request.put(`/api/v1/admin/articles/${id}`, data)
}

/** POST /api/v1/admin/articles/{id}/publish DRAFT→PUBLISHED */
export function publishArticle(id) {
  return request.post(`/api/v1/admin/articles/${id}/publish`)
}

/** POST /api/v1/admin/articles/{id}/withdraw PUBLISHED→OFFLINE */
export function withdrawArticle(id) {
  return request.post(`/api/v1/admin/articles/${id}/withdraw`)
}

/** DELETE /api/v1/admin/articles/{id} 逻辑删除 */
export function deleteArticle(id) {
  return request.delete(`/api/v1/admin/articles/${id}`)
}

/** PUT /api/v1/admin/articles/{id}/approve 事后审核合规：reviewStatus=APPROVED；PENDING_REVIEW 同时复审上架并重入索引 */
export function approveArticle(id) {
  return request.put(`/api/v1/admin/articles/${id}/approve`)
}

/** POST /api/v1/admin/articles/{id}/takedown {reason}(必填) → status=TAKEDOWN + 移出 ES 并通知作者 */
export function takedownArticle(id, reason) {
  return request.post(`/api/v1/admin/articles/${id}/takedown`, { reason })
}

/** POST /api/v1/admin/articles/{id}/restore TAKEDOWN/OFFLINE → PUBLISHED + 重新入索引 */
export function restoreArticle(id) {
  return request.post(`/api/v1/admin/articles/${id}/restore`)
}

// ============ 评论审核（admin-service 透传 comment-service） ============

/** GET /api/v1/admin/comments?page&size&status(PENDING/APPROVED/REJECTED)&keyword → PageResult<CommentNodeDTO>（status 缺省=全部） */
export function listComments(params) {
  return request.get('/api/v1/admin/comments', { params })
}

/** PUT /api/v1/admin/comments/{id}/approve 通过/恢复展示 */
export function approveComment(id) {
  return request.put(`/api/v1/admin/comments/${id}/approve`)
}

/** PUT /api/v1/admin/comments/{id}/reject 拒绝/隐藏 */
export function rejectComment(id) {
  return request.put(`/api/v1/admin/comments/${id}/reject`)
}

/** DELETE /api/v1/admin/comments/{id} 逻辑删除 + 发 comment.deleted */
export function deleteComment(id) {
  return request.delete(`/api/v1/admin/comments/${id}`)
}

// ============ 用户管理（admin-service 透传 user-service） ============

/** GET /api/v1/admin/users?page&size&keyword&status(ACTIVE/BANNED) → PageResult<UserInfoDTO> */
export function listUsers(params) {
  return request.get('/api/v1/admin/users', { params })
}

/** PUT /api/v1/admin/users/{id}/role {role} USER/ADMIN */
export function changeUserRole(id, role) {
  return request.put(`/api/v1/admin/users/${id}/role`, { role })
}

/** PUT /api/v1/admin/users/{id}/ban {reason}(必填) → 落库 + 写 Redis 封禁态 */
export function banUser(id, reason) {
  return request.put(`/api/v1/admin/users/${id}/ban`, { reason })
}

/** PUT /api/v1/admin/users/{id}/unban → 落库 + 删 Redis 封禁态 */
export function unbanUser(id) {
  return request.put(`/api/v1/admin/users/${id}/unban`)
}

// ============ 举报管理（admin-service ↔ interaction-service） ============

/** GET /api/v1/admin/reports?page&size&status(PENDING/RESOLVED/DISMISSED)&targetType(ARTICLE/COMMENT) → PageResult<ReportDTO> */
export function listReports(params) {
  return request.get('/api/v1/admin/reports', { params })
}

/**
 * PUT /api/v1/admin/reports/{id}/handle {action, note} 一站式处置。
 * action 白名单：DISMISS/NONE/TAKEDOWN_ARTICLE/HIDE_COMMENT/BAN_USER/TAKEDOWN_AND_BAN/HIDE_AND_BAN。
 * DISMISS → DISMISSED（忽略），其余 → RESOLVED；NONE 表示仅记录处置备注、不联动处罚。
 */
export function handleReport(id, data) {
  return request.put(`/api/v1/admin/reports/${id}/handle`, data)
}

/** POST /api/v1/admin/reports/{id}/release → 释放超时滞留的 PROCESSING 举报单回 PENDING */
export function releaseReport(id) {
  return request.post(`/api/v1/admin/reports/${id}/release`)
}

// ============ 媒体库列表（admin-service 透传 media-service） ============

/** GET /api/v1/admin/media?page&size → PageResult<MediaDTO> */
export function listMedia(params) {
  return request.get('/api/v1/admin/media', { params })
}
