package com.blog.contract.feign;

import com.blog.common.core.Result;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.dto.UserStatsDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;
import java.util.Map;

/** 用户服务内部接口（契约 v2.0）。 */
@FeignClient(name = "user-service", contextId = "userInternal")
public interface UserClient {

    @GetMapping("/internal/user/{id}")
    Result<UserInfoDTO> getById(@PathVariable("id") Long id);

    /** 批量查询用户信息（key = userId）。 */
    @PostMapping("/internal/user/batch")
    Result<Map<Long, UserInfoDTO>> batchGetByIds(@RequestBody List<Long> ids);

    /** 全部未删除、USER 角色的用户 id（向下兼容 v1.0）。 */
    @GetMapping("/internal/user/ids")
    Result<List<Long>> allUserIds();

    /** 平台用户运营统计。 */
    @GetMapping("/internal/user/stats")
    Result<UserStatsDTO> stats();
}
