package com.blog.notification.controller;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.notification.dto.NotificationDTO;
import com.blog.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 站内信接口（契约 v2.0 §3.5，前缀 /api/v1/notification）。全部 [AUTH]，service 层读网关身份头校验。 */
@RestController
@RequestMapping("/api/v1/notification")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    /**
     * 当前用户通知列表 [AUTH]：?page&size&category(ALL|COMMENT|INTERACTION|FOLLOW|SYSTEM)，
     * category 缺省/ALL 为全量，时间倒序 → PageResult&lt;NotificationDTO&gt;；非法 category 返回 40001。
     */
    @GetMapping("/list")
    public Result<PageResult<NotificationDTO>> list(@RequestParam(defaultValue = "1") int page,
                                                    @RequestParam(defaultValue = "10") int size,
                                                    @RequestParam(required = false) String category) {
        return Result.ok(notificationService.list(page, size, category));
    }

    /** 未读数 [AUTH]：→ {count}。 */
    @GetMapping("/unread-count")
    public Result<Map<String, Long>> unreadCount() {
        return Result.ok(Map.of("count", notificationService.unreadCount()));
    }

    /** 单条已读 [AUTH]：不存在 40401，非本人 40301。 */
    @PutMapping("/{id}/read")
    public Result<Void> markRead(@PathVariable Long id) {
        notificationService.markRead(id);
        return Result.ok();
    }

    /** 全部已读 [AUTH]。 */
    @PutMapping("/read-all")
    public Result<Void> markAllRead() {
        notificationService.markAllRead();
        return Result.ok();
    }
}
