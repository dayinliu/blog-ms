package com.blog.common.core;

/** 网关下发身份的请求头（契约 v1.0）。Gateway 校验 JWT 后写入，并剥离外部自带值。 */
public final class AuthHeaders {

    public static final String USER_ID = "X-User-Id";
    public static final String USERNAME = "X-Username";
    public static final String USER_ROLE = "X-User-Role";

    private AuthHeaders() {
    }
}
