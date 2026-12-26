package com.blog.user.dto;

import com.blog.contract.dto.UserInfoDTO;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 登录/注册成功响应（契约 v1.0）：{token, user:UserInfoDTO}。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AuthResponse {

    private String token;

    private UserInfoDTO user;
}
