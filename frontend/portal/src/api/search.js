import request from './request'

/** 全文搜索 ?q&page&size&categoryId? → PageResult<SearchHitDTO>（highlight 含 <em> 片段） */
export function search(params) {
  return request.get('/api/v1/search', { params })
}

/** 标题联想前 8 条 */
export function suggest(q) {
  return request.get('/api/v1/search/suggest', { params: { q } })
}
