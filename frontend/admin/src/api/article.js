import request from './request'

/**
 * GET /api/v1/article/{id} → ArticleDetailDTO
 * 契约：公开接口（PUBLISHED 才可见，作者/ADMIN 例外）——编辑页用它拉取草稿/已发布全文。
 */
export function getArticleDetail(id) {
  return request.get(`/api/v1/article/${id}`)
}
