package com.blog.media.service.impl;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.contract.dto.DmPrivateObjectDTO;
import com.blog.media.config.MediaBucketInitializer;
import com.blog.media.config.MinioProperties;
import io.minio.GetBucketPolicyArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.SetBucketPolicyArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.ErrorResponse;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 私有桶初始化安全策略、私有对象上传/魔数/WebP/读取/删除单测。 */
class PrivateBucketAndMediaTest {

    private static byte[] pngBytes(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    /** 真实可解码 1x1 VP8 有损 WebP（44 字节）。 */
    private static byte[] validRealVp8Webp() {
        return java.util.Base64.getDecoder()
                .decode("UklGRiQAAABXRUJQVlA4IBgAAAAwAQCdASoBAAEAAwA0JaQAA3AA/vuUAAA=");
    }

    /** 真实可解码 1x1 VP8L 无损 WebP（38 字节）。 */
    private static byte[] validRealVp8lWebp() {
        return java.util.Base64.getDecoder()
                .decode("UklGRh4AAABXRUJQVlA4TBEAAAAvAAAAAAfQ//73v/+BiOh/AAA=");
    }

    /** 构造超像素预算的多帧 VP8X+ANMF 动画 WebP（DM-I-021）。 */
    private static byte[] oversizedAnimWebp(int frameCount, int frameW, int frameH) {
        byte[] vp8x = new byte[10];
        vp8x[0] = 0x02; // animation flag
        int wm = frameW - 1;
        int hm = frameH - 1;
        vp8x[4] = (byte) (wm & 0xFF);
        vp8x[5] = (byte) ((wm >> 8) & 0xFF);
        vp8x[6] = (byte) ((wm >> 16) & 0xFF);
        vp8x[7] = (byte) (hm & 0xFF);
        vp8x[8] = (byte) ((hm >> 8) & 0xFF);
        vp8x[9] = (byte) ((hm >> 16) & 0xFF);

        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        writeChunk(chunks, "VP8X", vp8x);
        writeChunk(chunks, "ANIM", new byte[6]);

        byte[] fakeVp8 = new byte[10];
        fakeVp8[3] = (byte) 0x9D;
        fakeVp8[4] = (byte) 0x01;
        fakeVp8[5] = (byte) 0x2A;
        ByteBuffer.wrap(fakeVp8, 6, 4).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) frameW).putShort((short) frameH);

