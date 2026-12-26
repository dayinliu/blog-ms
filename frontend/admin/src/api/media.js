import request from './request'

/**
 * POST /api/v1/media/upload [ADMIN]
 * multipart 字段名固定为 file；白名单 jpg/png/webp/gif ≤5MB → MediaDTO
 */
export function uploadMedia(file) {
  const form = new FormData()
  form.append('file', file)
  return request.post('/api/v1/media/upload', form, {
    headers: { 'Content-Type': 'multipart/form-data' }
  })
}

/** DELETE /api/v1/media/{id} [ADMIN] 删 MinIO 对象 + 记录 */
export function deleteMedia(id) {
  return request.delete(`/api/v1/media/${id}`)
}
