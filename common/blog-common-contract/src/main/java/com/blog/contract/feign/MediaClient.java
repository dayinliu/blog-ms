package com.blog.contract.feign;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.MediaDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/** 管理端 → 媒体服务透传（契约 v1.0）。 */
@FeignClient(name = "media-service", contextId = "mediaAdmin")
public interface MediaClient {

    @GetMapping("/api/v1/media/list")
    Result<PageResult<MediaDTO>> list(@RequestParam("page") int page, @RequestParam("size") int size);
}