        for (int i = 0; i < frameCount; i++) {
            ByteArrayOutputStream anmf = new ByteArrayOutputStream();
            byte[] header = new byte[16];
            header[6] = (byte) (wm & 0xFF);
            header[7] = (byte) ((wm >> 8) & 0xFF);
            header[8] = (byte) ((wm >> 16) & 0xFF);
            header[9] = (byte) (hm & 0xFF);
            header[10] = (byte) ((hm >> 8) & 0xFF);
            header[11] = (byte) ((hm >> 16) & 0xFF);
            anmf.writeBytes(header);
            writeChunk(anmf, "VP8 ", fakeVp8);
            writeChunk(chunks, "ANMF", anmf.toByteArray());
        }
        return wrapRiff(chunks.toByteArray());
    }

    /** 构造 ANMF 内无有效图像子块的伪造动画 WebP。 */
    private static byte[] emptyAnmfWebp() {
        byte[] vp8x = new byte[10];
        vp8x[0] = 0x02;
        vp8x[4] = 15;
        vp8x[7] = 15;
        byte[] anmf = new byte[16];
        anmf[6] = 15;
        anmf[9] = 15;
        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        writeChunk(chunks, "VP8X", vp8x);
        writeChunk(chunks, "ANIM", new byte[6]);
        writeChunk(chunks, "ANMF", anmf);
        return wrapRiff(chunks.toByteArray());
    }

    /** 构造 ANMF 声明尺寸与内部 VP8 子块尺寸不一致（小头大子块）或带尾余垃圾字节的动画 WebP。 */
    private static byte[] mismatchedAnmfWebp(int anmfW, int anmfH, int subW, int subH, byte[] trailingGarbage) {
        byte[] vp8x = new byte[10];
        vp8x[0] = 0x02;
        vp8x[4] = (byte) ((anmfW - 1) & 0xFF);
        vp8x[7] = (byte) ((anmfH - 1) & 0xFF);

        byte[] vp8 = new byte[10];
        vp8[3] = (byte) 0x9D;
        vp8[4] = (byte) 0x01;
        vp8[5] = (byte) 0x2A;
        ByteBuffer.wrap(vp8, 6, 4).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) subW).putShort((short) subH);

        ByteArrayOutputStream anmf = new ByteArrayOutputStream();
        byte[] header = new byte[16];
        header[6] = (byte) ((anmfW - 1) & 0xFF);
        header[9] = (byte) ((anmfH - 1) & 0xFF);
        anmf.writeBytes(header);
        writeChunk(anmf, "VP8 ", vp8);
        if (trailingGarbage != null && trailingGarbage.length > 0) {
            anmf.writeBytes(trailingGarbage);
        }

        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        writeChunk(chunks, "VP8X", vp8x);
        writeChunk(chunks, "ANIM", new byte[6]);
        writeChunk(chunks, "ANMF", anmf.toByteArray());
        return wrapRiff(chunks.toByteArray());
    }

    private static byte[] simpleVp8Webp(int width, int height) {
        byte[] vp8 = new byte[10];
        vp8[3] = (byte) 0x9D;
        vp8[4] = (byte) 0x01;
        vp8[5] = (byte) 0x2A;
        ByteBuffer.wrap(vp8, 6, 4).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) width).putShort((short) height);
        return riffWebp("VP8 ", vp8);
    }

    private static byte[] multiChunkVp8xWebp(int width, int height) {
        byte[] vp8x = new byte[10];
        int wm = width - 1;
        int hm = height - 1;
        vp8x[4] = (byte) (wm & 0xFF);
        vp8x[5] = (byte) ((wm >> 8) & 0xFF);
        vp8x[6] = (byte) ((wm >> 16) & 0xFF);
        vp8x[7] = (byte) (hm & 0xFF);
        vp8x[8] = (byte) ((hm >> 8) & 0xFF);
        vp8x[9] = (byte) ((hm >> 16) & 0xFF);

        byte[] vp8 = new byte[10];
        vp8[3] = (byte) 0x9D;
        vp8[4] = (byte) 0x01;
        vp8[5] = (byte) 0x2A;
        ByteBuffer.wrap(vp8, 6, 4).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) width).putShort((short) height);

        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        writeChunk(chunks, "VP8X", vp8x);
        writeChunk(chunks, "VP8 ", vp8);
        return wrapRiff(chunks.toByteArray());
    }

    private static byte[] vp8xOnlyWebp(int width, int height) {
        byte[] vp8x = new byte[10];
        vp8x[4] = (byte) (width - 1);
        vp8x[7] = (byte) (height - 1);
        return riffWebp("VP8X", vp8x);
    }

    private static byte[] riffWebp(String fourCc, byte[] payload) {
        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        writeChunk(chunks, fourCc, payload);
        return wrapRiff(chunks.toByteArray());
    }

    private static void writeChunk(ByteArrayOutputStream out, String fourCc, byte[] payload) {
        out.writeBytes(fourCc.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        byte[] sz = new byte[4];
        ByteBuffer.wrap(sz).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.length);
        out.writeBytes(sz);
        out.writeBytes(payload);
        if ((payload.length & 1) == 1) {
            out.write(0);
        }
    }

    private static byte[] wrapRiff(byte[] chunks) {
        byte[] res = new byte[12 + chunks.length];
        System.arraycopy("RIFF".getBytes(), 0, res, 0, 4);
        ByteBuffer.wrap(res, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(4 + chunks.length);
        System.arraycopy("WEBP".getBytes(), 0, res, 8, 4);
        System.arraycopy(chunks, 0, res, 12, chunks.length);
        return res;
    }

    @Test
    void privateBucketNeverSetsAnonymousPolicyAndDetectsExposure() throws Exception {
        MinioClient minio = mock(MinioClient.class);
        MinioProperties props = new MinioProperties();
        props.setBucket("blog-media");
        props.setPrivateBucket("blog-media-private");
        MediaBucketInitializer init = new MediaBucketInitializer(minio, props);

        // 桶不存在 -> 创建，不设策略，无策略 -> ready
        when(minio.bucketExists(any())).thenReturn(false);
        when(minio.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenThrow(new RuntimeException("NoSuchBucketPolicy"));
        init.initPrivateBucket();
        assertThat(init.isPrivateBucketReady()).isTrue();
        verify(minio).makeBucket(any(MakeBucketArgs.class));
        verify(minio, never()).setBucketPolicy(any(SetBucketPolicyArgs.class));

        // 检出带空白的匿名策略 -> 停用
        when(minio.bucketExists(any())).thenReturn(true);
        when(minio.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenReturn("{\"Statement\":[{\"Effect\":\"Allow\",\"Principal\":{\"AWS\": [ \"*\" ]},\"Action\":\"s3:GetObject\"}]}");
        init.initPrivateBucket();
        assertThat(init.isPrivateBucketReady()).isFalse();

        // SEC-M03：检出 s3:Get* 与 s3:ListBucket 匿名放行 -> 停用
        when(minio.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenReturn("{\"Statement\":[{\"Effect\":\"Allow\",\"Principal\":{\"AWS\":[\"*\"]},\"Action\":\"s3:Get*\"}]}");
        init.initPrivateBucket();
        assertThat(init.isPrivateBucketReady()).isFalse();

        when(minio.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenReturn("{\"Statement\":[{\"Effect\":\"Allow\",\"Principal\":\"*\",\"Action\":\"s3:ListBucket\"}]}");
        init.initPrivateBucket();
        assertThat(init.isPrivateBucketReady()).isFalse();

        // 损坏策略 JSON -> fail-closed 停用
        when(minio.getBucketPolicy(any(GetBucketPolicyArgs.class))).thenReturn("{not-json");
        init.initPrivateBucket();
        assertThat(init.isPrivateBucketReady()).isFalse();

        // 单对象 Statement 且匿名 Allow -> 停用
        when(minio.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenReturn("{\"Statement\":{\"Effect\":\"Allow\",\"Principal\":{\"AWS\":[\"*\"]},\"Action\":\"s3:GetObject\"}}");
        init.initPrivateBucket();
        assertThat(init.isPrivateBucketReady()).isFalse();

        // 非数组非对象 Statement -> fail-closed 停用
        when(minio.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenReturn("{\"Statement\":\"invalid\"}");
        init.initPrivateBucket();
        assertThat(init.isPrivateBucketReady()).isFalse();

        // 单对象 Statement 且受限 Principal -> 允许就绪
        when(minio.getBucketPolicy(any(GetBucketPolicyArgs.class)))
                .thenReturn("{\"Statement\":{\"Effect\":\"Allow\",\"Principal\":{\"AWS\":[\"arn:aws:iam::123456789012:user/svc\"]},\"Action\":\"s3:GetObject\"}}");
        init.initPrivateBucket();
        assertThat(init.isPrivateBucketReady()).isTrue();
    }

    @Test
    void storeValidatesBucketReadySizeExtMimeMagicAndStores() throws Exception {
        MinioClient minio = mock(MinioClient.class);
        MinioProperties props = new MinioProperties();
        props.setPrivateBucket("blog-media-private");
        MediaBucketInitializer init = mock(MediaBucketInitializer.class);
        PrivateObjectStorageServiceImpl svc = new PrivateObjectStorageServiceImpl(minio, props, init);

        // 桶未就绪 -> 50001（P1-15：走 ensurePrivateBucketReady 按需重试入口）
        when(init.ensurePrivateBucketReady()).thenReturn(false);
        assertThatThrownBy(() -> svc.store(new byte[]{1}, "a.png", "image/png"))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(ErrorCode.SERVER_ERROR);

        when(init.ensurePrivateBucketReady()).thenReturn(true);
        // 空、SVG、伪装、超 5MiB
        assertThatThrownBy(() -> svc.store(new byte[0], "a.png", "image/png")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.store(new byte[5 * 1024 * 1024 + 1], "a.png", "image/png")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.store("<svg/>".getBytes(), "a.svg", "image/svg+xml")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.store("not-a-jpg".getBytes(), "a.jpg", "image/jpeg")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.store(pngBytes(2, 2), "a.jpg", "image/jpeg")).isInstanceOf(BizException.class);

        // 合法 PNG
        byte[] png = pngBytes(4, 4);
        DmPrivateObjectDTO dto = svc.store(png, "photo.png", "image/png");
        assertThat(dto.getObjectKey()).matches("^dm/\\d{4}/\\d{2}/[0-9a-f]{32}\\.png$");
        assertThat(dto.getContentType()).isEqualTo("image/png");
        assertThat(dto.getSize()).isEqualTo(png.length);
        verify(minio).putObject(any(PutObjectArgs.class));

        // 真实可解码 WebP
        byte[] webp = validRealVp8Webp();
        DmPrivateObjectDTO webpDto = svc.store(webp, "pic.webp", "image/webp");
        assertThat(webpDto.getObjectKey()).endsWith(".webp");
        // DM-I-021：仅伪造 VP8 头的损坏 WebP 必须拒绝
        assertThatThrownBy(() -> svc.store(multiChunkVp8xWebp(8, 8), "forged.webp", "image/webp"))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void webpSupportRequiresRealDecodeAndEnforcesAnimPixelBudget() {
        assertThat(WebpSupport.isValidWebp(validRealVp8Webp())).isTrue();
        assertThat(WebpSupport.isValidWebp(validRealVp8lWebp())).isTrue();
        // DM-I-021：仅伪造 10 字节 VP8 头 + 无有效比特流载荷 -> 必须拒绝
        assertThat(WebpSupport.isValidWebp(simpleVp8Webp(16, 16))).isFalse();
        assertThat(WebpSupport.isValidWebp(multiChunkVp8xWebp(32, 24))).isFalse();
        assertThat(WebpSupport.isValidWebp(vp8xOnlyWebp(32, 24))).isFalse();
        assertThat(WebpSupport.isValidWebp(simpleVp8Webp(10000, 10000))).isFalse(); // > 40M pixels
        // 超累计像素预算的多帧动画 WebP（5 * 3000 * 3000 = 45M > 40M）-> 拒绝
        assertThat(WebpSupport.isValidWebp(oversizedAnimWebp(5, 3000, 3000))).isFalse();
        // ANMF 缺失有效 VP8/VP8L 子块 -> 拒绝
        assertThat(WebpSupport.isValidWebp(emptyAnmfWebp())).isFalse();
        // 小 ANMF 头 + 大子块尺寸 -> 容器校验即拒绝
        assertThat(WebpSupport.hasValidContainerAndBudget(mismatchedAnmfWebp(16, 16, 64, 64, null))).isFalse();
        // ANMF 子块后带尾余垃圾字节 -> 容器校验即拒绝
        assertThat(WebpSupport.hasValidContainerAndBudget(mismatchedAnmfWebp(16, 16, 16, 16, new byte[]{1, 2}))).isFalse();
        assertThat(WebpSupport.isValidWebp(new byte[10])).isFalse();
    }

    @Test
    void loadAndDeleteEnforceObjectKeyAndDistinguishNoSuchKeyFromOutage() throws Exception {
        MinioClient minio = mock(MinioClient.class);
        MinioProperties props = new MinioProperties();
        props.setPrivateBucket("blog-media-private");
        MediaBucketInitializer init = mock(MediaBucketInitializer.class);
        when(init.ensurePrivateBucketReady()).thenReturn(true);
        PrivateObjectStorageServiceImpl svc = new PrivateObjectStorageServiceImpl(minio, props, init);

        // 非法对象键（目录穿越/URL/公开桶键）
        assertThatThrownBy(() -> svc.load("../secret.png")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.load("2026/12/0123456789abcdef0123456789abcdef.png")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.delete("https://evil.example/a.png")).isInstanceOf(BizException.class);

        String validKey = "dm/2026/12/0123456789abcdef0123456789abcdef.png";
        // NoSuchKey -> 40401
        ErrorResponseException noSuchKey = mock(ErrorResponseException.class);
        ErrorResponse errResp = mock(ErrorResponse.class);
        when(errResp.code()).thenReturn("NoSuchKey");
        when(noSuchKey.errorResponse()).thenReturn(errResp);
        when(minio.getObject(any(GetObjectArgs.class))).thenThrow(noSuchKey);
        assertThatThrownBy(() -> svc.load(validKey))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(ErrorCode.NOT_FOUND);

        // 其他故障 -> 50001
        when(minio.getObject(any(GetObjectArgs.class))).thenThrow(new RuntimeException("network down"));
        assertThatThrownBy(() -> svc.load(validKey))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(ErrorCode.SERVER_ERROR);

        // 正常读取
        GetObjectResponse resp = mock(GetObjectResponse.class);
        when(resp.readAllBytes()).thenReturn(new byte[]{1, 2, 3});
        when(minio.getObject(any(GetObjectArgs.class))).thenReturn(resp);
        assertThat(svc.load(validKey)).containsExactly(1, 2, 3);

        // 删除幂等
        svc.delete(validKey);
        verify(minio).removeObject(any(RemoveObjectArgs.class));
    }
}
