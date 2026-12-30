package com.blog.media.service.impl;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.contract.dto.DmPrivateObjectDTO;
import com.blog.media.config.MediaBucketInitializer;
import com.blog.media.config.MinioProperties;
import com.blog.media.service.PrivateObjectStorageService;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 私信私有对象存储实现（DM v1.0 §6.3/§6.4）。
 *
 * <p>极薄无状态：仅对象写入/读取/删除 + 完整校验链，不维护任何会话、绑定状态或业务表。
 * 复用 {@link MediaServiceImpl} 的后缀/MIME/魔数/ImageIO 解码校验，WebP 走
 * {@link WebpSupport} 容器结构解析（总像素预算 4000 万）。私有桶匿名策略检出或
 * 初始化失败时拒绝服务（fail-closed）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PrivateObjectStorageServiceImpl implements PrivateObjectStorageService {

    static final long MAX_SIZE_BYTES = 5L * 1024 * 1024;
    static final Set<String> ALLOWED_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp", "gif");
    static final Set<String> ALLOWED_CONTENT_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
    static final Map<String, String> EXT_TO_MIME = Map.of(
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "png", "image/png",
            "webp", "image/webp",
            "gif", "image/gif");

    /** 服务端生成的私有对象键：dm/yyyy/MM/{uuid32}.{ext}。 */
    static final Pattern OBJECT_KEY_PATTERN =
            Pattern.compile("^dm/\\d{4}/\\d{2}/[0-9a-f]{32}\\.(jpg|jpeg|png|webp|gif)$");

    private static final DateTimeFormatter KEY_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy/MM");

    private final MinioClient minioClient;
    private final MinioProperties properties;
    private final MediaBucketInitializer bucketInitializer;

    @Override
    public DmPrivateObjectDTO store(byte[] bytes, String name, String contentType) {
        if (!bucketInitializer.isPrivateBucketReady()) {
            throw new BizException(ErrorCode.SERVER_ERROR, "私信图片存储未就绪，请稍后重试");
        }
        if (bytes == null || bytes.length == 0) {
            throw BizException.badRequest("上传文件不能为空");
        }
        if (bytes.length > MAX_SIZE_BYTES) {
            throw BizException.badRequest("文件大小不能超过 5MB");
        }
        String ext = extension(name);
        if (ext == null || !ALLOWED_EXTENSIONS.contains(ext)) {
            throw BizException.badRequest("仅支持 jpg/jpeg/png/webp/gif 格式图片");
        }
        String normalizedMime = contentType == null ? "" : contentType.toLowerCase();
        if (!ALLOWED_CONTENT_TYPES.contains(normalizedMime)) {
            throw BizException.badRequest("Content-Type 仅允许 image/jpeg、image/png、image/webp、image/gif");
        }
        if (!normalizedMime.equals(EXT_TO_MIME.get(ext))) {
            throw BizException.badRequest("文件扩展名与 Content-Type 不匹配");
        }
        if (!MediaServiceImpl.matchesImageMagic(bytes, normalizedMime) || !isValidDecoded(bytes, normalizedMime)) {
            throw BizException.badRequest("文件内容不是合法的 " + ext.toUpperCase() + " 图片");
        }
        String objectKey = buildObjectKey(ext);
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(properties.getPrivateBucket())
                    .object(objectKey)
                    .stream(in, bytes.length, -1)
                    .contentType(normalizedMime)
                    .build());
        } catch (Exception e) {
            log.error("MinIO 私有对象上传失败 objectKey={}", objectKey, e);
            throw new BizException(ErrorCode.SERVER_ERROR, "文件上传失败，请稍后重试");
        }
        return new DmPrivateObjectDTO(objectKey, normalizedMime, (long) bytes.length);
    }

    @Override
    public byte[] load(String objectKey) {
        if (!bucketInitializer.isPrivateBucketReady()) {
            throw new BizException(ErrorCode.SERVER_ERROR, "私信图片存储未就绪，请稍后重试");
        }
        requireValidObjectKey(objectKey);
        try (InputStream in = minioClient.getObject(GetObjectArgs.builder()
                .bucket(properties.getPrivateBucket())
                .object(objectKey)
                .build())) {
            return in.readAllBytes();
        } catch (ErrorResponseException e) {
            String code = e.errorResponse() == null ? "" : e.errorResponse().code();
            if ("NoSuchKey".equals(code) || "NoSuchObject".equals(code)) {
                throw BizException.notFound("私有对象不存在");
            }
            log.error("MinIO 私有对象读取异常 objectKey={} code={}", objectKey, code, e);
            throw new BizException(ErrorCode.SERVER_ERROR, "私有存储暂不可用");
        } catch (Exception e) {
            log.error("MinIO 私有对象读取失败 objectKey={}: {}", objectKey, e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "私有存储暂不可用");
        }
    }

    @Override
    public void delete(String objectKey) {
        requireValidObjectKey(objectKey);
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(properties.getPrivateBucket())
                    .object(objectKey)
                    .build());
        } catch (ErrorResponseException e) {
            String code = e.errorResponse() == null ? "" : e.errorResponse().code();
            if ("NoSuchKey".equals(code) || "NoSuchObject".equals(code)) {
                return;
            }
            log.error("MinIO 私有对象删除异常 objectKey={} code={}", objectKey, code, e);
            throw new BizException(ErrorCode.SERVER_ERROR, "对象删除失败，请稍后重试");
        } catch (Exception e) {
            log.error("MinIO 私有对象删除失败 objectKey={}", objectKey, e);
            throw new BizException(ErrorCode.SERVER_ERROR, "对象删除失败，请稍后重试");
        }
    }

    /** 私有路径解码前尺寸与资源预算（DM v1.0 §6.4）：单边 ≤16384、总像素 ≤4000万、GIF 累计像素 ≤1.2亿。 */
    static final long MAX_TOTAL_PIXELS = 40_000_000L;
    static final long MAX_GIF_CUMULATIVE_PIXELS = 120_000_000L;
    static final int MAX_GIF_FRAMES = 300;
    static final int MAX_SIDE_PIXELS = 16384;

    /** 私有路径解码校验：webp 走容器结构解析 + 像素预算，其余解码前检查尺寸与总像素预算后再真实解码。 */
    private static boolean isValidDecoded(byte[] bytes, String mime) {
        if ("image/webp".equals(mime)) {
            return WebpSupport.isValidWebp(bytes);
        }
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (iis == null) {
                return false;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return false;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, false, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > MAX_SIDE_PIXELS || h > MAX_SIDE_PIXELS
                        || (long) w * h > MAX_TOTAL_PIXELS) {
                    return false;
                }
                if ("image/gif".equals(mime)) {
                    int numImages = reader.getNumImages(true);
                    if (numImages < 1 || numImages > MAX_GIF_FRAMES) {
                        return false;
                    }
                    long total = 0L;
                    for (int i = 0; i < numImages; i++) {
                        int fw = reader.getWidth(i);
                        int fh = reader.getHeight(i);
                        if (fw < 1 || fh < 1 || fw > MAX_SIDE_PIXELS || fh > MAX_SIDE_PIXELS) {
                            return false;
                        }
                        total += (long) fw * fh;
                        if (total > MAX_GIF_CUMULATIVE_PIXELS) {
                            return false;
                        }
                    }
                }
                BufferedImage img = reader.read(0);
                return img != null && img.getWidth() > 0 && img.getHeight() > 0;
            } finally {
                reader.dispose();
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static void requireValidObjectKey(String objectKey) {
        if (objectKey == null || !OBJECT_KEY_PATTERN.matcher(objectKey).matches()) {
            throw BizException.badRequest("非法私有对象键");
        }
    }

    private static String extension(String filename) {
        if (filename == null) {
            return null;
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase();
    }

    private static String buildObjectKey(String ext) {
        return "dm/" + LocalDate.now().format(KEY_DATE_FORMAT)
                + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
    }
}
