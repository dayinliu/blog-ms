package com.blog.interaction.dm.service;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.feign.UserClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 私信专用用户状态校验器（DM v1.0 §2.5.2）：严格区分 40401 / 40301 / 50001，
 * 不复用吞并异常的 {@code requireUserExists()}。
 *
 * <p>发送、上传、关注、拉黑等操作必须在取得数据库关系锁之前完成本校验，
 * 锁内不得执行同步远程用户查询。权威状态不可确认时失败关闭（50001）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DmUserValidator {

    private final UserClient userClient;

    /**
     * 校验用户存在且处于 ACTIVE：明确不存在/明确用户不存在业务码 → 40401；
     * BANNED → 40301；超时/连接失败/HTTP 5xx/损坏响应/未知状态 → 50001。
     */
    public UserInfoDTO requireActive(long userId) {
        return requireActive(userId, "对方账号已被封禁");
    }

    /** 校验指定用户存在且 ACTIVE，可定制封禁提示（区分本人/对方）。 */
    public UserInfoDTO requireActive(long userId, String bannedMessage) {
        Result<UserInfoDTO> resp;
        try {
            resp = userClient.getById(userId);
        } catch (Exception e) {
            log.warn("DM 用户状态回源异常（fail-closed）uid={}: {}", userId, e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "用户状态服务暂不可用，请稍后重试");
        }
        if (resp == null) {
            throw new BizException(ErrorCode.SERVER_ERROR, "用户状态服务响应异常，请稍后重试");
        }
        if (resp.getCode() == ErrorCode.NOT_FOUND) {
            throw BizException.notFound("用户不存在");
        }
        if (resp.getCode() != Result.OK) {
            throw new BizException(ErrorCode.SERVER_ERROR, "用户状态服务暂不可用，请稍后重试");
        }
        UserInfoDTO user = resp.getData();
        if (user == null || user.getId() == null || user.getId() != userId) {
            // 损坏响应：空数据或身份不匹配，失败关闭
            throw new BizException(ErrorCode.SERVER_ERROR, "用户状态服务响应异常，请稍后重试");
        }
        String status = user.getStatus() == null ? "" : user.getStatus().trim();
        if ("BANNED".equalsIgnoreCase(status)) {
            throw BizException.forbidden(bannedMessage);
        }
        if (!"ACTIVE".equalsIgnoreCase(status)) {
            throw new BizException(ErrorCode.SERVER_ERROR, "用户状态无法确认，请稍后重试");
        }
        return user;
    }
}
