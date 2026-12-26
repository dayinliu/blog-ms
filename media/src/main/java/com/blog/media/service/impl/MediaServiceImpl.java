package com.blog.media.service.impl;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.MediaDTO;
import com.blog.media.config.MinioProperties;
import com.blog.media.entity.Media;
import com.blog.media.mapper.MediaMapper;
import com.blog.media.service.MediaService;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 媒体服务实现（契约 v2.0 §3.6）。
 *
 * <p>权限模型：上传与「我的媒体」开放给全部登录用户（UserContext.require()）；
 * 全站列表仅管理员（requireAdmin）；删除校验 uploaderId 本人或管理员
 * （requireOwnerOrAdmin，非本人普通用户 40301）。</p>
 *
 * <p>上传校验：后缀白名单 jpg/jpeg/png/webp/gif + Content-Type 白名单 image/*（仅上述四类）+
 * 大小 ≤5MB，违规 40001；objectKey = yyyy/MM/{uuid}.{ext} 保证唯一。
 * 删除先删 MinIO 对象再删库记录：MinIO 失败则整体失败（50001，库记录保留可重试）；
 * MinIO 中对象不存在时 removeObject 幂等成功。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaServiceImpl implements MediaService {

    static final long MAX_SIZE_BYTES = 5L * 1024 * 1024;
    static final Set<String> ALLOWED_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp", "gif");
    static final Set<String> ALLOWED_CONTENT_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
    private static final Map<String, String> EXT_TO_MIME = Map.of(
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "png", "image/png",
            "webp", "image/webp",
            "gif", "image/gif"
    );

    private static final DateTimeFormatter KEY_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy/MM");

    private final MediaMapper mediaMapper;
    private final MinioClient minioClient;
    private final MinioProperties properties;

    @Override
    public MediaDTO upload(MultipartFile file) {
        // 契约 v2.0 §3.6：注册用户即可上传，不再限定管理员
        UserContext.UserPrincipal uploader = UserContext.require();
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest("上传文件不能为空");
        }
        String originalName = file.getOriginalFilename();
        String ext = extension(originalName);
        if (ext == null || !ALLOWED_EXTENSIONS.contains(ext)) {
            throw BizException.badRequest("仅支持 jpg/jpeg/png/webp/gif 格式图片");
        }
        if (file.getSize() > MAX_SIZE_BYTES) {
            throw BizException.badRequest("文件大小不能超过 5MB");
        }
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_CONTENT_TYPES.contains(contentType.toLowerCase())) {
            throw BizException.badRequest("Content-Type 仅允许 image/jpeg、image/png、image/webp、image/gif");
        }
        String normalizedMime = contentType.toLowerCase();
        if (!normalizedMime.equals(EXT_TO_MIME.get(ext))) {
            throw BizException.badRequest("文件扩展名与 Content-Type 不匹配");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw BizException.badRequest("读取上传文件失败");
        }
        if (!matchesImageMagic(bytes, normalizedMime) || !isValidDecodedImage(bytes, normalizedMime)) {
            throw BizException.badRequest("文件内容不是合法的 " + ext.toUpperCase() + " 图片");
        }
        String objectKey = buildObjectKey(ext);
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(properties.getBucket())
                    .object(objectKey)
                    .stream(in, bytes.length, -1)
                    .contentType(normalizedMime)
                    .build());
        } catch (Exception e) {
            log.error("MinIO 上传失败 objectKey={} originalName={}", objectKey, originalName, e);
            throw new BizException(ErrorCode.SERVER_ERROR, "文件上传失败，请稍后重试");
        }
        Media media = new Media();
        media.setObjectKey(objectKey);
        media.setUrl(publicBaseUrl() + "/" + objectKey);
        media.setOriginalName(originalName);
        media.setContentType(contentType);
        media.setSize(file.getSize());
        media.setUploaderId(uploader.id());
        try {
            mediaMapper.insert(media);
        } catch (RuntimeException dbEx) {
            // 落库失败时尽力补偿清理已上传对象，减少孤儿对象残留
            try {
                minioClient.removeObject(RemoveObjectArgs.builder()
                        .bucket(properties.getBucket())
                        .object(objectKey)
                        .build());
            } catch (Exception cleanupEx) {
                log.warn("落库失败后清理 MinIO 对象失败 objectKey={}", objectKey, cleanupEx);
            }
            throw dbEx;
        }
        Media saved = media.getId() == null ? null : mediaMapper.selectById(media.getId());
        return toDTO(saved != null ? saved : media);
    }

    @Override
    public PageResult<MediaDTO> my(int page, int size) {
        UserContext.UserPrincipal me = UserContext.require();
        int p = Math.max(page, 1);
        int s = size < 1 ? 10 : Math.min(size, 100);
        long total = mediaMapper.countByUploader(me.id());
        List<Media> rows = mediaMapper.selectPageDescByUploader(me.id(), (long) (p - 1) * s, s);
        return PageResult.of(total, rows.stream().map(MediaServiceImpl::toDTO).toList());
    }

    @Override
    public PageResult<MediaDTO> list(int page, int size) {
        UserContext.requireAdmin();
        int p = Math.max(page, 1);
        int s = size < 1 ? 10 : Math.min(size, 100);
        long total = mediaMapper.countAll();
        List<Media> rows = mediaMapper.selectPageDesc((long) (p - 1) * s, s);
        return PageResult.of(total, rows.stream().map(MediaServiceImpl::toDTO).toList());
    }

    @Override
    public void delete(long id) {
        // 先取记录再校验归属：非本人普通用户 40301，管理员可删任意媒体（契约 v2.0 §3.6）
        Media media = mediaMapper.selectById(id);
        if (media == null) {
            throw BizException.notFound("媒体文件不存在");
        }
        UserContext.requireOwnerOrAdmin(media.getUploaderId(), "只能删除自己上传的媒体文件");
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(properties.getBucket())
                    .object(media.getObjectKey())
                    .build());
        } catch (Exception e) {
            log.error("MinIO 对象删除失败 id={} objectKey={}", id, media.getObjectKey(), e);
            throw new BizException(ErrorCode.SERVER_ERROR, "文件删除失败，请稍后重试");
        }
        mediaMapper.deleteById(id);
        log.info("媒体已删除 id={} objectKey={}", id, media.getObjectKey());
    }

    // ---------- 内部方法 ----------

    /** SEC-06：校验图片真实魔数签名，防止伪装后缀/MIME 上传非图片内容。 */
    static boolean matchesImageMagic(byte[] b, String mime) {
        if (b == null || b.length < 4) {
            return false;
        }
        return switch (mime) {
            case "image/jpeg" -> (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
            case "image/png" -> b.length >= 8
                    && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                    && (b[4] & 0xFF) == 0x0D && (b[5] & 0xFF) == 0x0A
                    && (b[6] & 0xFF) == 0x1A && (b[7] & 0xFF) == 0x0A;
            case "image/gif" -> b.length >= 6
                    && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8'
                    && (b[4] == '7' || b[4] == '9') && b[5] == 'a';
            case "image/webp" -> b.length >= 16
                    && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                    && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P'
                    && b[12] == 'V' && b[13] == 'P' && b[14] == '8';
            default -> false;
        };
    }

    /** SEC-06 加强：对 JPEG/PNG/GIF 执行真实 ImageIO 解码并限制最大像素尺寸，阻断仅伪造文件头的损坏/多态载荷。 */
    static boolean isValidDecodedImage(byte[] b, String mime) {
        if ("image/webp".equals(mime)) {
            // JDK 标准 ImageIO 默认不内置 WebP 插件，魔数+VP8 块头已校验且长度合规
            return b != null && b.length >= 16;
        }
        try (InputStream in = new ByteArrayInputStream(b)) {
            BufferedImage img = ImageIO.read(in);
            return img != null
                    && img.getWidth() > 0 && img.getHeight() > 0
                    && img.getWidth() <= 16384 && img.getHeight() <= 16384;
        } catch (Exception e) {
            return false;
        }
    }

    /** 文件名小写后缀（无后缀返回 null）。 */
    private String extension(String filename) {
        if (filename == null) {
            return null;
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase();
    }

    /** 唯一对象键：yyyy/MM/{uuid无连缀}.{ext}。 */
    private String buildObjectKey(String ext) {
        return LocalDate.now().format(KEY_DATE_FORMAT)
                + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
    }

    /** 公开访问 URL 前缀：MINIO_PUBLIC_URL 优先，去掉尾部 /；留空回退 endpoint + "/" + bucket。 */
    private String publicBaseUrl() {
        String publicUrl = properties.getPublicUrl();
        if (publicUrl != null && !publicUrl.isBlank()) {
            return publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
        }
        String endpoint = properties.getEndpoint();
        String base = endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
        return base + "/" + properties.getBucket();
    }

    private static MediaDTO toDTO(Media media) {
        MediaDTO dto = new MediaDTO();
        dto.setId(media.getId());
        dto.setUrl(media.getUrl());
        dto.setObjectKey(media.getObjectKey());
        dto.setOriginalName(media.getOriginalName());
        dto.setContentType(media.getContentType());
        dto.setSize(media.getSize());
        dto.setUploaderId(media.getUploaderId());
        dto.setCreatedAt(media.getCreatedAt());
        return dto;
    }
}
