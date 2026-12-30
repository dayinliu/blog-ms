package com.blog.interaction.dm.ws;

import com.blog.common.core.AuthHeaders;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/**
 * 私信 WS 握手拦截器（DM v1.0 §7.5）：
 * 强制常量时间校验来自 Gateway 的 {@code X-Internal-Service-Token}（缺失/不匹配一律 HTTP 403），
 * 并校验五个完整可信头（X-User-Id / X-Username / X-User-Role / X-Dm-Jwt-Exp-Ms / X-Dm-Token-Version）
 * 与子协议严格为 {@code dm.v1}（阻断任何残留 {@code ticket.*}）；
 * 将不可变身份对象写入 session attributes，绝不依赖 ThreadLocal。
 */
@Slf4j
@Component
public class DmWsHandshakeInterceptor implements HandshakeInterceptor {

    public static final String HEADER_JWT_EXP_MS = "X-Dm-Jwt-Exp-Ms";
    public static final String HEADER_TOKEN_VERSION = "X-Dm-Token-Version";
    public static final String HEADER_INTERNAL_SERVICE_TOKEN = "X-Internal-Service-Token";
    public static final String SUBPROTOCOL_DM_V1 = "dm.v1";

    private final byte[] internalServiceTokenBytes;

    @Autowired
    public DmWsHandshakeInterceptor(
            @Value("${blog.internal.service-token:}") String internalServiceToken) {
        String trimmed = internalServiceToken == null ? "" : internalServiceToken.trim();
        this.internalServiceTokenBytes = trimmed.isEmpty()
                ? new byte[0]
                : trimmed.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        HttpHeaders headers = request.getHeaders();
        String serviceToken = headers.getFirst(HEADER_INTERNAL_SERVICE_TOKEN);
        if (!isValidServiceToken(serviceToken)) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        String uidStr = headers.getFirst(AuthHeaders.USER_ID);
        String username = headers.getFirst(AuthHeaders.USERNAME);
        String role = headers.getFirst(AuthHeaders.USER_ROLE);
        String expStr = headers.getFirst(HEADER_JWT_EXP_MS);
        String tvStr = headers.getFirst(HEADER_TOKEN_VERSION);
        if (uidStr == null || username == null || role == null || expStr == null || tvStr == null) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        // 子协议校验：必须仅含 dm.v1，严禁携带 ticket.* 抵达下游
        List<String> protocols = headers.get("Sec-WebSocket-Protocol");
        if (protocols == null || protocols.isEmpty() || !isOnlyDmV1(protocols)) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }
        long uid;
        long jwtExpMs;
        int tokenVersion;
        try {
            uid = Long.parseLong(uidStr.trim());
            jwtExpMs = Long.parseLong(expStr.trim());
            tokenVersion = Integer.parseInt(tvStr.trim());
        } catch (NumberFormatException e) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        if (uid <= 0 || tokenVersion < 1 || jwtExpMs <= System.currentTimeMillis() || role.isBlank()) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        attributes.put(DmWsSessionRegistry.ATTR_IDENTITY,
                new DmWsAuthRevalidator.SessionIdentity(uid, username, role, tokenVersion, jwtExpMs));
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 握手后身份已绑定至 session attributes，无需 ThreadLocal
    }

    private boolean isValidServiceToken(String actual) {
        if (internalServiceTokenBytes.length == 0 || actual == null || actual.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(internalServiceTokenBytes, actual.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isOnlyDmV1(List<String> protocols) {
        boolean found = false;
        for (String header : protocols) {
            if (header == null) {
                return false;
            }
            for (String part : header.split(",")) {
                String token = part.trim();
                if (token.isEmpty()) {
                    continue;
                }
                if (!SUBPROTOCOL_DM_V1.equals(token)) {
                    return false;
                }
                found = true;
            }
        }
        return found;
    }
}
