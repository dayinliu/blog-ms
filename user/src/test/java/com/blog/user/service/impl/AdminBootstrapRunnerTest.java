package com.blog.user.service.impl;

import com.blog.user.entity.User;
import com.blog.user.mapper.UserMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminBootstrapRunnerTest {

    @Mock
    private UserMapper userMapper;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Test
    void should_skip_when_password_is_blank() {
        AdminBootstrapRunner runner = new AdminBootstrapRunner(userMapper, passwordEncoder, "admin", "   ");
        runner.run(null);
        verify(userMapper, never()).selectOne(any());
        verify(userMapper, never()).insert(any(User.class));
    }

    @Test
    void should_create_admin_when_not_exists() {
        when(userMapper.selectOne(any())).thenReturn(null);
        AdminBootstrapRunner runner = new AdminBootstrapRunner(userMapper, passwordEncoder, "admin", "TestPass123!");

        runner.run(null);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).insert(captor.capture());
        User created = captor.getValue();
        assertThat(created.getUsername()).isEqualTo("admin");
        assertThat(created.getRole()).isEqualTo("ADMIN");
        assertThat(created.getStatus()).isEqualTo(User.STATUS_ACTIVE);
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

        AdminBootstrapRunner runner = new AdminBootstrapRunner(userMapper, passwordEncoder, "admin", "NewPass123!");
        runner.run(null);

        verify(userMapper).update(any(), any());
    }

    @Test
    void should_not_update_when_already_synced() {
        User existing = new User();
        existing.setId(1L);
        existing.setUsername("admin");
        existing.setPassword(passwordEncoder.encode("SamePass123!"));
        existing.setRole("ADMIN");
        existing.setStatus(User.STATUS_ACTIVE);
        when(userMapper.selectOne(any())).thenReturn(existing);

        AdminBootstrapRunner runner = new AdminBootstrapRunner(userMapper, passwordEncoder, "admin", "SamePass123!");
        runner.run(null);

        verify(userMapper, never()).update(any(), any());
    }
}
