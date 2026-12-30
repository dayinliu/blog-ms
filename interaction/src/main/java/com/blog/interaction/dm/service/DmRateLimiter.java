package com.blog.interaction.dm.service;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * 私信发送频控（DM v1.0 §4.6）：用户级共享滑动窗口 {@code dm:rate:{uid}}，
 * 所有会话/设备/实例/消息类型合并计算：1 秒窗口 2 条、60 秒窗口 30 条。
 *
 * <p>Redis TIME + Lua 原子执行过期清理、计数、准入与写入；每个预留使用唯一标识
 * （关联用户、客户端请求号与本次执行标识）；事务失败时通过 {@link #release(Reservation)}
 * 仅释放本次执行真实持有的预留，绝不误删其他已提交请求的名额。</p>
 *
 * <p>Redis 不可用失败关闭（50001），已授权历史读取仍可用。超限返回 HTTP 429 / 40901 + Retry-After（秒）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DmRateLimiter {

    public static final String RATE_KEY_PREFIX = "dm:rate:";
    static final int MAX_PER_SECOND = 2;
    static final int MAX_PER_MINUTE = 30;
    static final long SEC_WINDOW_MS = 1000L;
    static final long MIN_WINDOW_MS = 60_000L;

    /**
     * KEYS[1]=dm:rate:{uid}；
     * ARGV：member、secWindowMs、minWindowMs、secLimit、minLimit。
     * 使用 Redis TIME 取得权威毫秒时间戳，原子清理、统计、准入并写入；
     * 拒绝时按最早出窗槽位精确计算可恢复等待毫秒数（取两窗口需要等待的较大值）。
     */
    private static final DefaultRedisScript<List> RATE_SCRIPT = new DefaultRedisScript<>("""
            local key = KEYS[1]
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            local member = ARGV[1]
            local secWindow = tonumber(ARGV[2])
            local minWindow = tonumber(ARGV[3])
            local secLimit = tonumber(ARGV[4])
            local minLimit = tonumber(ARGV[5])
            redis.call('ZREMRANGEBYSCORE', key, '-inf', now - minWindow)
            local secCount = redis.call('ZCOUNT', key, '(' .. (now - secWindow), now)
            local minCount = redis.call('ZCOUNT', key, '(' .. (now - minWindow), now)
            if secCount >= secLimit or minCount >= minLimit then
              local waitMs = 1000
              if secCount >= secLimit then
                local secEntries = redis.call('ZRANGEBYSCORE', key, '(' .. (now - secWindow), now, 'WITHSCORES')
                local idx = (secCount - secLimit) * 2 + 2
                if secEntries[idx] then
                  local w = (tonumber(secEntries[idx]) + secWindow) - now
                  if w > waitMs then waitMs = w end
                end
              end
              if minCount >= minLimit then
                local minEntries = redis.call('ZRANGEBYSCORE', key, '(' .. (now - minWindow), now, 'WITHSCORES')
                local idx = (minCount - minLimit) * 2 + 2
                if minEntries[idx] then
                  local w = (tonumber(minEntries[idx]) + minWindow) - now
                  if w > waitMs then waitMs = w end
                end
              end
              return {0, tostring(math.max(1, math.ceil(waitMs / 1000)))}
            end
            redis.call('ZADD', key, now, member)
            redis.call('PEXPIRE', key, minWindow)
            return {1, '0'}
            """, List.class);

    private final StringRedisTemplate redisTemplate;

    /** 单次执行持有的频控预留句柄（用于事务失败时精确释放本人预留）。 */
    public record Reservation(String key, String member) {
    }

    /** 频控拒绝异常（HTTP 429 / 40901 + Retry-After 秒）。 */
    public static class RateLimitedException extends BizException {
        private final long retryAfterSeconds;

        public RateLimitedException(long retryAfterSeconds) {
            super(ErrorCode.CONFLICT, "发送过于频繁，请稍后重试");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    /**
     * 申请一个发送名额（绑定客户端请求号与唯一执行标识）；不允许时抛 {@link RateLimitedException}。
     * Redis 任何异常失败关闭为 50001（fail-closed，无部分业务写入）。
     */
    public Reservation reserve(long uid, String clientMsgId) {
        String key = RATE_KEY_PREFIX + uid;
        String executionId = UUID.randomUUID().toString();
        String member = (clientMsgId == null || clientMsgId.isBlank() ? "na" : clientMsgId) + ":" + executionId;
        List<?> result;
        try {
            result = redisTemplate.execute(RATE_SCRIPT, List.of(key),
                    member,
                    String.valueOf(SEC_WINDOW_MS), String.valueOf(MIN_WINDOW_MS),
                    String.valueOf(MAX_PER_SECOND), String.valueOf(MAX_PER_MINUTE));
        } catch (Exception e) {
            log.error("DM 频控 Redis 不可用（fail-closed）uid={}: {}", uid, e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "消息服务暂不可用，请稍后重试");
        }
        long allowed = result == null || result.isEmpty() ? 0L : toLong(result.get(0));
        if (allowed != 1L) {
            long retryAfter = result != null && result.size() > 1 ? toLong(result.get(1)) : 1L;
            throw new RateLimitedException(Math.max(1L, retryAfter));
        }
        return new Reservation(key, member);
    }

    /** 兼容无 clientMsgId 调用。 */
    public void acquire(long uid) {
        reserve(uid, null);
    }

    /**
     * 事务失败时释放本次执行真实持有的预留（仅 ZREM 本人的唯一 member）；
     * 释放异常仅告警，残留最迟 1 分钟随窗口过期。
     */
    public void release(Reservation reservation) {
        if (reservation == null) {
            return;
        }
        try {
            redisTemplate.opsForZSet().remove(reservation.key(), reservation.member());
        } catch (Exception e) {
            log.warn("DM 频控预留释放失败 key={}: {}", reservation.key(), e.getMessage());
        }
    }

    private static long toLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
