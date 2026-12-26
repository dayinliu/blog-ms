package com.blog.media.config;

import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * media-service 参数与上传异常处理：将 multipart 缺参、超限与类型错误统一映射为 40001，
 * 避免落入 common-core 通用兜底变成 50001。
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class MediaExceptionHandler {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Result<Void> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        return Result.fail(ErrorCode.BAD_REQUEST, "文件大小不能超过 5MB");
    }

    @ExceptionHandler({
            MissingServletRequestPartException.class,
            MultipartException.class,
            MethodArgumentTypeMismatchException.class
    })
    public Result<Void> handleMultipartBadRequest(Exception ex) {
        return Result.fail(ErrorCode.BAD_REQUEST, "上传请求参数无效：" + ex.getMessage());
    }
}
