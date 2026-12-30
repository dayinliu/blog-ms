package com.blog.interaction.dm.service;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** DmRateLimiter Redis TIME + Lua 频控与 fail-closed 单测。 */
class DmRateLimiterTest {

    @Test
    @SuppressWarnings("unchecked")
    void reserveAllowsRejectsFailsClosedAndReleases() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ZSetOperations<String, String> zset = mock(ZSetOperations.class);
        when(redis.opsForZSet()).thenReturn(zset);
        DmRateLimiter limiter = new DmRateLimiter(redis);

        // 允许
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any(), any(), any()))
                .thenReturn(List.of(1L, "0"));
        DmRateLimiter.Reservation r = limiter.reserve(101L, "uuid-1");
        assertThat(r.key()).isEqualTo("dm:rate:101");
        assertThat(r.member()).startsWith("uuid-1:");

        // 释放仅删本人唯一预留
        limiter.release(r);
        verify(zset).remove(r.key(), r.member());
        limiter.release(null);

        // 超限 -> 40901 + Retry-After
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any(), any(), any()))
                .thenReturn(List.of(0L, "2"));
        assertThatThrownBy(() -> limiter.reserve(101L, "uuid-2"))
                .isInstanceOf(DmRateLimiter.RateLimitedException.class)
                .satisfies(ex -> {
                    DmRateLimiter.RateLimitedException rle = (DmRateLimiter.RateLimitedException) ex;
                    assertThat(rle.getCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(rle.getRetryAfterSeconds()).isEqualTo(2L);
                });

        // Redis 不可用 -> fail-closed 50001
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("redis down"));
        assertThatThrownBy(() -> limiter.acquire(101L))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(ErrorCode.SERVER_ERROR);
    }
}
