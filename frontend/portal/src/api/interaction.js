import request from './request'

/** 点赞（幂等）→ InteractionStatusDTO{liked,favorited,likeCount,favoriteCount} */
export function likeArticle(articleId) {
  return request.post(`/api/v1/interaction/article/${articleId}/like`)
}

/** 取消点赞（幂等）→ InteractionStatusDTO */
export function unlikeArticle(articleId) {
  return request.delete(`/api/v1/interaction/article/${articleId}/like`)
}

/** 收藏（幂等）→ InteractionStatusDTO */
export function favoriteArticle(articleId) {
  return request.post(`/api/v1/interaction/article/${articleId}/favorite`)
}

/** 取消收藏（幂等）→ InteractionStatusDTO */
export function unfavoriteArticle(articleId) {
  return request.delete(`/api/v1/interaction/article/${articleId}/favorite`)
}

/** 当前用户对文章的点赞/收藏态与实时计数 [OPT_AUTH] */
export function getInteractionStatus(articleId) {
  return request.get(`/api/v1/interaction/article/${articleId}/status`)
}

/** 指定用户收藏的文章列表（分页）→ PageResult<ArticleCardDTO> */
export function getUserFavorites(userId, params) {
  return request.get(`/api/v1/interaction/user/${userId}/favorites`, { params })
}

/** 关注作者（幂等，禁止关注自己） */
export function followUser(targetUserId) {
  return request.post(`/api/v1/interaction/follow/${targetUserId}`)
}

/** 取消关注（幂等） */
export function unfollowUser(targetUserId) {
  return request.delete(`/api/v1/interaction/follow/${targetUserId}`)
}

/** 粉丝分页列表 → PageResult<FollowUserDTO> */
export function getFollowers(userId, params) {
  return request.get(`/api/v1/interaction/author/${userId}/followers`, { params })
}

/** 关注分页列表 → PageResult<FollowUserDTO> */
export function getFollowing(userId, params) {
  return request.get(`/api/v1/interaction/author/${userId}/following`, { params })
}

/** 作者关注/粉丝数与当前用户关注态 → AuthorStatsDTO */
export function getAuthorStats(userId) {
  return request.get(`/api/v1/interaction/author/${userId}/stats`)
}

/** 提交举报 {targetType(ARTICLE|COMMENT), targetId, reasonType, reasonDetail?} */
export function submitReport(data) {
  return request.post('/api/v1/interaction/report', data)
}
