package com.blog.media.service.impl;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Set;

/**
 * 私信私有路径 WebP 真实解码与容器安全校验（DM v1.0 §6.4 / DM-I-021）。
 *
 * <p>先执行 RIFF/WEBP 容器结构、已知 Chunk 白名单、VP8 / VP8L / VP8X / ANMF 帧头与动画累计像素预算校验
 * （单边 ≤16384、累计像素 ≤4000 万、动画帧数 ≤200，拒绝无有效图像子块的 ANMF 与异常未知块）；
 * 再通过 ImageIO WebP 解码器执行真实比特流像素解码（{@code reader.read(0)}），解码器缺失时严格 fail-closed 拒绝。</p>
 */
final class WebpSupport {

    /** 私有路径总像素资源预算（DM v1.0 §6.4）。 */
    static final long MAX_TOTAL_PIXELS = 40_000_000L;
    static final int MAX_SIDE_PIXELS = 16384;
    static final int MAX_ANIM_FRAMES = 200;
    private static final int MAX_SIZE_BYTES = 5 * 1024 * 1024;
    private static final Set<String> ALLOWED_CHUNKS = Set.of(
            "VP8 ", "VP8L", "VP8X", "ANIM", "ANMF", "ALPH", "ICCP", "EXIF", "XMP ");

    private WebpSupport() {
    }

    /**
     * 校验 WebP 容器结构、动画预算并执行真实 ImageIO 像素解码。
     *
     * @return true = 结构完整、在资源预算内且通过真实解码
     */
    static boolean isValidWebp(byte[] b) {
        if (!hasValidContainerAndBudget(b)) {
            return false;
        }
        return decodeStrictly(b);
    }

    /** 容器结构、白名单 Chunk、ANMF 子块与累计像素预算校验。 */
    static boolean hasValidContainerAndBudget(byte[] b) {
        if (b == null || b.length < 20 || b.length > MAX_SIZE_BYTES) {
            return false;
        }
        // RIFF 头：'RIFF' + LE32(size) + 'WEBP'
        if (b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F'
                || b[8] != 'W' || b[9] != 'E' || b[10] != 'B' || b[11] != 'P') {
            return false;
        }
        long riffSize = le32(b, 4);
        if (riffSize < 12 || riffSize + 8 != b.length) {
            // 严格要求 RIFF 声明长度与实际载荷完全一致，阻断尾部夹带
            return false;
        }
        long riffEnd = riffSize + 8;
        int pos = 12;
        boolean imageChunkSeen = false;
        boolean bitstreamSeen = false;
        long canvasWidth = 0;
        long canvasHeight = 0;
        int animFrames = 0;
        long cumulativePixels = 0;
        int guard = 0;
        while (pos + 8 <= riffEnd && guard++ < 4096) {
            String fourCc = new String(b, pos, 4, StandardCharsets.US_ASCII);
            if (!ALLOWED_CHUNKS.contains(fourCc)) {
                return false;
            }
            long chunkSize = le32(b, pos + 4);
            long payloadStart = pos + 8L;
            if (chunkSize < 0 || payloadStart + chunkSize > riffEnd) {
                return false;
            }
            switch (fourCc) {
                case "VP8 " -> {
                    long[] dims = parseVp8Dimensions(b, (int) payloadStart, chunkSize);
                    if (dims == null) {
                        return false;
                    }
                    canvasWidth = dims[0];
                    canvasHeight = dims[1];
                    cumulativePixels += dims[0] * dims[1];
                    if (cumulativePixels > MAX_TOTAL_PIXELS) {
                        return false;
                    }
                    imageChunkSeen = true;
                    bitstreamSeen = true;
                }
                case "VP8L" -> {
                    long[] dims = parseVp8lDimensions(b, (int) payloadStart, chunkSize);
                    if (dims == null) {
                        return false;
                    }
                    canvasWidth = dims[0];
                    canvasHeight = dims[1];
                    cumulativePixels += dims[0] * dims[1];
                    if (cumulativePixels > MAX_TOTAL_PIXELS) {
                        return false;
                    }
                    imageChunkSeen = true;
                    bitstreamSeen = true;
                }
                case "VP8X" -> {
                    if (chunkSize != 10) {
                        return false;
                    }
                    long w = 1 + le24(b, (int) payloadStart + 4);
                    long h = 1 + le24(b, (int) payloadStart + 7);
                    if (!checkDimensions(w, h)) {
                        return false;
                    }
                    canvasWidth = w;
                    canvasHeight = h;
                    imageChunkSeen = true;
                }
                case "ANMF" -> {
                    if (chunkSize < 16) {
                        return false;
                    }
                    animFrames++;
                    if (animFrames > MAX_ANIM_FRAMES) {
                        return false;
                    }
                    long fw = 1 + le24(b, (int) payloadStart + 6);
                    long fh = 1 + le24(b, (int) payloadStart + 9);
                    if (!checkDimensions(fw, fh)) {
                        return false;
                    }
                    cumulativePixels += fw * fh;
                    if (cumulativePixels > MAX_TOTAL_PIXELS) {
                        return false;
                    }
                    if (!hasValidAnmfSubChunk(b, (int) (payloadStart + 16), (int) (payloadStart + chunkSize), fw, fh)) {
                        return false;
                    }
                    bitstreamSeen = true;
                }
                default -> {
                    // ALPH/ICCP/EXIF/XMP /ANIM：已在白名单与边界校验内
                }
            }
            long nextPos = payloadStart + chunkSize + (chunkSize & 1L);
            if (nextPos <= pos || nextPos > riffEnd + 1L) {
                return false;
            }
            pos = (int) nextPos;
        }
        if (pos < riffEnd) {
            return false;
        }
        if (!imageChunkSeen || !bitstreamSeen) {
            return false;
        }
        return checkDimensions(canvasWidth, canvasHeight);
    }

