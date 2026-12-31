package com.blog.media.service.impl;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

import java.util.Iterator;

/**
 * 公共图片安全校验工具（P1-15：公开上传与私信私有上传统一复用）。
 *
 * <p>完整校验链：魔数签名 → 解码前尺寸与资源预算（单边 ≤16384、总像素 ≤4000 万、
 * GIF 帧数 ≤300 且累计像素 ≤1.2 亿）→ 真实 ImageIO 解码（WebP 走 {@link WebpSupport}
 * 容器结构解析 + 真实像素解码，解码器缺失 fail-closed）。在整图解码前即拒绝超资源预算载荷，
 * 阻断仅伪造文件头的损坏/多态载荷与解压炸弹（OOM）。</p>
 */
final class ImageSecurityValidator {

    /** 解码前总像素资源预算。 */
    static final long MAX_TOTAL_PIXELS = 40_000_000L;
    /** GIF 多帧累计像素预算。 */
    static final long MAX_GIF_CUMULATIVE_PIXELS = 120_000_000L;
    /** GIF 最大帧数。 */
    static final int MAX_GIF_FRAMES = 300;
    /** 单边最大像素。 */
    static final int MAX_SIDE_PIXELS = 16384;

    private ImageSecurityValidator() {
    }

    /**
     * 完整校验：魔数签名 + 解码前预算 + 真实解码。
     *
     * @return true = 内容与声明 MIME 一致且在资源预算内可安全解码
     */
    static boolean isAllowedImage(byte[] b, String mime) {
        return matchesImageMagic(b, mime) && isValidDecodedImage(b, mime);
    }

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

    /**
     * 解码前读尺寸检查（单边 ≤16384 & 总像素 ≤40M，GIF 帧数与累计像素上限），
     * 预算通过后才执行真实解码；WebP 走 {@link WebpSupport} 容器结构 + 真实像素解码。
     */
    static boolean isValidDecodedImage(byte[] b, String mime) {
        if ("image/webp".equals(mime)) {
            return WebpSupport.isValidWebp(b);
        }
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(b))) {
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
}
