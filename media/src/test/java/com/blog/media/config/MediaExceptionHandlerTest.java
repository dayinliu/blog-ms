package com.blog.media.config;

import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MediaExceptionHandlerTest {

    private final MediaExceptionHandler handler = new MediaExceptionHandler();

    @Test
    void maxUploadSizeExceeded_mapsTo40001() {
        Result<Void> res = handler.handleMaxUploadSize(new MaxUploadSizeExceededException(6L * 1024 * 1024));
        assertEquals(ErrorCode.BAD_REQUEST, res.getCode());
    }

    @Test
    void missingPart_mapsTo40001() {
        Result<Void> res = handler.handleMultipartBadRequest(new MissingServletRequestPartException("file"));
        assertEquals(ErrorCode.BAD_REQUEST, res.getCode());
    }
}
