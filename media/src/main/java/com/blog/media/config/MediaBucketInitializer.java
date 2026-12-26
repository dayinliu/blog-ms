package com.blog.media.config;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.SetBucketPolicyArgs;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * MinIO bucket 启动初始化（契约 v1.0）：bucket 不存在则创建并设置匿名公开读策略。
 *
 * <p>容错：MinIO 暂不可达时仅记录告警，不阻断服务启动（单测不经过本类，纯 Mockito 不受影响）；
 * MinIO 恢复后重启服务即可补建。策略允许匿名 s3:GetObject（公开读），写操作仍走带凭据的上传接口。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaBucketInitializer implements ApplicationRunner {

    private final MinioClient minioClient;
    private final MinioProperties properties;

    @Override
    public void run(ApplicationArguments args) {
        initBucket();
    }

    /** 幂等初始化：已存在则跳过；任何异常吞掉并告警（启动不失败）。 */
    public void initBucket() {
        String bucket = properties.getBucket();
        try {
            boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (exists) {
                log.info("MinIO bucket {} 已存在，跳过初始化", bucket);
                return;
            }
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            minioClient.setBucketPolicy(SetBucketPolicyArgs.builder()
                    .bucket(bucket)
                    .config(anonymousReadPolicy(bucket))
                    .build());
            log.info("MinIO bucket {} 已创建并设置匿名公开读策略", bucket);
        } catch (Exception e) {
            log.warn("MinIO bucket {} 初始化失败（服务继续启动，上传不可用直到 MinIO 恢复）: {}",
                    bucket, e.getMessage());
        }
    }

    /** 匿名公开读策略：仅放行 s3:GetObject，目录列举与写操作不放行。 */
    static String anonymousReadPolicy(String bucket) {
        String statement = "{\"Effect\":\"Allow\",\"Principal\":{\"AWS\":[\"*\"]},"
                + "\"Action\":[\"s3:GetObject\"],\"Resource\":[\"arn:aws:s3:::" + bucket + "/*\"]}";
        return "{\"Version\":\"2012-10-17\",\"Statement\":[" + statement + "]}";
    }
}
