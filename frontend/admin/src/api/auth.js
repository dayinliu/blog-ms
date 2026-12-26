import request from './request'

/**
 * 管理员登录（契约 v1.0）
 * POST /api/v1/user/login {username,password} → {token, user:UserInfoDTO}
 */
export function login(data) {
  return request.post('/api/v1/user/login', {
    username: data.username,
    password: data.password
  })
}
