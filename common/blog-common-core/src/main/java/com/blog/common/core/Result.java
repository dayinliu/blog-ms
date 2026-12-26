package com.blog.common.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 统一响应体：code==0 表示成功（契约 v1.0）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class Result<T> {

    public static final int OK = 0;

    private int code;
    private String message;
    private T data;

    public static <T> Result<T> ok() {
        return new Result<>(OK, "success", null);
    }

    public static <T> Result<T> ok(T data) {
        return new Result<>(OK, "success", data);
    }

    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null);
    }
}
