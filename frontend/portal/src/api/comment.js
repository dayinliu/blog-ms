import request from './request'

/** 评论树（仅 APPROVED） ?page&size → PageResult<CommentNodeDTO>（含 nickname/avatarUrl/replyToNickname） */
export function getCommentTree(articleId, params) {
  return request.get(`/api/v1/comment/tree/${articleId}`, { params })
}

/** 发表评论/回复 {articleId,parentId?,replyToUserId?,content} → 默认 APPROVED 直接展示 */
export function postComment(data) {
  return request.post('/api/v1/comment', data)
}

/** 删除评论（本人或 ADMIN，逻辑删除） DELETE /api/v1/comment/{id} */
export function deleteComment(id) {
  return request.delete(`/api/v1/comment/${id}`)
}
