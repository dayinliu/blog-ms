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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 私信私有对象存储实现（DM v1.0 §6.3/§6.4）。
 *
 * <p>极薄无状态：仅对象写入/读取/删除 + 完整校验链，不维护任何会话、绑定状态或业务表。
 * P1-15：图片安全校验统一复用 {@link ImageSecurityValidator}（魔数/解码前尺寸与像素预算/GIF 帧数
 * 预算/WebP 容器结构真实解码）。私有桶就绪判定改走 {@link MediaBucketInitializer#ensurePrivateBucketReady()}：
 * 启动时 MinIO 暂不可达（可恢复）会在首次调用时按需节流重试；匿名策略违规（配置异常，不可自动恢复）
 * 持续拒绝服务（fail-closed）。</p>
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
        if (!bucketInitializer.ensurePrivateBucketReady()) {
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
        if (!ImageSecurityValidator.isAllowedImage(bytes, normalizedMime)) {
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
        if (!bucketInitializer.ensurePrivateBucketReady()) {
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
