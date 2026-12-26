import request from './request'

/** GET /api/v1/category/list → List<CategoryDTO{id,name,count}> */
export function listCategories() {
  return request.get('/api/v1/category/list')
}

/** POST /api/v1/category {name} [ADMIN] */
export function createCategory(name) {
  return request.post('/api/v1/category', { name })
}
