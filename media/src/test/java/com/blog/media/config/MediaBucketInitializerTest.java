package com.blog.media.config;

import io.minio.BucketExistsArgs;
import io.minio.GetBucketPolicyArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.SetBucketPolicyArgs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MediaBucketInitializer 纯 Mockito 单测（不连 MinIO）：
 * bucket 已存在跳过、不存在则创建并设置匿名只读策略、MinIO 不可达容错不阻断启动；
 * P1-15：启动不可达后按需节流重试可恢复、匿名策略违规粘性永久拒绝。
 */
@ExtendWith(MockitoExtension.class)
class MediaBucketInitializerTest {

    @Mock
    private MinioClient minioClient;

    private MediaBucketInitializer initializer;
    private MinioProperties properties;

    @BeforeEach
    void setUp() {
        properties = new MinioProperties();
        properties.setBucket("blog-media");
        properties.setPrivateBucket("blog-media-private");
        initializer = new MediaBucketInitializer(minioClient, properties);
    }

    @Test
    void bucketExists_skipsCreation() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        initializer.initBucket();

        verify(minioClient, never()).makeBucket(any(MakeBucketArgs.class));
        verify(minioClient, never()).setBucketPolicy(any(SetBucketPolicyArgs.class));
    }

    @Test
    void bucketMissing_createsBucketWithAnonymousReadPolicy() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);

        initializer.initBucket();

        verify(minioClient).makeBucket(any(MakeBucketArgs.class));
        verify(minioClient).setBucketPolicy(any(SetBucketPolicyArgs.class));
    }

    @Test
    void minioUnavailable_faultTolerant_doesNotBlockStartup() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class)))
                .thenThrow(new RuntimeException("connect refused"));

        assertDoesNotThrow(() -> initializer.initBucket());

        verify(minioClient, never()).makeBucket(any(MakeBucketArgs.class));
    }

    @Test
    void anonymousReadPolicy_jsonContainsBucketAndGetObjectOnly() {
        String policy = MediaBucketInitializer.anonymousReadPolicy("blog-media");

        assertTrue(policy.contains("\"arn:aws:s3:::blog-media/*\""));
        assertTrue(policy.contains("\"Action\":[\"s3:GetObject\"]"));
        assertTrue(policy.contains("\"Principal\":{\"AWS\":[\"*\"]}"));
    }

    // ---------- P1-15：故障分类恢复 ----------

    /** 首次连接失败后第二次重试成功恢复 privateBucketReady=true。 */
    @Test
    void privateBucket_startupFailure_thenOnDemandRetryRecovers() throws Exception {
        initializer.retryIntervalMs = 0L;
        when(minioClient.bucketExists(any(BucketExistsArgs.class)))
                .thenThrow(new RuntimeException("connect refused"))   // 启动初始化：MinIO 不可达
                .thenThrow(new RuntimeException("connect refused"))   // 第一次按需重试：仍不可达
                .thenReturn(false);                                   // 第二次按需重试：恢复
        when(minioClient.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenThrow(new RuntimeException("NoSuchBucketPolicy"));

        initializer.initPrivateBucket();
        assertFalse(initializer.isPrivateBucketReady(), "启动失败时私有桶未就绪");
        assertFalse(initializer.isPrivateBucketPolicyViolation(), "MinIO 暂不可达不属于策略违规");

        assertFalse(initializer.ensurePrivateBucketReady(), "第一次按需重试仍失败");
        assertTrue(initializer.ensurePrivateBucketReady(), "第二次按需重试应恢复就绪");
    }

    /** 匿名策略违规为配置异常：粘性永久拒绝，即使 MinIO 恢复也不自动重试。 */
    @Test
    void anonymousPolicyViolation_isPermanent_noAutoRetry() throws Exception {
        initializer.retryIntervalMs = 0L;
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
        when(minioClient.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenReturn("{\"Statement\":[{\"Effect\":\"Allow\",\"Principal\":{\"AWS\":[\"*\"]},"
                        + "\"Action\":\"s3:GetObject\"}]}");

        initializer.initPrivateBucket();
        assertFalse(initializer.isPrivateBucketReady());
        assertTrue(initializer.isPrivateBucketPolicyViolation(), "匿名策略违规应标记为配置异常");

        // 运维侧已修复策略但服务未重启：ensure 不重试、不产生任何新的 MinIO 调用
        // （该桩仅为表达"策略已修复"的假想前提，违规短路后不会被消费，lenient 声明）
        org.mockito.Mockito.lenient()
                .when(minioClient.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenThrow(new RuntimeException("NoSuchBucketPolicy"));
        assertFalse(initializer.ensurePrivateBucketReady());
        assertFalse(initializer.ensurePrivateBucketReady());
        verify(minioClient, times(1)).bucketExists(any(BucketExistsArgs.class));
    }

    /** 节流：重试失败后节流窗口内的后续 ensure 不再冲击 MinIO。 */
    @Test
    void ensurePrivateBucketReady_throttlesWithinWindow() throws Exception {
        when(minioClient.bucketExists(any(BucketExistsArgs.class)))
                .thenThrow(new RuntimeException("connect refused"));

        initializer.initPrivateBucket();          // 启动失败
        assertFalse(initializer.ensurePrivateBucketReady());  // 立即按需重试，仍失败并武装节流
        assertFalse(initializer.ensurePrivateBucketReady());  // 窗口内 → 不再调用 MinIO
        verify(minioClient, times(2)).bucketExists(any(BucketExistsArgs.class));
    }

    /** 公开桶：启动失败后按需重试恢复就绪并补建桶。 */
    @Test
    void publicBucket_startupFailure_thenOnDemandRetryRecovers() throws Exception {
        initializer.retryIntervalMs = 0L;
        when(minioClient.bucketExists(any(BucketExistsArgs.class)))
                .thenThrow(new RuntimeException("connect refused"))
                .thenReturn(false);

        initializer.initBucket();
        assertFalse(initializer.isPublicBucketReady());

        assertTrue(initializer.ensurePublicBucketReady());
        verify(minioClient).makeBucket(any(MakeBucketArgs.class));
        verify(minioClient).setBucketPolicy(any(SetBucketPolicyArgs.class));
    }
}
