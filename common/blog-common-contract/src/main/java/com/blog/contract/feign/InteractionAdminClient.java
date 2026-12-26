package com.blog.contract.feign;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ReportDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/** 管理端 → 互动/举报服务透传（契约 v2.0）。 */
@FeignClient(name = "interaction-service", contextId = "interactionAdmin")
public interface InteractionAdminClient {

    @GetMapping("/api/v1/interaction/admin/reports")
    Result<PageResult<ReportDTO>> listReports(@RequestParam("page") int page,
                                              @RequestParam("size") int size,
                                              @RequestParam(value = "status", required = false) String status,
                                              @RequestParam(value = "targetType", required = false) String targetType);

    @GetMapping("/api/v1/interaction/admin/reports/{id}")
    Result<ReportDTO> getReport(@PathVariable("id") Long id);

    /** 原子抢占举报单（PENDING 或超时 PROCESSING → PROCESSING），并发冲突返回 40901。 */
    @PostMapping("/api/v1/interaction/admin/reports/{id}/claim")
    Result<ReportDTO> claimReport(@PathVariable("id") Long id,
                                  @RequestParam(value = "claimToken", required = false) String claimToken);

    /** 下游处罚失败时按抢占令牌回退抢占（PROCESSING → PENDING）。 */
    @PostMapping("/api/v1/interaction/admin/reports/{id}/release")
    Result<Void> releaseReport(@PathVariable("id") Long id,
                               @RequestParam(value = "claimToken", required = false) String claimToken);

    @PutMapping("/api/v1/interaction/admin/reports/{id}/handle")
    Result<ReportDTO> handleReport(@PathVariable("id") Long id, @RequestBody Object body);
}
