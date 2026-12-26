import request from './request'

/** 注册 {username,password,nickname?} → {token,user} */
export function register(data) {
  return request.post('/api/v1/user/register', data)
}

/** 登录 {username,password} → {token,user} */
export function login(data) {
  return request.post('/api/v1/user/login', data)
}

/** 当前登录用户信息 */
export function getMe() {
  return request.get('/api/v1/user/me')
}

/** 修改资料 {nickname?,avatarUrl?,bio?} → UserInfoDTO */
export function updateMe(data) {
  return request.put('/api/v1/user/me', data)
}

/** 他人公开资料 */
export function getPublicUser(id) {
  return request.get(`/api/v1/user/${id}`)
}

/** 用户公开主页聚合（基础资料 + 获赞/阅读/关注/粉丝统计 + 当前用户 followed 态）[OPT_AUTH] */
export function getPublicProfile(id) {
  return request.get(`/api/v1/user/${id}/profile`)
}
