package com.blog.interaction.dm.service;

import org.springframework.http.HttpStatus;

/**
 * 私信图片流专用异常（DM v1.0 §6.6）：携带精确 HTTP 状态码与业务码，
 * 由 {@code DmController#getMessageImage} 直接捕获并显式返回 {@code ResponseEntity}，
 * 绕开默认返回 HTTP 200 的通用异常处理器。
 */
public class DmMessageImageException extends RuntimeException {

    private final HttpStatus httpStatus;
    private final int code;

    public DmMessageImageException(HttpStatus httpStatus, int code, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public int getCode() {
        return code;
    }
}
