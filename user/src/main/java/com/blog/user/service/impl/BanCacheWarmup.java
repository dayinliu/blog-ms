package com.blog.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.blog.common.core.AuthCacheKeys;
import com.blog.user.entity.User;
import com.blog.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 权威鉴权态 Redis 预热（R2-SEC-B03 强化版）：
 * <p>user-service 启动时将库中用户的权威状态（{@code status|role|token_version|banReason}）
 * 预热至 Redis {@code user:auth:{uid}}（并对封禁用户同步写兼容键 {@code user:banned:{uid}}）；
 * 即使运行期 Redis 独立重启清库，网关在缓存未命中时也会自动回源 {@code /internal/user/{id}/auth-state}
 * 校验数据库权威状态并回填缓存，确保封禁态与权限版本永不静默丢失。</p>
 */
@Slf4j
@Component
@org.springframework.core.annotation.Order(2)
@RequiredArgsConstructor
public class BanCacheWarmup implements ApplicationRunner {

    private final UserMapper userMapper;
    private final StringRedisTemplate redisTemplate;

    @Override
    public void run(ApplicationArguments args) {
        List<User> users;
        try {
            users = userMapper.selectList(new LambdaQueryWrapper<User>()
                    .select(User::getId, User::getRole, User::getStatus, User::getBanReason, User::getTokenVersion));
        } catch (Exception e) {
            log.warn("权威鉴权态预热查询数据库失败，运行期将由网关按需回源兜底: {}", e.getMessage());
            return;
        }
        if (users.isEmpty()) {
            log.info("权威鉴权态预热完成：当前无用户记录");
            return;
        }
        int ok = 0;
        int bannedCount = 0;
        for (User user : users) {
            try {
                String status = StringUtils.hasText(user.getStatus()) ? user.getStatus() : User.STATUS_ACTIVE;
                int tv = user.getTokenVersion() == null || user.getTokenVersion() < 1 ? 1 : user.getTokenVersion();
                String reason = User.STATUS_BANNED.equals(status)
                        ? (StringUtils.hasText(user.getBanReason()) ? user.getBanReason() : UserServiceImpl.DEFAULT_BAN_REASON)
                        : "";
                String encoded = AuthCacheKeys.encodeAuthState(status, user.getRole(), tv, reason);
                redisTemplate.opsForValue().set(AuthCacheKeys.USER_AUTH_STATE_PREFIX + user.getId(), encoded);
                if (User.STATUS_BANNED.equals(status)) {
                    redisTemplate.opsForValue().set(AuthCacheKeys.USER_BANNED_PREFIX + user.getId(), reason);
                    bannedCount++;
                }
                ok++;
            } catch (Exception e) {
                log.warn("权威鉴权态预热写 Redis 失败 uid={}: {}", user.getId(), e.getMessage());
            }
        }
        log.info("权威鉴权态预热完成：共 {} 名用户（含封禁 {} 名），成功写入 {} 条", users.size(), bannedCount, ok);
    }
}
