package com.blog.media.controller;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import com.blog.contract.dto.DmPrivateObjectDTO;
import com.blog.contract.feign.MediaPrivateClient;
import com.blog.media.service.PrivateObjectStorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * 私信私有对象内部接口（DM v1.0 §6.3，前缀 /internal/media/private/objects）。
 * 仅供经过认证的内部 interaction-service 调用；无状态 POST/GET/DELETE，不写 media_db.media，
 * 不参与公开素材库查询、上传与删除。全部端点强制常量时间校验 X-Internal-Service-Token，
 * 并显式返回真实 HTTP 错误码，绝不落入 GlobalExceptionHandler 返回 HTTP 200 JSON。
 */
@Slf4j
@RestController
@RequestMapping("/internal/media/private/objects")
public class PrivateMediaInternalController {

    private static final String NO_STORE = "private, no-store";

    private final PrivateObjectStorageService storageService;
    private final byte[] internalServiceTokenBytes;

    public PrivateMediaInternalController(
            PrivateObjectStorageService storageService,
            @Value("${blog.internal.service-token:}") String internalServiceToken) {
        this.storageService = storageService;
        String trimmed = internalServiceToken == null ? "" : internalServiceToken.trim();
        this.internalServiceTokenBytes = trimmed.isEmpty()
                ? new byte[0]
                : trimmed.getBytes(StandardCharsets.UTF_8);
    }

    /** 上传私有图片：application/octet-stream 二进制体 + name/contentType 元数据。 */
    @PostMapping(consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<Result<DmPrivateObjectDTO>> upload(
            @RequestHeader(value = MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, required = false) String token,
            @RequestBody byte[] bytes,
            @RequestParam("name") String name,
            @RequestParam("contentType") String contentType) {
        if (!isAuthorized(token)) {
            return forbiddenJson();
        }
        try {
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                    .body(Result.ok(storageService.store(bytes, name, contentType)));
        } catch (BizException e) {
            return errorJson(mapHttpStatus(e.getCode()), e.getCode(), e.getMessage());
        } catch (Exception e) {
            log.error("私有对象上传未预期异常: {}", e.getMessage());
            return errorJson(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "私有存储暂不可用");
        }
    }

    /** 读取私有对象字节流：成功返回真实图片字节，失败返回真实 HTTP 400/403/404/503 JSON。 */
    @GetMapping
    public ResponseEntity<?> download(
            @RequestHeader(value = MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, required = false) String token,
            @RequestParam("objectKey") String objectKey) {
        if (!isAuthorized(token)) {
            return forbiddenJson();
        }
        try {
            byte[] body = storageService.load(objectKey);
            MediaType mediaType = contentTypeOf(objectKey);
            return ResponseEntity.ok()
                    .contentType(mediaType)
                    .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                    .header("X-Content-Type-Options", "nosniff")
                    .body(body);
        } catch (BizException e) {
            return errorJson(mapHttpStatus(e.getCode()), e.getCode(), e.getMessage());
        } catch (Exception e) {
            log.error("私有对象读取未预期异常: {}", e.getMessage());
            return errorJson(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "私有存储暂不可用");
        }
    }

    /** 幂等删除私有对象（对象不存在视为成功）。 */
    @DeleteMapping
    public ResponseEntity<Result<Void>> delete(
            @RequestHeader(value = MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, required = false) String token,
            @RequestParam("objectKey") String objectKey) {
        if (!isAuthorized(token)) {
            return forbiddenJson();
        }
        try {
            storageService.delete(objectKey);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                    .body(Result.ok());
        } catch (BizException e) {
            return errorJson(mapHttpStatus(e.getCode()), e.getCode(), e.getMessage());
        } catch (Exception e) {
            log.error("私有对象删除未预期异常: {}", e.getMessage());
            return errorJson(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "私有存储暂不可用");
        }
    }

    private boolean isAuthorized(String token) {
        if (internalServiceTokenBytes.length == 0 || token == null || token.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(internalServiceTokenBytes, token.getBytes(StandardCharsets.UTF_8));
    }

    private static HttpStatus mapHttpStatus(int code) {
        return switch (code) {
            case ErrorCode.BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case ErrorCode.FORBIDDEN -> HttpStatus.FORBIDDEN;
            case ErrorCode.NOT_FOUND -> HttpStatus.NOT_FOUND;
            default -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }

    private static <T> ResponseEntity<Result<T>> forbiddenJson() {
        return errorJson(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, "内部服务鉴权失败");
    }

    private static <T> ResponseEntity<Result<T>> errorJson(HttpStatus status, int code, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .header("X-Content-Type-Options", "nosniff")
                .body(Result.fail(code, message));
    }

    /** 对象键扩展名 → 已验证 Content-Type（对象写入时已做白名单校验）。 */
    private static MediaType contentTypeOf(String objectKey) {
        String ext = objectKey.substring(objectKey.lastIndexOf('.') + 1).toLowerCase();
        String mime = Map.of(
                "jpg", "image/jpeg",
                "jpeg", "image/jpeg",
                "png", "image/png",
                "webp", "image/webp",
                "gif", "image/gif").getOrDefault(ext, "application/octet-stream");
        return MediaType.parseMediaType(mime);
    }
}
