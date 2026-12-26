package com.blog.common.core;

/** 认证与实时鉴权 Redis Key 常量（网关与 user-service 共享，禁止双处硬编码）。 */
public final class AuthCacheKeys {

    /** 统一实时鉴权态 Key 前缀：user:auth:{uid} → "{status}|{role}|{tokenVersion}|{banReason}" */
    public static final String USER_AUTH_STATE_PREFIX = "user:auth:";

    /** 兼容封禁态 Key 前缀：user:banned:{uid} → 封禁原因 */
    public static final String USER_BANNED_PREFIX = "user:banned:";

    /** 兼容令牌最小签发时间戳（毫秒）Key 前缀：user:token:min-iat:{uid} */
    public static final String USER_TOKEN_MIN_IAT_PREFIX = "user:token:min-iat:";

    private AuthCacheKeys() {
    }

    /** 序列化统一鉴权态（永不含换行，便于单值原子读写）。 */
    public static String encodeAuthState(String status, String role, int tokenVersion, String banReason) {
        String safeStatus = status == null ? "ACTIVE" : status.trim();
        String safeRole = role == null ? "USER" : role.trim();
        String safeReason = banReason == null ? "" : banReason.replace('\n', ' ').replace('\r', ' ');
        return safeStatus + "|" + safeRole + "|" + Math.max(tokenVersion, 1) + "|" + safeReason;
    }
}
