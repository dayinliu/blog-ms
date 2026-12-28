package com.blog.user.service;

import com.blog.contract.dto.UserAuthStateDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.dto.UserStatsDTO;
import com.blog.common.core.PageResult;
import com.blog.user.dto.AuthResponse;
import com.blog.user.dto.LoginRequest;
import com.blog.user.dto.RegisterRequest;
import com.blog.user.dto.UpdateMeRequest;
import com.blog.user.dto.UserProfileDTO;

import java.util.List;
import java.util.Map;

/** 用户服务（契约 v2.0）。 */
public interface UserService {

    AuthResponse register(RegisterRequest req);

    /** 登录；status=BANNED 拒绝签发 JWT（40301，附封禁原因）。 */
    AuthResponse login(LoginRequest req);

    void changeAdminPassword(long uid, String currentPassword, String newPassword);

    /** 当前登录用户资料（读 X-User-Id，含封禁态字段）。 */
    UserInfoDTO me(long uid);

    /** 更新个人资料，null 字段不更新。 */
    UserInfoDTO updateMe(long uid, UpdateMeRequest req);

    /** 公开资料（不含密码与 banReason/bannedAt）。 */
    UserInfoDTO getPublicProfile(long id);

    /**
     * 公开主页聚合（契约 v2.0 §3.1）：基础资料 + 文章/阅读/获赞统计（ArticleInternalClient）
     * + 关注/粉丝/获赞态（InteractionInternalClient）。viewerId 为当前登录用户（可空），
     * 任一下游异常降级为 0/false。
     */
    UserProfileDTO getUserProfile(long id, Long viewerId);

    /** 管理员分页用户列表，keyword 模糊匹配用户名/昵称，status 可选筛选 ACTIVE/BANNED。 */
    PageResult<UserInfoDTO> adminList(int page, int size, String keyword, String status);

    /**
     * 管理员调整角色，role 仅支持 USER/ADMIN。
     * 禁止降级自己（operatorId == id 且非 ADMIN）或最后一个管理员，违规 40001。
     */
    UserInfoDTO updateRole(long id, String role, long operatorId);

    /**
     * 管理员封禁用户（契约 v2.0 §2.1.3）：落库 status=BANNED + 立即写 Redis
     * user:banned:{id}（value=封禁原因）；禁止封禁自己/管理员账号。
     */
    UserInfoDTO ban(long id, String reason, long operatorId);

    /** 管理员解封用户：落库恢复 ACTIVE + 立即删 Redis user:banned:{id}。 */
    UserInfoDTO unban(long id);

    /** 内部 Feign：按 id 查用户，不存在抛 40401。 */
    UserInfoDTO internalGetById(long id);

    /** 内部 Feign：批量按 id 查用户（key=userId，缺失 id 不出现在结果中）。 */
    Map<Long, UserInfoDTO> internalBatch(List<Long> ids);

    /** 内部 Feign：全部未删除、USER 角色的用户 id（article.published 全员通知用）。 */
    List<Long> internalAllUserIds();

    /** 内部 Feign：平台用户运营统计 {totalUsers, bannedUsers, newUsers7d}。 */
    UserStatsDTO internalStats();

    /** 内部接口：按 id 查用户权威实时鉴权态（status/role/tokenVersion/banReason），供网关缓存缺失/故障回源。 */
    UserAuthStateDTO internalAuthState(long id);
}
