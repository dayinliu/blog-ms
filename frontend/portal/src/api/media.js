import request from './request'

/** 上传图片 multipart(file) → MediaDTO{id,url,originalName,size,...}，≤5MB */
export function uploadImage(file) {
  const form = new FormData()
  form.append('file', file)
  return request.post('/api/v1/media/upload', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 60000
  })
}

/** 我的素材分页 → PageResult<MediaDTO> */
export function getMyMedia(params) {
  return request.get('/api/v1/media/my', { params })
}

/** 删除素材（本人或管理员） */
export function deleteMedia(id) {
  return request.delete(`/api/v1/media/${id}`)
}
