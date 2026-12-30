package com.blog.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.blog.user.entity.User;
import com.blog.user.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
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
 * </ul>
 */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private static final String ROLE_ADMIN = "ADMIN";

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final String bootstrapUsername;
    private final String bootstrapPassword;

    public AdminBootstrapRunner(
            UserMapper userMapper,
            PasswordEncoder passwordEncoder,
            @Value("${blog.bootstrap-admin.username:admin}") String bootstrapUsername,
            @Value("${blog.bootstrap-admin.password:}") String bootstrapPassword) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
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
                admin.setTokenVersion(0);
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

        UpdateWrapper<User> update = new UpdateWrapper<User>()
                .eq("id", existing.getId())
                .set("role", ROLE_ADMIN)
                .set("status", User.STATUS_ACTIVE)
                .set("ban_reason", null)
                .set("banned_at", null);
        if (!passwordMatched) {
            update.set("password", passwordEncoder.encode(rawPassword));
        }
        userMapper.update(null, update);
        log.info("Bootstrap admin synced: username={}, passwordUpdated={}, roleUpdated={}, statusUpdated={}",
                username, !passwordMatched, !roleMatched, !statusMatched);
    }
}
