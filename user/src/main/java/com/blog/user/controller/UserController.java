package com.blog.user.controller;

import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.user.dto.AuthResponse;
import com.blog.user.dto.BanRequest;
import com.blog.user.dto.LoginRequest;
import com.blog.user.dto.RegisterRequest;
import com.blog.user.dto.UpdateMeRequest;
import com.blog.user.dto.UpdateRoleRequest;
import com.blog.user.dto.UserProfileDTO;
import com.blog.user.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 用户服务对外接口（契约 v2.0，路径 /api/v1/user/**）。
 * 身份一律取 UserContext（由 common 的 UserContextFilter 从网关身份头注入）。
 * 公开接口 GET /{id}、GET /{id}/profile 由网关白名单放行（可选 JWT 透传登录态）。
 */
@RestController
@RequestMapping("/api/v1/user")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    public record PasswordChange(@NotBlank String currentPassword, @NotBlank String newPassword) {
        @Override public String toString() { return "PasswordChange[redacted]"; }
    }

    @PutMapping("/admin/password")
    public Result<Void> changePassword(@Valid @RequestBody PasswordChange req) {
        userService.changeAdminPassword(UserContext.requireAdmin().id(), req.currentPassword(), req.newPassword());
        return Result.ok();
    }

    @PostMapping("/register")
    public Result<AuthResponse> register(@Valid @RequestBody RegisterRequest req) {
        return Result.ok(userService.register(req));
    }

    @PostMapping("/login")
    public Result<AuthResponse> login(@Valid @RequestBody LoginRequest req) {
        return Result.ok(userService.login(req));
    }

    @GetMapping("/me")
    public Result<UserInfoDTO> me() {
        return Result.ok(userService.me(UserContext.require().id()));
    }

    @PutMapping("/me")
    public Result<UserInfoDTO> updateMe(@Valid @RequestBody UpdateMeRequest req) {
        return Result.ok(userService.updateMe(UserContext.require().id(), req));
    }

    /** 用户公开基础资料 [OPT_AUTH]：不返回 banReason/bannedAt（契约 v2.0 §1.1）。 */
    @GetMapping("/{id}")
    public Result<UserInfoDTO> profile(@PathVariable("id") long id) {
        return Result.ok(userService.getPublicProfile(id));
    }

    /**
     * 用户公开主页聚合 [OPT_AUTH]：基础资料 + 获赞/阅读/关注/粉丝/文章数
     * + 当前登录态 followed（契约 v2.0 §3.1）。下游异常统计降级 0。
     */
    @GetMapping("/{id}/profile")
    public Result<UserProfileDTO> userProfile(@PathVariable("id") long id) {
        UserContext.UserPrincipal viewer = UserContext.get();
        return Result.ok(userService.getUserProfile(id, viewer == null ? null : viewer.id()));
    }

    /** 用户分页列表 [ADMIN]：?page&size&keyword&status(ACTIVE/BANNED)。 */
    @GetMapping("/list")
    public Result<PageResult<UserInfoDTO>> list(@RequestParam(value = "page", defaultValue = "1") int page,
                                                @RequestParam(value = "size", defaultValue = "10") int size,
                                                @RequestParam(value = "keyword", required = false) String keyword,
                                                @RequestParam(value = "status", required = false) String status) {
        UserContext.requireAdmin();
        return Result.ok(userService.adminList(page, size, keyword, status));
    }

    @PutMapping("/{id}/role")
    public Result<UserInfoDTO> updateRole(@PathVariable("id") long id,
                                          @Valid @RequestBody UpdateRoleRequest req) {
        UserContext.UserPrincipal operator = UserContext.requireAdmin();
        return Result.ok(userService.updateRole(id, req.getRole(), operator.id()));
    }

    /** 封禁用户 [ADMIN]：{reason}；落库 + 立即写 Redis user:banned:{id}（契约 v2.0 §2.1.3）。 */
    @PutMapping("/{id}/ban")
    public Result<UserInfoDTO> ban(@PathVariable("id") long id,
                                   @Valid @RequestBody BanRequest req) {
        UserContext.UserPrincipal operator = UserContext.requireAdmin();
        return Result.ok(userService.ban(id, req.getReason(), operator.id()));
    }

    /** 解封用户 [ADMIN]：落库恢复 ACTIVE + 立即删 Redis user:banned:{id}。 */
    @PutMapping("/{id}/unban")
    public Result<UserInfoDTO> unban(@PathVariable("id") long id) {
        UserContext.requireAdmin();
        return Result.ok(userService.unban(id));
    }

    /** 路径参数非数字（如 /api/v1/user/abc）按参数错误处理，而不是 50001。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return Result.fail(ErrorCode.BAD_REQUEST, "参数错误");
    }
}
