import request from './request'

/** GET /api/v1/tag/list → List<TagDTO{name,count}> */
export function listTags() {
  return request.get('/api/v1/tag/list')
}
