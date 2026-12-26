package com.blog.contract.feign;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.UserInfoDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/** 管理端 → 用户服务透传（契约 v2.0）。 */
@FeignClient(name = "user-service", contextId = "userAdmin")
public interface UserAdminClient {

    @GetMapping("/api/v1/user/list")
    Result<PageResult<UserInfoDTO>> list(@RequestParam("page") int page, @RequestParam("size") int size,
                                         @RequestParam(value = "keyword", required = false) String keyword);

    @GetMapping("/api/v1/user/list")
    Result<PageResult<UserInfoDTO>> listByStatus(@RequestParam("page") int page, @RequestParam("size") int size,
                                                 @RequestParam(value = "keyword", required = false) String keyword,
                                                 @RequestParam(value = "status", required = false) String status);

    @PutMapping("/api/v1/user/{id}/role")
    Result<Void> updateRole(@PathVariable("id") Long id, @RequestBody Object body);

    @PutMapping("/api/v1/user/{id}/ban")
    Result<UserInfoDTO> ban(@PathVariable("id") Long id, @RequestBody Object body);

    @PutMapping("/api/v1/user/{id}/unban")
    Result<UserInfoDTO> unban(@PathVariable("id") Long id);
}
