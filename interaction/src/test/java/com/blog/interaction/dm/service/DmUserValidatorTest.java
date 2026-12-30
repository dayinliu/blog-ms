package com.blog.interaction.dm.service;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.feign.UserClient;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** DmUserValidator 严格区分 40401 / 40301 / 50001 单测（DM-P-028）。 */
class DmUserValidatorTest {

    @Test
    void distinguishesActiveNotFoundBannedAndDependencyErrors() {
        UserClient client = mock(UserClient.class);
        DmUserValidator validator = new DmUserValidator(client);

        UserInfoDTO active = new UserInfoDTO();
        active.setId(101L);
        active.setStatus("ACTIVE");
        when(client.getById(101L)).thenReturn(Result.ok(active));
        assertThat(validator.requireActive(101L).getId()).isEqualTo(101L);

        // 明确不存在 -> 40401
        when(client.getById(404L)).thenReturn(Result.fail(ErrorCode.NOT_FOUND, "not found"));
        assertThatThrownBy(() -> validator.requireActive(404L))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(ErrorCode.NOT_FOUND);

        // 封禁 -> 40301
        UserInfoDTO banned = new UserInfoDTO();
        banned.setId(104L);
        banned.setStatus("BANNED");
        when(client.getById(104L)).thenReturn(Result.ok(banned));
        assertThatThrownBy(() -> validator.requireActive(104L))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        // 5xx / 异常 / null / 身份不匹配 / 未知状态 -> 50001
        when(client.getById(500L)).thenReturn(Result.fail(ErrorCode.SERVER_ERROR, "boom"));
        assertThatThrownBy(() -> validator.requireActive(500L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.SERVER_ERROR);

        when(client.getById(501L)).thenThrow(new RuntimeException("timeout"));
        assertThatThrownBy(() -> validator.requireActive(501L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.SERVER_ERROR);

        when(client.getById(502L)).thenReturn(null);
        assertThatThrownBy(() -> validator.requireActive(502L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.SERVER_ERROR);

        UserInfoDTO mismatched = new UserInfoDTO();
        mismatched.setId(999L);
        mismatched.setStatus("ACTIVE");
        when(client.getById(503L)).thenReturn(Result.ok(mismatched));
        assertThatThrownBy(() -> validator.requireActive(503L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.SERVER_ERROR);

        UserInfoDTO unknown = new UserInfoDTO();
        unknown.setId(504L);
        unknown.setStatus("MYSTERY");
        when(client.getById(504L)).thenReturn(Result.ok(unknown));
        assertThatThrownBy(() -> validator.requireActive(504L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.SERVER_ERROR);
    }
}
