package com.blog.media.service.impl;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Roles;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.MediaDTO;
import com.blog.media.config.MediaBucketInitializer;
import com.blog.media.config.MinioProperties;
import com.blog.media.entity.Media;
import com.blog.media.mapper.MediaMapper;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * media-service 纯 Mockito 单测（不连 MySQL/MinIO/Nacos，契约 v2.0 §3.6）：
 * 上传开放登录用户（匿名 40101）、白名单（后缀/Content-Type）与 5MB 超限校验 40001、
 * 正常上传对象写入与落库（记录 uploaderId）、我的媒体分页（40101）、
 * 全站列表仅 ADMIN（40301）、删除归属校验（本人/ADMIN 通过，他人 40301，缺失 40401）、
 * MinIO 故障 50001 降级、P1-15 伪造 WebP 头/超像素预算载荷在整图解码前拒绝。
 */
@ExtendWith(MockitoExtension.class)
class MediaServiceImplTest {

    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 26, 10, 0, 0);

    @Mock
    private MediaMapper mediaMapper;
    @Mock
    private MinioClient minioClient;
    @Mock
    private MediaBucketInitializer bucketInitializer;

    private MediaServiceImpl service;
    private MinioProperties properties;

    @BeforeEach
    void setUp() {
        properties = new MinioProperties();
        properties.setEndpoint("http://127.0.0.1:9000");
        properties.setBucket("blog-media");
        properties.setPublicUrl("http://cdn.test/blog-media");
        service = new MediaServiceImpl(mediaMapper, minioClient, properties, bucketInitializer);
        lenient().when(bucketInitializer.ensurePublicBucketReady()).thenReturn(true);
        UserContext.set(new UserContext.UserPrincipal(9L, "admin", Roles.ADMIN));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    // ---------- 上传校验 ----------

    @Test
    void upload_rejectsDisallowedExtension_with40001() {
        MultipartFile file = new MockMultipartFile("file", "evil.exe", "application/octet-stream", new byte[]{1});

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    @Test
    void upload_rejectsMissingExtension_with40001() {
        MultipartFile file = new MockMultipartFile("file", "noext", "image/png", new byte[]{1});

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    @Test
    void upload_rejectsDisallowedContentType_with40001() {
        MultipartFile file = new MockMultipartFile("file", "a.png", "text/plain", new byte[]{1});

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    @Test
    void upload_rejectsOversize5MB_with40001() throws Exception {
        MultipartFile file = new MockMultipartFile("file", "big.jpg", "image/jpeg",
                new byte[(int) (MediaServiceImpl.MAX_SIZE_BYTES + 1)]);

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    @Test
    void upload_rejectsEmptyFile_with40001() {
        MultipartFile file = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    /** 契约 v2.0 §3.6：匿名上传 40101。 */
    @Test
    void upload_anonymous_throws40101() {
        UserContext.clear();
        MultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[]{1});

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.UNAUTHORIZED, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    private static final byte[] JPEG_MAGIC = encodeImage("jpg");
    private static final byte[] PNG_MAGIC = encodeImage("png");
    /** 伪造 16 字节 WebP 头（P1-15：必须被拒）。 */
    private static final byte[] WEBP_MAGIC = new byte[]{
            'R', 'I', 'F', 'F', 12, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' '
    };
    /** 真实可解码 1x1 VP8 有损 WebP（44 字节）。 */
    private static final byte[] REAL_WEBP = java.util.Base64.getDecoder()
            .decode("UklGRiQAAABXRUJQVlA4IBgAAAAwAQCdASoBAAEAAwA0JaQAA3AA/vuUAAA=");

    private static byte[] encodeImage(String format) {
        try {
            BufferedImage img = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, format, out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 构造 IHDR 声明 20000×20000（超单边 16384 上限）的截断 PNG：
     * P1-15 要求在整图解码前即按尺寸预算拒绝，防解压炸弹 OOM。
     */
    private static byte[] oversizedPngHeader() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        ByteBuffer len = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN);
        len.putInt(13);
        out.writeBytes(len.array());
        out.writeBytes("IHDR".getBytes(StandardCharsets.US_ASCII));
        ByteBuffer data = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN);
        data.putInt(20000).putInt(20000);
        data.put((byte) 8).put((byte) 6).put((byte) 0).put((byte) 0).put((byte) 0);
        out.writeBytes(data.array());
        CRC32 crc = new CRC32();
        crc.update("IHDR".getBytes(StandardCharsets.US_ASCII));
        crc.update(data.array());
        ByteBuffer crcBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN);
        crcBuf.putInt((int) crc.getValue());
        out.writeBytes(crcBuf.array());
        return out.toByteArray();
    }

    // ---------- 正常上传 ----------

    @Test
    void upload_rejectsSpoofedMagicBytes_with40001() {
        MultipartFile file = new MockMultipartFile("file", "fake.png", "image/png", "not-a-png".getBytes());

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    /** P1-15：伪造 16 字节 WebP 头必须被拒（历史魔数-only 校验会放行）。 */
    @Test
    void upload_rejectsFakeWebpHeaderOnly_with40001() {
        MultipartFile file = new MockMultipartFile("file", "fake.webp", "image/webp", WEBP_MAGIC);

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    /** P1-15：超像素上限（单边 20000 > 16384）图片在整图解码前被拒，防解压炸弹 OOM。 */
    @Test
    void upload_rejectsOverPixelBudgetImage_beforeFullDecode_with40001() {
        MultipartFile file = new MockMultipartFile("file", "bomb.png", "image/png", oversizedPngHeader());

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    /** P1-15：真实可解码 WebP 公开上传正常通过（与私信路径同一条安全校验链）。 */
    @Test
    void upload_acceptsRealDecodableWebp() throws Exception {
        MultipartFile file = new MockMultipartFile("file", "pic.webp", "image/webp", REAL_WEBP);
        when(mediaMapper.insert(any(Media.class))).thenAnswer(inv -> {
            inv.getArgument(0, Media.class).setId(3L);
            return 1;
        });
        when(mediaMapper.selectById(3L)).thenReturn(saved(3L, "2026/12/webp.webp"));

        MediaDTO dto = service.upload(file);

        assertEquals(3L, dto.getId());
        verify(minioClient).putObject(any(PutObjectArgs.class));
    }

    @Test
    void upload_rejectsTruncatedCorruptImageWithValidMagicHeader_with40001() {
        byte[] headerOnlyPng = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 1, 2, 3};
        MultipartFile file = new MockMultipartFile("file", "corrupt.png", "image/png", headerOnlyPng);

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    @Test
    void upload_rejectsExtMimeMismatch_with40001() {
        MultipartFile file = new MockMultipartFile("file", "a.jpg", "image/png", PNG_MAGIC);

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getCode());
        verifyNoInteractions(minioClient, mediaMapper);
    }

    @Test
    void upload_putsObjectToMinio_andSavesMetadata() throws Exception {
        MultipartFile file = new MockMultipartFile("file", "photo.jpg", "image/jpeg", JPEG_MAGIC);
        when(mediaMapper.insert(any(Media.class))).thenAnswer(inv -> {
            Media m = inv.getArgument(0);
            m.setId(1L);
            return 1;
        });
        when(mediaMapper.selectById(1L)).thenReturn(saved(1L, "2026/12/abc.jpg"));

        MediaDTO dto = service.upload(file);

        // MinIO 对象写入：bucket/objectKey/contentType 正确
        ArgumentCaptor<PutObjectArgs> putCaptor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minioClient).putObject(putCaptor.capture());
        assertEquals("blog-media", putCaptor.getValue().bucket());
        // 元数据落库：唯一 objectKey、URL 前缀、上传人
        ArgumentCaptor<Media> insertCaptor = ArgumentCaptor.forClass(Media.class);
        verify(mediaMapper).insert(insertCaptor.capture());
        Media saved = insertCaptor.getValue();
        assertNotNull(saved.getObjectKey());
        assertTrue(saved.getObjectKey().endsWith(".jpg"));
        assertEquals("photo.jpg", saved.getOriginalName());
        assertEquals("image/jpeg", saved.getContentType());
        assertEquals(JPEG_MAGIC.length, saved.getSize());
        assertEquals(9L, saved.getUploaderId());
        assertEquals("http://cdn.test/blog-media/" + saved.getObjectKey(), saved.getUrl());
        // 返回 DTO 来自插入后 re-select 的库内行（fixture 行 objectKey=2026/12/abc.jpg）
        assertEquals(1L, dto.getId());
        assertEquals("2026/12/abc.jpg", dto.getObjectKey());
        assertEquals("http://cdn.test/blog-media/2026/12/abc.jpg", dto.getUrl());
        assertEquals(CREATED_AT, dto.getCreatedAt());
    }

    /** 契约 v2.0 §3.6：普通注册用户（非管理员）可上传，uploaderId 记录为本人。 */
    @Test
    void upload_byNormalUser_succeeds_andRecordsUploader() throws Exception {
        UserContext.set(new UserContext.UserPrincipal(5L, "alice", Roles.USER));
        MultipartFile file = new MockMultipartFile("file", "avatar.png", "image/png", PNG_MAGIC);
        when(mediaMapper.insert(any(Media.class))).thenAnswer(inv -> {
            inv.getArgument(0, Media.class).setId(2L);
            return 1;
        });
        when(mediaMapper.selectById(2L)).thenReturn(savedBy(2L, "2026/12/xyz.png", 5L));

        MediaDTO dto = service.upload(file);

        assertEquals(2L, dto.getId());
        assertEquals(5L, dto.getUploaderId());
        ArgumentCaptor<Media> captor = ArgumentCaptor.forClass(Media.class);
        verify(mediaMapper).insert(captor.capture());
        assertEquals(5L, captor.getValue().getUploaderId());
    }

    @Test
    void upload_publicUrlBlank_fallsBackToEndpointPlusBucket() throws Exception {
        properties.setPublicUrl("");
        // P1-15 后公开上传同样走 WebP 真实解码校验 → 使用真实可解码 1x1 WebP
        MultipartFile file = new MockMultipartFile("file", "a.webp", "image/webp", REAL_WEBP);
        // insert 未回填 id → 不再 re-select，DTO 由瞬时实体组装
        when(mediaMapper.insert(any(Media.class))).thenReturn(1);

        MediaDTO dto = service.upload(file);

        ArgumentCaptor<Media> captor = ArgumentCaptor.forClass(Media.class);
        verify(mediaMapper).insert(captor.capture());
        assertTrue(captor.getValue().getUrl().startsWith("http://127.0.0.1:9000/blog-media/"));
        assertTrue(dto.getUrl().startsWith("http://127.0.0.1:9000/blog-media/"));
    }

    @Test
    void upload_minioFailure_with50001_andNoRecord() throws Exception {
        MultipartFile file = new MockMultipartFile("file", "a.png", "image/png", PNG_MAGIC);
        when(minioClient.putObject(any(PutObjectArgs.class))).thenThrow(new RuntimeException("minio down"));

        BizException ex = assertThrows(BizException.class, () -> service.upload(file));

        assertEquals(ErrorCode.SERVER_ERROR, ex.getCode());
        verify(mediaMapper, never()).insert(any(Media.class));
    }

    @Test
    void upload_dbInsertFailure_compensatesMinioRemove() throws Exception {
        MultipartFile file = new MockMultipartFile("file", "a.png", "image/png", PNG_MAGIC);
        when(mediaMapper.insert(any(Media.class))).thenThrow(new RuntimeException("db error"));

        assertThrows(RuntimeException.class, () -> service.upload(file));

        verify(minioClient).putObject(any(PutObjectArgs.class));
        verify(minioClient).removeObject(any(RemoveObjectArgs.class));
    }

    // ---------- 我的媒体 ----------

    @Test
    void my_returnsCurrentUserUploads() {
        UserContext.set(new UserContext.UserPrincipal(5L, "alice", Roles.USER));
        when(mediaMapper.countByUploader(5L)).thenReturn(1L);
        when(mediaMapper.selectPageDescByUploader(5L, 0L, 10))
                .thenReturn(java.util.List.of(savedBy(7L, "k1.png", 5L)));

        PageResult<MediaDTO> result = service.my(1, 10);

        assertEquals(1L, result.getTotal());
        assertEquals(7L, result.getList().get(0).getId());
        assertEquals(5L, result.getList().get(0).getUploaderId());
    }

    @Test
    void my_anonymous_throws40101() {
        UserContext.clear();

        BizException ex = assertThrows(BizException.class, () -> service.my(1, 10));

        assertEquals(ErrorCode.UNAUTHORIZED, ex.getCode());
        verifyNoInteractions(mediaMapper);
    }

    // ---------- 全站列表 ----------

    @Test
    void list_mapsDtos_andPaginates() {
        when(mediaMapper.countAll()).thenReturn(2L);
        when(mediaMapper.selectPageDesc(10L, 10)).thenReturn(java.util.List.of(saved(1L, "k1.png")));

        PageResult<MediaDTO> result = service.list(2, 10);

        assertEquals(2L, result.getTotal());
        assertEquals(1, result.getList().size());
        MediaDTO dto = result.getList().get(0);
        assertEquals(1L, dto.getId());
        assertEquals("k1.png", dto.getObjectKey());
        assertEquals("http://cdn.test/blog-media/k1.png", dto.getUrl());
    }

    @Test
    void list_requiresAdmin_with40301() {
        UserContext.set(new UserContext.UserPrincipal(5L, "alice", Roles.USER));

        BizException ex = assertThrows(BizException.class, () -> service.list(1, 10));

        assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        verifyNoInteractions(mediaMapper);
    }

    // ---------- 删除 ----------

    @Test
    void delete_missingRecord_with40401() {
        when(mediaMapper.selectById(99L)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> service.delete(99L));

        assertEquals(ErrorCode.NOT_FOUND, ex.getCode());
        verifyNoInteractions(minioClient);
        verify(mediaMapper, never()).deleteById(99L);
    }

    /** 契约 v2.0 §3.6：删除校验归属——非本人普通用户 40301，且不触碰 MinIO。 */
    @Test
    void delete_byOtherNormalUser_with40301() {
        UserContext.set(new UserContext.UserPrincipal(5L, "alice", Roles.USER));
        when(mediaMapper.selectById(1L)).thenReturn(savedBy(1L, "2026/12/abc.png", 9L));

        BizException ex = assertThrows(BizException.class, () -> service.delete(1L));

        assertEquals(ErrorCode.FORBIDDEN, ex.getCode());
        verifyNoInteractions(minioClient);
        verify(mediaMapper, never()).deleteById(anyLong());
    }

    /** 契约 v2.0 §3.6：本人可删除自己上传的媒体（无需管理员）。 */
    @Test
    void delete_byOwner_succeeds() throws Exception {
        UserContext.set(new UserContext.UserPrincipal(5L, "alice", Roles.USER));
        when(mediaMapper.selectById(1L)).thenReturn(savedBy(1L, "2026/12/mine.png", 5L));

        service.delete(1L);

        ArgumentCaptor<RemoveObjectArgs> captor = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(minioClient).removeObject(captor.capture());
        assertEquals("2026/12/mine.png", captor.getValue().object());
        verify(mediaMapper).deleteById(1L);
    }

    /** 管理员可删除任意用户上传的媒体。 */
    @Test
    void delete_byAdmin_succeeds_forAnyUploader() throws Exception {
        when(mediaMapper.selectById(1L)).thenReturn(savedBy(1L, "2026/12/abc.png", 5L));

        service.delete(1L);

        verify(minioClient).removeObject(any(RemoveObjectArgs.class));
        verify(mediaMapper).deleteById(1L);
    }

    @Test
    void delete_anonymous_throws40101() {
        UserContext.clear();
        when(mediaMapper.selectById(1L)).thenReturn(savedBy(1L, "2026/12/abc.png", 5L));

        BizException ex = assertThrows(BizException.class, () -> service.delete(1L));

        assertEquals(ErrorCode.UNAUTHORIZED, ex.getCode());
        verifyNoInteractions(minioClient);
        verify(mediaMapper, never()).deleteById(anyLong());
    }

    @Test
    void delete_removesMinioObject_thenRecord() throws Exception {
        when(mediaMapper.selectById(1L)).thenReturn(saved(1L, "2026/12/abc.png"));

        service.delete(1L);

        ArgumentCaptor<RemoveObjectArgs> captor = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(minioClient).removeObject(captor.capture());
        assertEquals("blog-media", captor.getValue().bucket());
        assertEquals("2026/12/abc.png", captor.getValue().object());
        verify(mediaMapper).deleteById(1L);
    }

    @Test
    void delete_minioFailure_with50001_andRecordKept() throws Exception {
        when(mediaMapper.selectById(1L)).thenReturn(saved(1L, "2026/12/abc.png"));
        doThrow(new RuntimeException("minio down")).when(minioClient).removeObject(any(RemoveObjectArgs.class));

        BizException ex = assertThrows(BizException.class, () -> service.delete(1L));

        assertEquals(ErrorCode.SERVER_ERROR, ex.getCode());
        verify(mediaMapper, never()).deleteById(1L);
    }

    // ---------- 测试数据 ----------

    private Media saved(long id, String objectKey) {
        return savedBy(id, objectKey, 9L);
    }

    private Media savedBy(long id, String objectKey, long uploaderId) {
        Media media = new Media();
        media.setId(id);
        media.setObjectKey(objectKey);
        media.setUrl("http://cdn.test/blog-media/" + objectKey);
        media.setOriginalName("photo.png");
        media.setContentType("image/png");
        media.setSize(3L);
        media.setUploaderId(uploaderId);
        media.setCreatedAt(CREATED_AT);
        return media;
    }
}