    /** 校验 ANMF 内至少包含一个尺寸与 (expectedW, expectedH) 一致的合法 VP8 / VP8L 子块且无非法尾余字节。 */
    private static boolean hasValidAnmfSubChunk(byte[] b, int start, int end, long expectedW, long expectedH) {
        int pos = start;
        boolean frameBitstreamSeen = false;
        int guard = 0;
        while (pos + 8 <= end && guard++ < 64) {
            String subFourCc = new String(b, pos, 4, StandardCharsets.US_ASCII);
            long subSize = le32(b, pos + 4);
            long subPayload = pos + 8L;
            if (subSize < 0 || subPayload + subSize > end) {
                return false;
            }
            if ("VP8 ".equals(subFourCc)) {
                long[] dims = parseVp8Dimensions(b, (int) subPayload, subSize);
                if (dims == null || dims[0] != expectedW || dims[1] != expectedH) {
                    return false;
                }
                frameBitstreamSeen = true;
            } else if ("VP8L".equals(subFourCc)) {
                long[] dims = parseVp8lDimensions(b, (int) subPayload, subSize);
                if (dims == null || dims[0] != expectedW || dims[1] != expectedH) {
                    return false;
                }
                frameBitstreamSeen = true;
            } else if (!"ALPH".equals(subFourCc)) {
                return false;
            }
            long nextPos = subPayload + subSize + (subSize & 1L);
            if (nextPos <= pos || nextPos > end + 1L) {
                return false;
            }
            pos = (int) nextPos;
        }
        return frameBitstreamSeen && pos >= end;
    }

    private static boolean decodeStrictly(byte[] b) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(b))) {
            if (iis == null) {
                return false;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReadersByMIMEType("image/webp");
            if (!readers.hasNext()) {
                // 解码器缺失时严格 fail-closed 拒绝上传
                return false;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, false, true);
                int rw = reader.getWidth(0);
                int rh = reader.getHeight(0);
                if (!checkDimensions(rw, rh)) {
                    return false;
                }
                BufferedImage img = reader.read(0);
                return img != null && img.getWidth() == rw && img.getHeight() == rh;
            } finally {
                reader.dispose();
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static long[] parseVp8Dimensions(byte[] b, int payloadStart, long chunkSize) {
        if (chunkSize < 10
                || (b[payloadStart + 3] & 0xFF) != 0x9D
                || (b[payloadStart + 4] & 0xFF) != 0x01
                || (b[payloadStart + 5] & 0xFF) != 0x2A) {
            return null;
        }
        // VP8 关键帧位（bit 0 == 0）
        if ((b[payloadStart] & 0x01) != 0) {
            return null;
        }
        long w = le16(b, payloadStart + 6) & 0x3FFF;
        long h = le16(b, payloadStart + 8) & 0x3FFF;
        return checkDimensions(w, h) ? new long[]{w, h} : null;
    }

    private static long[] parseVp8lDimensions(byte[] b, int payloadStart, long chunkSize) {
        if (chunkSize < 5 || (b[payloadStart] & 0xFF) != 0x2F) {
            return null;
        }
        int b1 = b[payloadStart + 1] & 0xFF;
        int b2 = b[payloadStart + 2] & 0xFF;
        int b3 = b[payloadStart + 3] & 0xFF;
        int b4 = b[payloadStart + 4] & 0xFF;
        long w = 1 + (((long) (b2 & 0x3F)) << 8 | b1);
        long h = 1 + (((long) (b4 & 0x0F)) << 10 | ((long) b3) << 2 | ((b2 & 0xC0) >> 6));
        return checkDimensions(w, h) ? new long[]{w, h} : null;
    }

    private static boolean checkDimensions(long width, long height) {
        return width >= 1 && height >= 1
                && width <= MAX_SIDE_PIXELS && height <= MAX_SIDE_PIXELS
                && width * height <= MAX_TOTAL_PIXELS;
    }

    private static long le16(byte[] b, int off) {
        return ((b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8));
    }

    private static long le24(byte[] b, int off) {
        return ((b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16));
    }

    private static long le32(byte[] b, int off) {
        return ((b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24));
    }
}
