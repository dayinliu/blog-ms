package com.blog.common.core;

import jakarta.servlet.http.HttpServletRequest;

/** 当前登录用户上下文：由 UserContextFilter 从网关身份头填充（契约 v1.0）。 */
public final class UserContext {

    private static final ThreadLocal<UserPrincipal> HOLDER = new ThreadLocal<>();

    public record UserPrincipal(long id, String username, String role) {
        public boolean isAdmin() {
            return Roles.ADMIN.equals(role);
        }
    }

    private UserContext() {
    }

    public static void set(UserPrincipal principal) {
        HOLDER.set(principal);
    }

    public static UserPrincipal get() {
        return HOLDER.get();
    }

    /** 取当前用户；未登录抛 40101。 */
    public static UserPrincipal require() {
        UserPrincipal p = HOLDER.get();
        if (p == null) {
            throw BizException.unauthorized("请先登录");
        }
        return p;
    }

    public static UserPrincipal requireAdmin() {
        UserPrincipal p = require();
        if (!p.isAdmin()) {
            throw BizException.forbidden("需要管理员权限");
        }
        return p;
    }

    /** 校验当前用户为资源所有者或管理员，否则抛 40301。 */
    public static UserPrincipal requireOwnerOrAdmin(Long ownerId, String message) {
        UserPrincipal p = require();
        if (!p.isAdmin() && (ownerId == null || !ownerId.equals(p.id()))) {
            throw BizException.forbidden(message == null ? "无权操作他人资源" : message);
        }
        return p;
    }

    /** 校验当前用户必须为资源所有者本人，否则抛 40301。 */
    public static UserPrincipal requireOwner(Long ownerId, String message) {
        UserPrincipal p = require();
        if (ownerId == null || !ownerId.equals(p.id())) {
            throw BizException.forbidden(message == null ? "仅本人可执行此操作" : message);
        }
        return p;
    }

    public static void clear() {
        HOLDER.remove();
    }

    /** 从请求头解析（缺失/非法时返回 null 而不是抛错，匿名接口依赖此行为）。 */
    public static UserPrincipal from(HttpServletRequest request) {
        String uid = request.getHeader(AuthHeaders.USER_ID);
        String username = request.getHeader(AuthHeaders.USERNAME);
        String role = request.getHeader(AuthHeaders.USER_ROLE);
        if (uid == null || username == null || role == null) {
            return null;
        }
        try {
            return new UserPrincipal(Long.parseLong(uid), username, role);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
