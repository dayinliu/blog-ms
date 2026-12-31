package com.blog.interaction.dm.config;

import com.blog.common.core.ErrorCode;
import com.blog.interaction.dm.controller.DmController;
import com.blog.interaction.dm.dto.DmImageUploadDTO;
import com.blog.interaction.dm.service.DmService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P1-11 零 Docker 单测：
 * 1) 绑定真实 interaction/application.yml，验证 multipart 上限配置存在且 max-file-size >= 5MB；
 * 2) MockMvc 切片验证 MaxUploadSizeExceededException / MultipartException / 缺 file part 统一映射 40001，
 *    不再落入 common-core 兜底变成 50001。
 */
class DmExceptionHandlerTest {

    private static final String UPLOAD_URI = "/api/v1/interaction/dm/image-uploads";

    private DmService dmService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        dmService = mock(DmService.class);
        DmController controller = new DmController(dmService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new DmExceptionHandler())
                .build();
    }

    // ---------------- 配置绑定（加载真实 application.yml，不连任何中间件） ----------------

    @Test
    void applicationYmlBindsMultipartLimits_atLeast5MbFileAnd10MbRequest() throws Exception {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("interaction-app-yml", new ClassPathResource("application.yml"));
        assertThat(sources).isNotEmpty();

        MutablePropertySources propertySources = new MutablePropertySources();
        for (PropertySource<?> source : sources) {
            propertySources.addFirst(source);
        }
        org.springframework.boot.context.properties.bind.Binder binder =
                new org.springframework.boot.context.properties.bind.Binder(
                        ConfigurationPropertySources.from(propertySources));

        DataSize maxFileSize = binder.bind("spring.servlet.multipart.max-file-size", DataSize.class).get();
        DataSize maxRequestSize = binder.bind("spring.servlet.multipart.max-request-size", DataSize.class).get();

        // 1~5MB 私信图片必须被放行（需求下限 5MB），且整请求上限不小于单文件上限
        assertThat(maxFileSize.toBytes()).isGreaterThanOrEqualTo(DataSize.ofMegabytes(5).toBytes());
        assertThat(maxRequestSize.toBytes()).isGreaterThanOrEqualTo(maxFileSize.toBytes());
        assertThat(maxRequestSize.toBytes()).isGreaterThanOrEqualTo(DataSize.ofMegabytes(10).toBytes());
    }

    // ---------------- MockMvc 异常映射 ----------------

    @Test
    void upload_successPassesThrough() throws Exception {
        when(dmService.uploadImage(any(), eq(102L)))
                .thenReturn(new DmImageUploadDTO(3001L, OffsetDateTime.now().plusMinutes(30)));

        mockMvc.perform(multipart(UPLOAD_URI)
                        .file(new MockMultipartFile("file", "a.png", "image/png", new byte[]{1, 2, 3}))
                        .param("peerId", "102"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.mediaId").value("3001"));
    }

    @Test
    void upload_maxUploadSizeExceeded_mapsTo40001() throws Exception {
        // 模拟容器 multipart 超限（真实容器在 6MB 处抛出，MockMvc 不复制容器解析行为）
        doThrow(new MaxUploadSizeExceededException(DataSize.ofMegabytes(6).toBytes()))
                .when(dmService).uploadImage(any(), eq(102L));

        mockMvc.perform(multipart(UPLOAD_URI)
                        .file(new MockMultipartFile("file", "big.png", "image/png", new byte[1024]))
                        .param("peerId", "102"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST));

        verify(dmService).uploadImage(any(), eq(102L));
    }

    @Test
    void upload_multipartParseFailure_mapsTo40001() throws Exception {
        doThrow(new MultipartException("malformed multipart stream"))
                .when(dmService).uploadImage(any(), eq(102L));

        mockMvc.perform(multipart(UPLOAD_URI)
                        .file(new MockMultipartFile("file", "a.png", "image/png", new byte[]{1}))
                        .param("peerId", "102"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST))
                .andExpect(jsonPath("$.message").value("上传请求无效，请检查文件和请求参数"));
    }

    @Test
    void upload_missingFilePart_mapsTo40001_withoutTouchingService() throws Exception {
        // 缺 file part：MissingServletRequestPartException 由参数解析抛出，统一映射 40001
        mockMvc.perform(multipart(UPLOAD_URI)
                        .param("peerId", "102"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST));

        verify(dmService, never()).uploadImage(any(), eq(102L));
    }

    @Test
    void upload_missingPeerIdPart_mapsTo40001_withoutTouchingService() throws Exception {
        mockMvc.perform(multipart(UPLOAD_URI)
                        .file(new MockMultipartFile("file", "a.png", "image/png", new byte[]{1})))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST));

        verify(dmService, never()).uploadImage(any(), eq(102L));
    }
}
