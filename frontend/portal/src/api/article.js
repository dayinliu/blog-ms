import request from './request'

/** 文章分页列表（仅 PUBLISHED） ?page&size&categoryId&tag&keyword&authorId&sort(latest|hot) */
export function getArticleList(params) {
  return request.get('/api/v1/article/list', { params })
}

/** 热门作者榜 ?limit → List<HotAuthorDTO> */
export function getHotAuthors(limit = 5) {
  return request.get('/api/v1/article/hot-authors', { params: { limit } })
}

/** 热门标签榜 ?limit → List<TagDTO>{name,count}（按已发布文章数倒序） */
export function getHotTags(limit = 12) {
  return request.get('/api/v1/tag/hot', { params: { limit } })
}

/** 文章详情（公开可见，浏览量 +1） */
export function getArticleDetail(id) {
  return request.get(`/api/v1/article/${id}`)
}

/** 归档：[{year, months:[{month, items:[{id,title,date}]}]}] */
export function getArchives() {
  return request.get('/api/v1/article/archives')
}

/** 分类列表 CategoryDTO{id,name,count} */
export function getCategoryList() {
  return request.get('/api/v1/category/list')
}

/** 标签列表 TagDTO{name,count} */
export function getTagList() {
  return request.get('/api/v1/tag/list')
}
