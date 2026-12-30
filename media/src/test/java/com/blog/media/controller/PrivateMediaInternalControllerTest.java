package com.blog.media.controller;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.GlobalExceptionHandler;
import com.blog.contract.dto.DmPrivateObjectDTO;
import com.blog.contract.feign.MediaPrivateClient;
import com.blog.media.service.PrivateObjectStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * PrivateMediaInternalController WebMvc 契约测试（显式挂载 GlobalExceptionHandler）：
 * 验证内部共享令牌缺失/不匹配返回真实 HTTP 403，下载错误返回真实 HTTP 400/403/404/503，绝不返回 HTTP 200 JSON。
 */
class PrivateMediaInternalControllerTest {

    private static final String TOKEN = "test-internal-service-token-xyz";
    private static final String KEY = "dm/2026/12/0123456789abcdef0123456789abcdef.png";

    private PrivateObjectStorageService storageService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        storageService = mock(PrivateObjectStorageService.class);
        PrivateMediaInternalController controller = new PrivateMediaInternalController(storageService, TOKEN);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void allEndpointsRejectMissingOrWrongInternalTokenWithHttp403() throws Exception {
        mockMvc.perform(post("/internal/media/private/objects")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .param("name", "a.png")
                        .param("contentType", "image/png")
                        .content(new byte[]{1, 2, 3}))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.FORBIDDEN));

        mockMvc.perform(get("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, "wrong-token")
                        .param("objectKey", KEY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.FORBIDDEN));

        mockMvc.perform(delete("/internal/media/private/objects")
                        .param("objectKey", KEY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.FORBIDDEN));

        verifyNoInteractions(storageService);
    }

    @Test
    void downloadMapsBizAndUnexpectedExceptionsToRealHttpStatusesNever200() throws Exception {
        doThrow(BizException.badRequest("非法对象键")).when(storageService).load(KEY);
        mockMvc.perform(get("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .param("objectKey", KEY))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST));

        doThrow(BizException.forbidden("禁止访问")).when(storageService).load(KEY);
        mockMvc.perform(get("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .param("objectKey", KEY))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(ErrorCode.FORBIDDEN));

        doThrow(BizException.notFound("私有对象不存在")).when(storageService).load(KEY);
        mockMvc.perform(get("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .param("objectKey", KEY))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(ErrorCode.NOT_FOUND));

        doThrow(new BizException(ErrorCode.SERVER_ERROR, "私有存储暂不可用")).when(storageService).load(KEY);
        mockMvc.perform(get("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .param("objectKey", KEY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(ErrorCode.SERVER_ERROR));

        doThrow(new RuntimeException("minio connection reset")).when(storageService).load(KEY);
        mockMvc.perform(get("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .param("objectKey", KEY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(ErrorCode.SERVER_ERROR));
    }

    @Test
    void validAuthorizedRequestsSucceedWithExpectedHeaders() throws Exception {
        byte[] img = new byte[]{9, 8, 7, 6};
        when(storageService.load(KEY)).thenReturn(img);
        mockMvc.perform(get("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .param("objectKey", KEY))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(img));

        when(storageService.store(any(), eq("a.png"), eq("image/png")))
                .thenReturn(new DmPrivateObjectDTO(KEY, "image/png", 4L));
        mockMvc.perform(post("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .param("name", "a.png")
                        .param("contentType", "image/png")
                        .content(img))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.objectKey").value(KEY));

        doThrow(new BizException(ErrorCode.SERVER_ERROR, "删除失败")).when(storageService).delete(KEY);
        mockMvc.perform(delete("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .param("objectKey", KEY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(ErrorCode.SERVER_ERROR));
    }

    @Test
    void configuredTokenWithSurroundingWhitespaceIsTrimmed() throws Exception {
        PrivateMediaInternalController padded = new PrivateMediaInternalController(storageService, "  " + TOKEN + "\n");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(padded)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        when(storageService.load(KEY)).thenReturn(new byte[]{1, 2});
        mvc.perform(get("/internal/media/private/objects")
                        .header(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER, TOKEN)
                        .param("objectKey", KEY))
                .andExpect(status().isOk())
                .andExpect(content().bytes(new byte[]{1, 2}));
    }
}
