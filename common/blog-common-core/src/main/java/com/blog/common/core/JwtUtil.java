package com.blog.common.core;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * JWT 工具（契约 v2.0 安全强化版）：HS256。
 * user-service 用 sign 签发（含毫秒级 iatMs 与持久化权限版本 tv）；gateway 用 parse 校验；下游服务禁止解析 JWT。
 */
public final class JwtUtil {

    public static final int MIN_SECRET_BYTES = 32;

    /** 已知公开占位/弱口令特征（不区分大小写），启动期拒绝接受。 */
    private static final List<String> FORBIDDEN_PLACEHOLDER_MARKERS = List.of(
            "change-me",
            "please-change",
            "replace-with",
            "blog-secret-key",
            "default-secret",
            "example-secret"
    );

    private JwtUtil() {
    }

    /** 校验密钥非空、不少于 32 字节且非仓库公开占位值，违规在启动期 fail-fast。 */
    public static void requireValidSecret(String secret) {
        if (secret == null || secret.isBlank() || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET 必须显式配置且不少于 32 字节");
        }
        String lower = secret.toLowerCase(Locale.ROOT);
        for (String marker : FORBIDDEN_PLACEHOLDER_MARKERS) {
            if (lower.contains(marker)) {
                throw new IllegalStateException("JWT_SECRET 不能使用公开占位或弱示例值，请配置独立强随机密钥");
            }
        }
    }

    public static SecretKey key(String secret) {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    public static String sign(long uid, String username, String role, String secret, long ttlMinutes) {
        return sign(uid, username, role, 1, secret, ttlMinutes);
    }

    public static String sign(long uid, String username, String role, int tokenVersion, String secret, long ttlMinutes) {
        Date now = new Date();
        int safeTv = Math.max(tokenVersion, 1);
        return Jwts.builder()
                .subject(String.valueOf(uid))
                .claim("username", username)
                .claim("role", role)
                .claim("tv", safeTv)
                .claim("iatMs", now.getTime())
                .issuedAt(now)
                .expiration(new Date(now.getTime() + ttlMinutes * 60_000))
                .signWith(key(secret))
                .compact();
    }

    /** 校验并解析；失败抛 BizException(40101)。 */
    public static JwtPayload parse(String token, String secret) {
        try {
            Claims c = Jwts.parser().verifyWith(key(secret)).build()
                    .parseSignedClaims(token).getPayload();
            Long iatMs = c.get("iatMs", Long.class);
            Date issuedAt = iatMs != null ? new Date(iatMs) : c.getIssuedAt();
            Number tvNum = c.get("tv", Number.class);
            Integer tv = tvNum == null ? null : tvNum.intValue();
            return new JwtPayload(
                    Long.valueOf(c.getSubject()),
                    c.get("username", String.class),
                    c.get("role", String.class),
                    tv,
                    issuedAt,
                    c.getExpiration());
        } catch (JwtException | IllegalArgumentException e) {
            throw BizException.unauthorized("登录已失效，请重新登录");
        }
    }

    public record JwtPayload(long uid, String username, String role, Integer tokenVersion, Date issuedAt, Date expiresAt) {
        /** 兼容 v1.0 4 参构造。 */
        public JwtPayload(long uid, String username, String role, Date expiresAt) {
            this(uid, username, role, null, null, expiresAt);
        }

        /** 兼容 v2.0 早期 5 参构造。 */
        public JwtPayload(long uid, String username, String role, Date issuedAt, Date expiresAt) {
            this(uid, username, role, null, issuedAt, expiresAt);
        }

        /** 令牌携带的权限版本；历史未带 tv 声明的令牌返回 0（任意版本递增后立即失效）。 */
        public int effectiveTokenVersion() {
            return tokenVersion == null ? 0 : tokenVersion;
        }
    }
}
