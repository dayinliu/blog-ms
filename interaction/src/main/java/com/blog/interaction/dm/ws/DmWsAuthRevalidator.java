package com.blog.interaction.dm.ws;

import com.blog.common.core.AuthCacheKeys;
import com.blog.common.core.Result;
import com.blog.contract.dto.UserAuthStateDTO;
import com.blog.contract.feign.UserAuthClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * WS 连接持续鉴权复核器（DM v1.0 §7.6）：
 * <ul>
 *   <li>到达 {@code jwtExpiresAtMs} 立即失效；</li>
 *   <li>优先读取 Redis {@code user:auth:{uid}}（严格解析 {@code status|role|tv|banReason}）；</li>
 *   <li>缓存缺失或 Redis 异常时回源 {@code UserAuthClient#authState(uid)}；</li>
 *   <li>损坏状态、用户不存在、封禁、角色失配、tokenVersion 变化或双源均不可达一律 fail-closed 断连。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DmWsAuthRevalidator {

    private final StringRedisTemplate redisTemplate;
    private final UserAuthClient userAuthClient;

    public enum Status {
        OK, EXPIRED, BANNED, REVOKED, UNAVAILABLE
    }

    /** WS 会话绑定的不可变可信身份（握手后不依赖 ThreadLocal）。 */
    public record SessionIdentity(long uid, String username, String role, int tokenVersion, long jwtExpiresAtMs) {
    }

    /** 复核当前会话身份是否仍然权威有效。 */
    public Status revalidate(SessionIdentity id, long nowMs) {
        if (id == null || id.uid() <= 0 || id.tokenVersion() < 1 || id.jwtExpiresAtMs() <= 0) {
            return Status.REVOKED;
        }
        if (nowMs >= id.jwtExpiresAtMs()) {
            return Status.EXPIRED;
        }
        String raw = null;
        boolean redisError = false;
        try {
            raw = redisTemplate.opsForValue().get(AuthCacheKeys.USER_AUTH_STATE_PREFIX + id.uid());
        } catch (Exception e) {
            redisError = true;
            log.warn("DM WS 复核读 Redis 异常，回源 user-service uid={}: {}", id.uid(), e.getMessage());
        }
        if (raw != null && !raw.isBlank()) {
            return evaluateRawCache(id, raw);
        }
        if (redisError) {
            log.debug("DM WS 权威缓存不可用，尝试回源 uid={}", id.uid());
        }
        return fallbackUserService(id);
    }

    private Status evaluateRawCache(SessionIdentity id, String raw) {
        String[] parts = raw.split("\\|", 4);
        if (parts.length < 3) {
            return Status.UNAVAILABLE;
        }
        String status = parts[0].trim();
        String role = parts[1].trim();
        int currentTv;
        try {
            currentTv = Integer.parseInt(parts[2].trim());
        } catch (NumberFormatException e) {
            return Status.UNAVAILABLE;
        }
        if ((!"ACTIVE".equals(status) && !"BANNED".equals(status)) || currentTv < 1) {
            return Status.UNAVAILABLE;
        }
        return evaluate(id, status, role, currentTv);
    }

    private Status fallbackUserService(SessionIdentity id) {
        try {
            Result<UserAuthStateDTO> resp = userAuthClient.authState(id.uid());
            if (resp == null) {
                return Status.UNAVAILABLE;
            }
            if (resp.getCode() == com.blog.common.core.ErrorCode.NOT_FOUND) {
                return Status.REVOKED;
            }
            if (resp.getCode() != Result.OK || resp.getData() == null) {
                return Status.UNAVAILABLE;
            }
            UserAuthStateDTO data = resp.getData();
            String status = data.getStatus() == null ? "" : data.getStatus().trim();
            int currentTv = data.getTokenVersion() == null ? 0 : data.getTokenVersion();
            if ((!"ACTIVE".equals(status) && !"BANNED".equals(status)) || currentTv < 1) {
                return Status.UNAVAILABLE;
            }
            return evaluate(id, status, data.getRole(), currentTv);
        } catch (Exception e) {
            log.error("DM WS 复核回源 user-service 失败（fail-closed）uid={}: {}", id.uid(), e.getMessage());
            return Status.UNAVAILABLE;
        }
    }

    private Status evaluate(SessionIdentity id, String status, String role, int currentTv) {
        if ("BANNED".equals(status)) {
            return Status.BANNED;
        }
        if (id.tokenVersion() != currentTv) {
            return Status.REVOKED;
        }
        if (role != null && !role.isBlank() && !role.equals(id.role())) {
            return Status.REVOKED;
        }
        return Status.OK;
    }
}
