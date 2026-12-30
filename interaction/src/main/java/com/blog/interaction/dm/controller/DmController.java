package com.blog.interaction.dm.controller;

import com.blog.common.core.Result;
import com.blog.interaction.dm.dto.DmBlockItemDTO;
import com.blog.interaction.dm.dto.DmClearConversationResultDTO;
import com.blog.interaction.dm.dto.DmConversationItemDTO;
import com.blog.interaction.dm.dto.DmCursorPage;
import com.blog.interaction.dm.dto.DmImageUploadDTO;
import com.blog.interaction.dm.dto.DmMessageDTO;
import com.blog.interaction.dm.dto.DmPermissionDTO;
import com.blog.interaction.dm.dto.DmReadRequest;
import com.blog.interaction.dm.dto.DmReadResultDTO;
import com.blog.interaction.dm.dto.DmSendMessageRequest;
import com.blog.interaction.dm.dto.DmSettingDTO;
import com.blog.interaction.dm.dto.DmSettingUpdateRequest;
import com.blog.interaction.dm.dto.DmStrangerSummaryDTO;
import com.blog.interaction.dm.dto.DmUnreadCountDTO;
import com.blog.interaction.dm.service.DmMessageImageException;
import com.blog.interaction.dm.service.DmRateLimiter;
import com.blog.interaction.dm.service.DmService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 一对一实时私信 REST 接口（DM v1.0 §4.1，统一前缀 /api/v1/interaction/dm）。
 *
 * <p>说明：签票端点 {@code POST /api/v1/interaction/dm/ws-ticket} 由 Gateway {@code AuthGlobalFilter}
 * 同链短路签发，本控制器不暴露签票端点。</p>
 */
@RestController
@RequestMapping("/api/v1/interaction/dm")
@RequiredArgsConstructor
public class DmController {

    private final DmService dmService;

    /** 频控超限：严格返回 HTTP 429、业务码 40901 与 Retry-After 秒数。 */
    @ExceptionHandler(DmRateLimiter.RateLimitedException.class)
    public ResponseEntity<Result<Void>> handleRateLimited(DmRateLimiter.RateLimitedException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(e.getRetryAfterSeconds()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.fail(e.getCode(), e.getMessage()));
    }

    /** 会话列表（PRIMARY / STRANGER 分组）。 */
    @GetMapping("/conversations")
    public Result<DmCursorPage<DmConversationItemDTO>> conversations(
            @RequestParam(value = "box", defaultValue = "PRIMARY") String box,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(dmService.listConversations(box, cursor, size));
    }

    /** 陌生人折叠摘要。 */
    @GetMapping("/conversations/stranger-summary")
    public Result<DmStrangerSummaryDTO> strangerSummary() {
        return Result.ok(dmService.strangerSummary());
    }

    /** 历史与断线补偿查询（beforeId / afterId 互斥）。 */
    @GetMapping("/conversations/{id}/messages")
    public Result<DmCursorPage<DmMessageDTO>> messages(
            @PathVariable("id") Long id,
            @RequestParam(value = "beforeId", required = false) Long beforeId,
            @RequestParam(value = "afterId", required = false) Long afterId,
            @RequestParam(value = "size", defaultValue = "30") int size) {
        return Result.ok(dmService.listMessages(id, beforeId, afterId, size));
    }

    /** 单侧删除会话（幂等）。 */
    @DeleteMapping("/conversations/{id}")
    public Result<DmClearConversationResultDTO> clearConversation(@PathVariable("id") Long id) {
        return Result.ok(dmService.clearConversation(id));
    }

    /** 权限预览（零副作用）。 */
    @GetMapping("/permissions/{peerId}")
    public Result<DmPermissionDTO> permissions(@PathVariable("peerId") Long peerId) {
        return Result.ok(dmService.previewPermission(peerId));
    }

    /** 发送消息（TEXT / IMAGE）。 */
    @PostMapping("/messages")
    public Result<DmMessageDTO> sendMessage(@Valid @RequestBody DmSendMessageRequest request) {
        return Result.ok(dmService.sendMessage(request));
    }

    /** 撤回消息（≤120s 数据库同源时间）。 */
    @PostMapping("/messages/{id}/recall")
    public Result<DmMessageDTO> recallMessage(@PathVariable("id") Long id) {
        return Result.ok(dmService.recallMessage(id));
    }

    /** 单调推进已读游标。 */
    @PutMapping("/conversations/{id}/read")
    public Result<DmReadResultDTO> markRead(@PathVariable("id") Long id,
                                            @Valid @RequestBody DmReadRequest request) {
        return Result.ok(dmService.markRead(id, request));
    }

    /** 总未读与两组分项。 */
    @GetMapping("/unread-count")
    public Result<DmUnreadCountDTO> unreadCount() {
        return Result.ok(dmService.unreadCount());
    }

    /** 查询隐私设置（默认 ALL）。 */
    @GetMapping("/settings")
    public Result<DmSettingDTO> getSettings() {
        return Result.ok(dmService.getSettings());
    }

    /** 更新隐私设置。 */
    @PutMapping("/settings")
    public Result<DmSettingDTO> updateSettings(@Valid @RequestBody DmSettingUpdateRequest request) {
        return Result.ok(dmService.updateSettings(request));
    }

    /** 本人主动拉黑列表。 */
    @GetMapping("/blocks")
    public Result<DmCursorPage<DmBlockItemDTO>> blocks(
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(dmService.listBlocks(cursor, size));
    }

    /** 幂等拉黑并同事务删除双向关注。 */
    @PutMapping("/blocks/{peerId}")
    public Result<Void> block(@PathVariable("peerId") Long peerId) {
        dmService.block(peerId);
        return Result.ok();
    }

    /** 幂等解除本人对 peerId 的拉黑。 */
    @DeleteMapping("/blocks/{peerId}")
    public Result<Void> unblock(@PathVariable("peerId") Long peerId) {
        dmService.unblock(peerId);
        return Result.ok();
    }

    /** 私信图片上传（先验权限再落私有桶与 dm_media TEMP）。 */
    @PostMapping(value = "/image-uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<DmImageUploadDTO> uploadImage(@RequestParam("file") MultipartFile file,
                                                @RequestParam("peerId") Long peerId) {
        return Result.ok(dmService.uploadImage(file, peerId));
    }

    /**
     * 受控私信图片读取（DM v1.0 §6.6）：显式返回 ResponseEntity，绕开默认 HTTP 200 异常处理器。
     * 成功返回 private, no-store + nosniff；失败按 401/403/404/503 返回 JSON Result。
     */
    @GetMapping("/messages/{id}/image")
    public ResponseEntity<?> getMessageImage(@PathVariable("id") Long id) {
        String noStore = "private, no-store";
        try {
            DmService.ImagePayload payload = dmService.readMessageImage(id);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(payload.contentType()))
                    .header(HttpHeaders.CACHE_CONTROL, noStore)
                    .header("X-Content-Type-Options", "nosniff")
                    .body(payload.bytes());
        } catch (DmMessageImageException e) {
            return ResponseEntity.status(e.getHttpStatus())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.CACHE_CONTROL, noStore)
                    .body(Result.fail(e.getCode(), e.getMessage()));
        }
    }
}
