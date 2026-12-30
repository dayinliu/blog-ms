package com.blog.media.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.minio.BucketExistsArgs;
import io.minio.GetBucketPolicyArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.SetBucketPolicyArgs;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * MinIO bucket 启动初始化（契约 v1.0）：公开 bucket 不存在则创建并设置匿名公开读策略。
 *
 * <p>DM v1.0 §6.2 私信私有桶：{@code minio.private-bucket}（默认 blog-media-private）独立于公开桶，
 * 只执行检查及必要创建，<b>绝不设置匿名 GetObject 策略</b>。已存在私有桶若检测到匿名读取策略，
 * 判定为配置异常：置 {@link #isPrivateBucketReady()} 为 false 并记录错误日志，
 * 由私信私有对象服务拒绝上传（停止私信图片能力）。</p>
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

    /** 私有桶健康态：匿名读策略检出或初始化失败时为 false，私信图片能力停用。 */
    @Getter
    private volatile boolean privateBucketReady = false;

    @Override
    public void run(ApplicationArguments args) {
        initBucket();
        initPrivateBucket();
    }

    /** 幂等初始化公开桶：已存在则跳过；任何异常吞掉并告警（启动不失败）。 */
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

    /** 初始化私信私有桶：仅创建，不设置任何策略；检出匿名读策略即判配置异常。 */
    public void initPrivateBucket() {
        String bucket = properties.getPrivateBucket();
        try {
            boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!exists) {
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("MinIO 私信私有 bucket {} 已创建（无匿名访问策略）", bucket);
            } else {
                log.info("MinIO 私信私有 bucket {} 已存在", bucket);
            }
            String policy;
            try {
                policy = minioClient.getBucketPolicy(GetBucketPolicyArgs.builder().bucket(bucket).build());
            } catch (Exception noPolicy) {
                // MinIO 对未设置策略的桶抛 NoSuchBucketPolicy，属于私有桶的期望状态
                if (String.valueOf(noPolicy.getMessage()).contains("NoSuchBucketPolicy")) {
                    policy = null;
                } else {
                    throw noPolicy;
                }
            }
            if (policy != null && hasAnonymousReadPolicy(policy)) {
                log.error("MinIO 私信私有 bucket {} 检出匿名读取策略，判定配置异常，已停用私信图片能力", bucket);
                privateBucketReady = false;
                return;
            }
            privateBucketReady = true;
        } catch (Exception e) {
            privateBucketReady = false;
            log.error("MinIO 私信私有 bucket {} 初始化失败，私信图片能力停用: {}", bucket, e.getMessage());
        }
    }

    /** 精确解析桶策略 JSON（零匿名放行）：检出任何 Effect=Allow 且 Principal 含 * 的语句即视为配置异常；无法解析按失败关闭处理。 */
    static boolean hasAnonymousReadPolicy(String policyJson) {
        if (policyJson == null || policyJson.isBlank()) {
            return false;
        }
        try {
            JsonNode root = new ObjectMapper().readTree(policyJson);
            JsonNode statements = root.path("Statement");
            if (statements.isObject()) {
                return isAnonymousAllowStatement(statements);
            }
            if (!statements.isArray()) {
                // 非数组非对象（含缺失或畸形类型）无法确认安全性，fail-closed 视为不安全
                return true;
            }
            for (JsonNode st : statements) {
                if (isAnonymousAllowStatement(st)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            // 策略 JSON 损坏无法确认安全性， fail-closed 视为不安全
            return true;
        }
    }

    private static boolean isAnonymousAllowStatement(JsonNode st) {
        if (st == null || !st.isObject()) {
            return true;
        }
        if (!"Allow".equalsIgnoreCase(st.path("Effect").asText(""))) {
            return false;
        }
        return isWildcardPrincipal(st.path("Principal"));
    }

    private static boolean isWildcardPrincipal(JsonNode principal) {
        if (principal == null || principal.isMissingNode()) {
            return false;
        }
        if (principal.isTextual()) {
            return "*".equals(principal.asText().trim());
        }
        JsonNode aws = principal.path("AWS");
        if (aws.isTextual()) {
            return "*".equals(aws.asText().trim());
        }
        if (aws.isArray()) {
            for (JsonNode item : aws) {
                if ("*".equals(item.asText("").trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 匿名公开读策略：仅放行 s3:GetObject，目录列举与写操作不放行。 */
    static String anonymousReadPolicy(String bucket) {
        String statement = "{\"Effect\":\"Allow\",\"Principal\":{\"AWS\":[\"*\"]},"
                + "\"Action\":[\"s3:GetObject\"],\"Resource\":[\"arn:aws:s3:::" + bucket + "/*\"]}";
        return "{\"Version\":\"2012-10-17\",\"Statement\":[" + statement + "]}";
    }
}
