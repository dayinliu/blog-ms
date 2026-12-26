package com.blog.common.core;

/** 业务错误码（契约 v1.0，禁止自造新码；不够用报 Lead）。 */
public final class ErrorCode {

    public static final int BAD_REQUEST = 40001;
    public static final int UNAUTHORIZED = 40101;
    public static final int FORBIDDEN = 40301;
    public static final int NOT_FOUND = 40401;
    public static final int CONFLICT = 40901;
    public static final int SERVER_ERROR = 50001;

    private ErrorCode() {
    }
}
