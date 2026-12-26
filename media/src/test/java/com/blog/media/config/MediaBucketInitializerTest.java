package com.blog.media.config;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.SetBucketPolicyArgs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MediaBucketInitializer 纯 Mockito 单测（不连 MinIO）：
 * bucket 已存在跳过、不存在则创建并设置匿名只读策略、MinIO 不可达容错不阻断启动。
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
}
