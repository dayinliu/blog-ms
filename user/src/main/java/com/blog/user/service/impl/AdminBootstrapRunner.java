package com.blog.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.blog.common.core.AuthCacheKeys;
import com.blog.user.entity.User;
import com.blog.user.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 默认管理员启动引导器（策略：环境变量配置非空密码时，每次启动确保管理员存在并同步密码、角色与状态）。
 *
 * <ul>
 *   <li>通过 {@code BOOTSTRAP_ADMIN_USERNAME}（默认 {@code admin}）与
 *       {@code BOOTSTRAP_ADMIN_PASSWORD}（留空回退 {@code ADMIN_PASSWORD}）注入；</li>
 *   <li>密码均为空时直接跳过，不影响未配置环境与离线单测；</li>
 *   <li>日志仅记录用户名与同步动作，严禁输出明文密码或 BCrypt 密文。</li>
 *   <li>P1-2：{@code @Order(1)} 先于 {@link BanCacheWarmup}（{@code @Order(2)}）执行，
 *       确保预热读到同步后的权威状态；同步发生密码/角色/状态变更时递增 {@code token_version}
 *       （存量 {@code <1} 归一后置为 2），并强刷 Redis 权威鉴权态、清除兼容封禁键。</li>
 * </ul>
 */
@Component
@org.springframework.core.annotation.Order(1)
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private static final String ROLE_ADMIN = "ADMIN";

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final StringRedisTemplate redisTemplate;
    private final String bootstrapUsername;
    private final String bootstrapPassword;

    public AdminBootstrapRunner(
            UserMapper userMapper,
            PasswordEncoder passwordEncoder,
            StringRedisTemplate redisTemplate,
            @Value("${blog.bootstrap-admin.username:admin}") String bootstrapUsername,
            @Value("${blog.bootstrap-admin.password:}") String bootstrapPassword) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.redisTemplate = redisTemplate;
        this.bootstrapUsername = bootstrapUsername;
        this.bootstrapPassword = bootstrapPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (bootstrapPassword == null || bootstrapPassword.isBlank()) {
            return;
        }
        String username = bootstrapUsername == null ? "" : bootstrapUsername.trim();
        if (username.isEmpty()) {
            log.warn("Bootstrap admin skipped: username is blank");
            return;
        }

        User existing = findByUsername(username);
        if (existing == null) {
            try {
                User admin = new User();
                admin.setUsername(username);
                admin.setPassword(passwordEncoder.encode(bootstrapPassword));
                admin.setNickname("系统管理员");
                admin.setRole(ROLE_ADMIN);
                admin.setStatus(User.STATUS_ACTIVE);
                // P1-1：初始 tokenVersion 必须 >= 1，否则存量 JWT tv 校验与改密条件永久失配
                admin.setTokenVersion(1);
                userMapper.insert(admin);
                log.info("Bootstrap admin created: username={}", username);
                return;
            } catch (DuplicateKeyException race) {
                existing = findByUsername(username);
                if (existing == null) {
                    throw race;
                }
            }
        }

        syncExisting(existing, username, bootstrapPassword);
    }

    private User findByUsername(String username) {
        return userMapper.selectOne(
                new QueryWrapper<User>().eq("username", username));
    }

    private void syncExisting(User existing, String username, String rawPassword) {
        boolean passwordMatched = existing.getPassword() != null
                && passwordEncoder.matches(rawPassword, existing.getPassword());
        boolean roleMatched = ROLE_ADMIN.equals(existing.getRole());
        boolean statusMatched = User.STATUS_ACTIVE.equals(existing.getStatus());

        if (passwordMatched && roleMatched && statusMatched) {
            log.info("Bootstrap admin already synced: username={}", username);
            return;
        }

        // P1-2：同步发生密码/角色/状态变更时递增 token_version，吊销存量 JWT；
        // 存量历史值 <1（旧版引导建号写入 0）先归一到 >=1 再递增
        int rawTv = existing.getTokenVersion() == null ? 0 : existing.getTokenVersion();
        int nextTv = rawTv < 1 ? 2 : rawTv + 1;
        UpdateWrapper<User> update = new UpdateWrapper<User>()
                .eq("id", existing.getId())
                .set("role", ROLE_ADMIN)
                .set("status", User.STATUS_ACTIVE)
                .set("ban_reason", null)
                .set("banned_at", null)
                .set("token_version", nextTv);
        if (!passwordMatched) {
            update.set("password", passwordEncoder.encode(rawPassword));
        }
        userMapper.update(null, update);
        flushAuthCache(existing.getId(), nextTv);
        log.info("Bootstrap admin synced: username={}, passwordUpdated={}, roleUpdated={}, statusUpdated={}, tokenVersion={}",
                username, !passwordMatched, !roleMatched, !statusMatched, nextTv);
    }

    /**
     * P1-2：同步变更后强刷 Redis 权威鉴权态（{@code user:auth:{uid}} 硬覆写，不依赖 setIfAbsent）
     * 并清除兼容封禁键 {@code user:banned:{uid}}。Redis 不可用时降级告警不阻断启动
     * （网关缓存未命中会按需回源数据库），正常 Redis 必强刷，避免旧 BANNED 缓存压过新权威状态。
     */
    private void flushAuthCache(long uid, int nextTv) {
        try {
            redisTemplate.opsForValue().set(AuthCacheKeys.USER_AUTH_STATE_PREFIX + uid,
                    AuthCacheKeys.encodeAuthState(User.STATUS_ACTIVE, ROLE_ADMIN, nextTv, ""));
            redisTemplate.delete(AuthCacheKeys.USER_BANNED_PREFIX + uid);
        } catch (Exception e) {
            log.warn("Bootstrap admin Redis 鉴权态刷新失败（网关将按需回源兜底）uid={}: {}", uid, e.getMessage());
        }
    }
}
