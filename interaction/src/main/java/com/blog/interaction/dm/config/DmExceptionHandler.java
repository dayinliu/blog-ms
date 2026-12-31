package com.blog.interaction.dm.config;

import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * interaction-service 私信上传参数与 multipart 异常处理（P1-11）：
 * 将超限（MaxUploadSizeExceededException）、multipart 解析失败与缺 part
 * 统一映射为业务码 40001，避免落入 common-core 兜底变成 50001。
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DmExceptionHandler {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Result<Void> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        return Result.fail(ErrorCode.BAD_REQUEST, "文件大小超出上传限制");
    }

    @ExceptionHandler({
            MultipartException.class,
            MissingServletRequestPartException.class,
            MissingServletRequestParameterException.class
    })
    public Result<Void> handleMultipartBadRequest(Exception ex) {
        return Result.fail(ErrorCode.BAD_REQUEST, "上传请求无效，请检查文件和请求参数");
    }
}
