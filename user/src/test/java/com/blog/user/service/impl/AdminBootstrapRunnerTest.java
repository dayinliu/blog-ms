package com.blog.user.service.impl;

import com.blog.common.core.AuthCacheKeys;
import com.blog.user.entity.User;
import com.blog.user.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminBootstrapRunnerTest {

    @Mock
    private UserMapper userMapper;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void should_skip_when_password_is_blank() {
        AdminBootstrapRunner runner = new AdminBootstrapRunner(
                userMapper, passwordEncoder, redisTemplate, "admin", "   ");
        runner.run(null);
        verify(userMapper, never()).selectOne(any());
        verify(userMapper, never()).insert(any(User.class));
    }

    /** P1-1：引导管理员首次建号必须显式写入 tokenVersion=1（历史 0 值会导致改密条件永久失配）。 */
    @Test
    void should_create_admin_with_tokenVersion1_when_not_exists() {
        when(userMapper.selectOne(any())).thenReturn(null);
        AdminBootstrapRunner runner = new AdminBootstrapRunner(
                userMapper, passwordEncoder, redisTemplate, "admin", "TestPass123!");

        runner.run(null);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).insert(captor.capture());
        User created = captor.getValue();
        assertThat(created.getUsername()).isEqualTo("admin");
        assertThat(created.getRole()).isEqualTo("ADMIN");
        assertThat(created.getStatus()).isEqualTo(User.STATUS_ACTIVE);
        assertThat(created.getTokenVersion()).isEqualTo(1);
        assertThat(passwordEncoder.matches("TestPass123!", created.getPassword())).isTrue();
    }

    @Test
    void should_sync_password_role_and_status_when_drifted() {
        User existing = new User();
        existing.setId(1L);
        existing.setUsername("admin");
        existing.setPassword(passwordEncoder.encode("OldPass123!"));
        existing.setRole("USER");
        existing.setStatus(User.STATUS_BANNED);
        when(userMapper.selectOne(any())).thenReturn(existing);

        AdminBootstrapRunner runner = new AdminBootstrapRunner(
                userMapper, passwordEncoder, redisTemplate, "admin", "NewPass123!");
        runner.run(null);

        verify(userMapper).update(any(), any());
    }

    /**
     * P1-2：syncExisting 发生变更时递增 token_version（存量 &lt;1 归一后置 2）并强刷 Redis
     * 权威鉴权态（硬覆写 user:auth:{uid}）、清除兼容封禁键 user:banned:{uid}。
     */
    @Test
    void should_bumpTokenVersion_andFlushRedis_when_syncedWithChanges() {
        User existing = new User();
        existing.setId(7L);
        existing.setUsername("admin");
        existing.setPassword(passwordEncoder.encode("OldPass123!"));
        existing.setRole("USER");
        existing.setStatus(User.STATUS_BANNED);
        existing.setTokenVersion(4);
        when(userMapper.selectOne(any())).thenReturn(existing);

        AdminBootstrapRunner runner = new AdminBootstrapRunner(
                userMapper, passwordEncoder, redisTemplate, "admin", "NewPass123!");
        runner.run(null);

        // tv=4 → 递增为 5，并硬覆写（set 而非 setIfAbsent）权威鉴权态、删除封禁键
        verify(valueOperations).set(AuthCacheKeys.USER_AUTH_STATE_PREFIX + 7, "ACTIVE|ADMIN|5|");
        verify(redisTemplate).delete(AuthCacheKeys.USER_BANNED_PREFIX + 7);
        verify(userMapper).update(any(), any());
    }

    /** P1-2：存量历史 token_version=0（旧版引导建号）同步时归一为 2。 */
    @Test
    void should_normalizeLegacyZeroTokenVersion_toTwo() {
        User existing = new User();
        existing.setId(8L);
        existing.setUsername("admin");
        existing.setPassword(passwordEncoder.encode("OldPass123!"));
        existing.setRole("ADMIN");
        existing.setStatus(User.STATUS_ACTIVE);
        existing.setTokenVersion(0);
        when(userMapper.selectOne(any())).thenReturn(existing);

        AdminBootstrapRunner runner = new AdminBootstrapRunner(
                userMapper, passwordEncoder, redisTemplate, "admin", "NewPass123!");
        runner.run(null);

        verify(valueOperations).set(AuthCacheKeys.USER_AUTH_STATE_PREFIX + 8, "ACTIVE|ADMIN|2|");
    }

    /** 已全部同步（且 tv 正常）时不做任何更新、不触碰 Redis。 */
    @Test
    void should_not_update_when_already_synced() {
        User existing = new User();
        existing.setId(1L);
        existing.setUsername("admin");
        existing.setPassword(passwordEncoder.encode("SamePass123!"));
        existing.setRole("ADMIN");
        existing.setStatus(User.STATUS_ACTIVE);
        existing.setTokenVersion(1);
        when(userMapper.selectOne(any())).thenReturn(existing);

        AdminBootstrapRunner runner = new AdminBootstrapRunner(
                userMapper, passwordEncoder, redisTemplate, "admin", "SamePass123!");
        runner.run(null);

        verify(userMapper, never()).update(any(), any());
        verify(redisTemplate, never()).delete(any(String.class));
    }

    /** P1-2：Redis 不可用时降级告警，不阻断启动。 */
    @Test
    void should_degradeGracefully_when_redisUnavailable() {
        User existing = new User();
        existing.setId(9L);
        existing.setUsername("admin");
        existing.setPassword(passwordEncoder.encode("OldPass123!"));
        existing.setRole("USER");
        existing.setStatus(User.STATUS_ACTIVE);
        when(userMapper.selectOne(any())).thenReturn(existing);
        org.mockito.Mockito.doThrow(new RuntimeException("redis down"))
                .when(valueOperations).set(any(String.class), any(String.class));

        AdminBootstrapRunner runner = new AdminBootstrapRunner(
                userMapper, passwordEncoder, redisTemplate, "admin", "NewPass123!");

        org.assertj.core.api.Assertions.assertThatCode(() -> runner.run(null)).doesNotThrowAnyException();
        verify(userMapper).update(any(), any());
    }

    // ---------- P1-2：启动顺序保障 ----------

    @Nested
    class StartupOrder {

        @Test
        void bootstrapRunner_mustRunBeforeBanCacheWarmup() {
            Order bootstrapOrder = AdminBootstrapRunner.class.getAnnotation(Order.class);
            Order warmupOrder = BanCacheWarmup.class.getAnnotation(Order.class);

            assertThat(bootstrapOrder).as("AdminBootstrapRunner 应标注 @Order(1)").isNotNull();
            assertThat(warmupOrder).as("BanCacheWarmup 应标注 @Order(2)").isNotNull();
            assertThat(bootstrapOrder.value()).isLessThan(warmupOrder.value());
        }
    }
}
