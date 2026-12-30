package com.blog.contract.feign;

import com.blog.common.core.Result;
import com.blog.contract.dto.UserAuthStateDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * 权威实时鉴权态内部契约（DM v1.0 §7.6）：供 interaction-service 在 WS 推送前复核用户状态。
 * 与 {@code UserClient} 拆分独立 contextId，避免 Feign Bean 命名冲突。
 */
@FeignClient(name = "user-service", contextId = "userAuthInternal")
public interface UserAuthClient {

    /** Redis user:auth:{uid} 缓存缺失或异常时回源数据库权威态。 */
    @GetMapping("/internal/user/{id}/auth-state")
    Result<UserAuthStateDTO> authState(@PathVariable("id") Long id);
}
