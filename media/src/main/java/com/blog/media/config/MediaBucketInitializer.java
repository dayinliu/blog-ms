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
 * <p>P1-15 故障分类恢复：
 * <ul>
 *   <li><b>匿名策略违规（不可自动恢复）</b>：{@link #privateBucketPolicyViolation} 置位并保持粘性，
 *       {@link #ensurePrivateBucketReady()} 直接返回 false 不再重试，需人工修正配置后重启；</li>
 *   <li><b>启动时 MinIO 暂不可达（可自动恢复）</b>：仅标记未就绪；调用方经
 *       {@link #ensurePublicBucketReady()} / {@link #ensurePrivateBucketReady()} 按需重试
 *       （带 {@link #retryIntervalMs} 节流避免高频冲击），首次失败后第二次调用即可恢复。</li>
 * </ul>
 * 启动阶段任何异常仅告警不阻断服务（单测不经过本类，纯 Mockito 不受影响）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaBucketInitializer implements ApplicationRunner {

    /** 按需重试节流窗口默认值（毫秒）：避免高频冲击 MinIO。 */
    static final long DEFAULT_RETRY_INTERVAL_MS = 30_000L;

    private final MinioClient minioClient;
    private final MinioProperties properties;

    /** 重试节流窗口（毫秒），包内可见供单测调小。 */
    @Getter
    volatile long retryIntervalMs = DEFAULT_RETRY_INTERVAL_MS;

    /** 公开桶健康态：创建/策略设置失败（含 MinIO 不可达）时为 false。 */
    @Getter
    private volatile boolean publicBucketReady = false;

    /** 私有桶健康态：匿名读策略检出或初始化失败时为 false，私信图片能力停用。 */
    @Getter
    private volatile boolean privateBucketReady = false;

    /** 私有桶匿名策略违规（配置异常，不可自动恢复）：一旦置位保持粘性直到重启。 */
    @Getter
    private volatile boolean privateBucketPolicyViolation = false;

    private volatile long nextPublicRetryAt = 0L;
    private volatile long nextPrivateRetryAt = 0L;

    @Override
    public void run(ApplicationArguments args) {
        initBucket();
        initPrivateBucket();
    }

    /** 幂等初始化公开桶：已存在则跳过；任何异常吞掉并告警（启动不失败），置公开桶未就绪。 */
    public void initBucket() {
        String bucket = properties.getBucket();
        try {
            boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (exists) {
                log.info("MinIO bucket {} 已存在，跳过初始化", bucket);
                publicBucketReady = true;
                return;
            }
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            minioClient.setBucketPolicy(SetBucketPolicyArgs.builder()
                    .bucket(bucket)
                    .config(anonymousReadPolicy(bucket))
                    .build());
            publicBucketReady = true;
            log.info("MinIO bucket {} 已创建并设置匿名公开读策略", bucket);
        } catch (Exception e) {
            publicBucketReady = false;
            log.warn("MinIO bucket {} 初始化失败（服务继续启动，上传不可用直到 MinIO 恢复）: {}",
                    bucket, e.getMessage());
        }
    }

    /** 初始化私信私有桶：仅创建，不设置任何策略；检出匿名读策略即判配置异常（粘性，不可自动恢复）。 */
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
                log.error("MinIO 私信私有 bucket {} 检出匿名读取策略，判定配置异常（不可自动恢复），已停用私信图片能力", bucket);
                privateBucketPolicyViolation = true;
                privateBucketReady = false;
                return;
            }
            privateBucketPolicyViolation = false;
            privateBucketReady = true;
        } catch (Exception e) {
            // MinIO 暂不可达：可自动恢复，保持未就绪但不污染粘性策略违规标记
            privateBucketReady = false;
            log.error("MinIO 私信私有 bucket {} 初始化失败（可经 ensurePrivateBucketReady 按需重试恢复）: {}",
                    bucket, e.getMessage());
        }
    }

    /**
     * P1-15：公开桶按需就绪判定 + 节流重试。已就绪直接返回 true；
     * 未就绪时按 {@link #retryIntervalMs} 节流重新初始化（启动时 MinIO 暂不可达可自动恢复）。
     */
    public boolean ensurePublicBucketReady() {
        if (publicBucketReady) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now < nextPublicRetryAt) {
            return publicBucketReady;
        }
        synchronized (this) {
            if (System.currentTimeMillis() < nextPublicRetryAt || publicBucketReady) {
                return publicBucketReady;
            }
            nextPublicRetryAt = System.currentTimeMillis() + retryIntervalMs;
            initBucket();
            return publicBucketReady;
        }
    }

    /**
     * P1-15：私有桶按需就绪判定 + 节流重试。匿名策略违规（配置异常）粘性拒绝不重试；
     * MinIO 暂不可达按 {@link #retryIntervalMs} 节流重新初始化恢复。
     */
    public boolean ensurePrivateBucketReady() {
        if (privateBucketReady) {
            return true;
        }
        if (privateBucketPolicyViolation) {
            // 不可自动恢复：直接拒绝，不产生任何 MinIO 调用
            return false;
        }
        long now = System.currentTimeMillis();
        if (now < nextPrivateRetryAt) {
            return privateBucketReady;
        }
        synchronized (this) {
            if (System.currentTimeMillis() < nextPrivateRetryAt || privateBucketReady) {
                return privateBucketReady;
            }
            nextPrivateRetryAt = System.currentTimeMillis() + retryIntervalMs;
            initPrivateBucket();
            return privateBucketReady;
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
