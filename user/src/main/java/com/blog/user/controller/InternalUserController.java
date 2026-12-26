package com.blog.user.controller;

import com.blog.common.core.Result;
import com.blog.contract.dto.UserAuthStateDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.dto.UserStatsDTO;
import com.blog.user.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 内部 Feign 接口（契约 v2.0）：仅供内网其他服务调用，不走网关、不做鉴权。
 * 与 contract 模块的 UserClient（contextId=userInternal）一一对应。
 */
@RestController
@RequestMapping("/internal/user")
@RequiredArgsConstructor
public class InternalUserController {

    private final UserService userService;

    @GetMapping("/{id}")
    public Result<UserInfoDTO> getById(@PathVariable("id") long id) {
        return Result.ok(userService.internalGetById(id));
    }

    /** 批量查用户（契约 v2.0 §3.1）：{ids: List<Long>} → Map&lt;Long, UserInfoDTO&gt;，缺失 id 不在结果中。 */
    @PostMapping("/batch")
    public Result<Map<Long, UserInfoDTO>> batch(@RequestBody List<Long> ids) {
        return Result.ok(userService.internalBatch(ids));
    }

    @GetMapping("/ids")
    public Result<List<Long>> allUserIds() {
        return Result.ok(userService.internalAllUserIds());
    }

    /** 平台用户运营统计（契约 v2.0 §3.1）：{totalUsers, bannedUsers, newUsers7d}。 */
    @GetMapping("/stats")
    public Result<UserStatsDTO> stats() {
        return Result.ok(userService.internalStats());
    }

    /** 权威实时鉴权态：网关 Redis 缓存未命中或重启丢数据后回源校验并回填。 */
    @GetMapping("/{id}/auth-state")
    public Result<UserAuthStateDTO> authState(@PathVariable("id") long id) {
        return Result.ok(userService.internalAuthState(id));
    }
}
