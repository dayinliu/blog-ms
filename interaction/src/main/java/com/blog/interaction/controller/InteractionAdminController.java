package com.blog.interaction.controller;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ReportDTO;
import com.blog.interaction.dto.ReportHandleRequest;
import com.blog.interaction.service.InteractionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 互动管理端接口（契约 v2.0 §3.3，前缀 /api/v1/interaction/admin），
 * 供 admin-service 携带原始管理员身份头透传；三接口均强制 UserContext.requireAdmin()。
 */
@RestController
@RequestMapping("/api/v1/interaction/admin")
@RequiredArgsConstructor
public class InteractionAdminController {

    private final InteractionService interactionService;

    /** 举报分页 [ADMIN]：?page&size&status(PENDING/RESOLVED/DISMISSED)&targetType(ARTICLE/COMMENT)。 */
    @GetMapping("/reports")
    public Result<PageResult<ReportDTO>> list(@RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "10") int size,
                                              @RequestParam(required = false) String status,
                                              @RequestParam(required = false) String targetType) {
        return Result.ok(interactionService.adminReports(page, size, status, targetType));
    }

    /** 举报单查 [ADMIN]。 */
    @GetMapping("/reports/{id}")
    public Result<ReportDTO> detail(@PathVariable Long id) {
        return Result.ok(interactionService.adminReport(id));
    }

    /** 原子抢占举报（PENDING 或超时 PROCESSING → PROCESSING）[ADMIN]。 */
    @PostMapping("/reports/{id}/claim")
    public Result<ReportDTO> claim(@PathVariable Long id,
                                   @RequestParam(required = false) String claimToken) {
        return Result.ok(interactionService.claimReport(id, claimToken));
    }

    /** 释放抢占（PROCESSING → PENDING）[ADMIN]：携带 claimToken 时校验归属，未带用于管理员手工恢复超时滞留单。 */
    @PostMapping("/reports/{id}/release")
    public Result<Void> release(@PathVariable Long id,
                                @RequestParam(required = false) String claimToken) {
        interactionService.releaseReport(id, claimToken);
        return Result.ok();
    }

    /** 处置举报 [ADMIN]：{status(RESOLVED|DISMISSED), handleAction, handleNote} + 发 report.handled。 */
    @PutMapping("/reports/{id}/handle")
    public Result<ReportDTO> handle(@PathVariable Long id, @RequestBody ReportHandleRequest request) {
        return Result.ok(interactionService.handleReport(id, request));
    }
}
