package com.blog.gateway.dm;

import com.blog.common.core.JwtUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * DM WS 票据签发与单次消费（DM v1.0 §7.3/§7.4/§7.5）。
 *
 * <p>签票：≥256 位安全随机数 Base64URL 无填充，Redis 键 {@code dm:ws:ticket:{sha256Hex}}（原始票据摘要），
 * TTL = min(30s, JWT 剩余有效期)，NX 写入，碰撞重生成；值保存六字段
 * {@code {uid, username, role, tokenVersion, jwtExpiresAtMs, origin}}。原始票据仅经响应返回一次，绝不写日志。</p>
 *
 * <p>消费：Redis GETDEL 原子单次消费，随后校验字段完整性、签票 Origin 一致、JWT 未过期；
 * 票据重放/失效/过期/字段缺失一律失败，由调用方映射 401/403。</p>
 */
@Slf4j
@Component
public class DmWsTicketService {

    public static final String TICKET_KEY_PREFIX = "dm:ws:ticket:";
    public static final long TICKET_TTL_SECONDS = 30L;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ZoneId CN_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter ISO_CN =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX").withZone(CN_ZONE);

    private static final String DEFAULT_TRUSTED_HOSTS = "localhost,127.0.0.1,[::1]";

    private final ObjectProvider<ReactiveStringRedisTemplate> redisProvider;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Set<String> allowedOrigins;
    private final Set<String> trustedHosts;

    @Autowired
    public DmWsTicketService(ObjectProvider<ReactiveStringRedisTemplate> redisProvider,
                             @Value("${dm.ws.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
                             String allowedOriginsRaw,
                             @Value("${blog.dm.ws.trusted-hosts:" + DEFAULT_TRUSTED_HOSTS + "}")
                             String trustedHostsRaw) {
        this.redisProvider = redisProvider;
        this.allowedOrigins = parseAllowedOrigins(allowedOriginsRaw);
        this.trustedHosts = parseTrustedHosts(trustedHostsRaw);
    }

    /** 兼容 2 参单测构造（默认仅信任 localhost / 127.0.0.1 / [::1]）。 */
    public DmWsTicketService(ObjectProvider<ReactiveStringRedisTemplate> redisProvider,
                             String allowedOriginsRaw) {
        this(redisProvider, allowedOriginsRaw, DEFAULT_TRUSTED_HOSTS);
    }

    /** 签票：Origin 须已通过入口校验（受信任 Host 同源或命中允许列表）。JWT 剩余不足 1s 时直接拒绝。 */
    public reactor.core.publisher.Mono<IssueResult> issue(JwtUtil.JwtPayload payload, String origin, Instant now) {
        ReactiveStringRedisTemplate template = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (template == null) {
            return reactor.core.publisher.Mono.just(
                    new IssueResult(false, null, null, "票据签发失败，请稍后重试"));
        }
        long jwtExpiresAtMs = payload.expiresAt() == null ? 0L : payload.expiresAt().getTime();
        long remainingMs = jwtExpiresAtMs - now.toEpochMilli();
        if (remainingMs < 1000L) {
            return reactor.core.publisher.Mono.just(
                    new IssueResult(false, true, null, null, "登录即将过期，请重新登录"));
        }
        long ttlSeconds = Math.min(TICKET_TTL_SECONDS, remainingMs / 1000L);
        String ticket = newTicket();
        try {
            String value = objectMapper.writeValueAsString(java.util.Map.of(
                    "uid", String.valueOf(payload.uid()),
                    "username", payload.username() == null ? "" : payload.username(),
                    "role", payload.role() == null ? "" : payload.role(),
                    "tokenVersion", payload.effectiveTokenVersion(),
                    "jwtExpiresAtMs", jwtExpiresAtMs,
                    "origin", origin));
            Duration ttl = Duration.ofSeconds(ttlSeconds);
            String expiresAt = ISO_CN.format(now.plusSeconds(ttlSeconds));
            return template.opsForValue()
                    .setIfAbsent(TICKET_KEY_PREFIX + sha256Hex(ticket), value, ttl)
                    .flatMap(ok -> {
                        if (Boolean.TRUE.equals(ok)) {
                            return reactor.core.publisher.Mono.just(new IssueResult(true, ticket, expiresAt, null));
                        }
                        // 极端碰撞：重新生成一次并返回实际写入的新票据
                        String retryTicket = newTicket();
                        return template.opsForValue()
                                .setIfAbsent(TICKET_KEY_PREFIX + sha256Hex(retryTicket), value, ttl)
                                .map(retryOk -> Boolean.TRUE.equals(retryOk)
                                        ? new IssueResult(true, retryTicket, expiresAt, null)
                                        : new IssueResult(false, null, null, "票据签发失败，请稍后重试"));
                    })
                    .onErrorResume(e -> {
                        log.error("DM WS 票据写入失败 uid={}: {}", payload.uid(), e.getMessage());
                        return reactor.core.publisher.Mono.just(
                                new IssueResult(false, null, null, "票据签发失败，请稍后重试"));
                    });
        } catch (Exception e) {
            return reactor.core.publisher.Mono.just(new IssueResult(false, null, null, "票据签发失败，请稍后重试"));
        }
    }

    /** 消费：GETDEL 原子单次消费并解析六字段；任何缺失/过期/Origin 不一致即失败；Redis 异常失败关闭。 */
    public reactor.core.publisher.Mono<ConsumeResult> consume(String ticket, String origin, Instant now) {
        ReactiveStringRedisTemplate template = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (template == null) {
            return reactor.core.publisher.Mono.just(ConsumeResult.ofUnavailable());
        }
        return template.opsForValue().getAndDelete(TICKET_KEY_PREFIX + sha256Hex(ticket))
                .map(raw -> parseAndVerify(raw, origin, now))
                .defaultIfEmpty(ConsumeResult.ofReplay())
                .onErrorResume(e -> {
                    log.error("DM WS 票据消费异常（fail-closed）: {}", e.getMessage());
                    return reactor.core.publisher.Mono.just(ConsumeResult.ofUnavailable());
                });
    }

    private ConsumeResult parseAndVerify(String raw, String origin, Instant now) {
        try {
            JsonNode node = objectMapper.readTree(raw);
            long uid = Long.parseLong(node.path("uid").asText(""));
            String username = node.path("username").asText(null);
            String role = node.path("role").asText(null);
            int tokenVersion = node.path("tokenVersion").asInt(0);
            long jwtExpiresAtMs = node.path("jwtExpiresAtMs").asLong(0L);
            String ticketOrigin = node.path("origin").asText(null);
            if (uid <= 0 || username == null || role == null || tokenVersion < 1
                    || jwtExpiresAtMs <= 0 || ticketOrigin == null) {
                return ConsumeResult.ofReplay();
            }
            if (!ticketOrigin.equals(origin)) {
                return ConsumeResult.ofForbidden();
            }
            if (now.toEpochMilli() >= jwtExpiresAtMs) {
                return ConsumeResult.ofReplay();
            }
            return ConsumeResult.ofOk(new TicketIdentity(uid, username, role, tokenVersion, jwtExpiresAtMs));
        } catch (Exception e) {
            return ConsumeResult.ofReplay();
        }
    }

    static String newTicket() {
        byte[] buf = new byte[32];
        RANDOM.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    static String sha256Hex(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : dig) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 环境变量来源的精确允许来源集合（空串忽略；公开仓库不硬编码生产域名）。 */
    static Set<String> parseAllowedOrigins(String raw) {
        Set<String> set = new LinkedHashSet<>();
        if (raw != null) {
            for (String item : raw.split(",")) {
                String trimmed = item.trim();
                if (!trimmed.isEmpty()) {
                    set.add(trimmed.toLowerCase(Locale.ROOT));
                }
            }
        }
        return Set.copyOf(set);
    }

    /** 解析受信任 Host 集合（仅主机名，不含端口；IPv6 保留方括号形式如 [::1]）。 */
    static Set<String> parseTrustedHosts(String raw) {
        Set<String> set = new LinkedHashSet<>();
        if (raw != null) {
            for (String item : raw.split(",")) {
                String host = extractHostOnly(item.trim());
                if (host != null && !host.isEmpty()) {
                    set.add(host.toLowerCase(Locale.ROOT));
                }
            }
        }
        return Set.copyOf(set);
    }

    /** 提取 Host[:Port] 中的纯主机名。 */
    static String extractHostOnly(String hostHeader) {
        if (hostHeader == null || hostHeader.isBlank()) {
            return null;
        }
        String h = hostHeader.trim();
        if (h.startsWith("[")) {
            int close = h.indexOf(']');
            return close > 0 ? h.substring(0, close + 1) : null;
        }
        int colon = h.lastIndexOf(':');
        return colon > 0 ? h.substring(0, colon) : h;
    }

    /** Origin 形态校验：唯一、可解析、HTTP/HTTPS、严格空路径（拒绝 "/"）、无查询/片段/用户信息。 */
    static boolean isWellFormedOrigin(String origin) {
        if (origin == null || origin.isBlank() || "null".equalsIgnoreCase(origin.trim())) {
            return false;
        }
        try {
            URI uri = URI.create(origin.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            if (uri.getHost() == null || uri.getUserInfo() != null) {
                return false;
            }
            String path = uri.getRawPath();
            return (path == null || path.isEmpty())
                    && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Origin 是否同源（scheme://host[:port] 与受信入口推导一致；不信任外部伪造转发头）。 */
    static boolean isSameOrigin(String origin, String requestScheme, String requestHost) {
        if (!isWellFormedOrigin(origin) || requestScheme == null || requestHost == null) {
            return false;
        }
        try {
            URI uri = URI.create(origin.trim());
            int port = uri.getPort();
            StringBuilder expected = new StringBuilder(uri.getScheme().toLowerCase(Locale.ROOT))
                    .append("://").append(uri.getHost().toLowerCase(Locale.ROOT));
            if (port >= 0) {
                expected.append(':').append(port);
            }
            return expected.toString().equals((requestScheme.toLowerCase(Locale.ROOT) + "://"
                    + requestHost.toLowerCase(Locale.ROOT)));
        } catch (Exception e) {
            return false;
        }
    }

    /** Origin 裁决：仅当请求 Host 命中受信任主机集合时才允许走同源推导，否则严格仅认 DM_WS_ALLOWED_ORIGINS。 */
    public boolean isOriginAllowed(String origin, String requestScheme, String requestHost) {
        if (!isWellFormedOrigin(origin)) {
            return false;
        }
        String hostOnly = extractHostOnly(requestHost);
        if (hostOnly != null && trustedHosts.contains(hostOnly.toLowerCase(Locale.ROOT))
                && isSameOrigin(origin, requestScheme, requestHost)) {
            return true;
        }
        return allowedOrigins.contains(origin.trim().toLowerCase(Locale.ROOT));
    }

    public record IssueResult(boolean ok, boolean expired, String ticket, String expiresAt, String errorMessage) {
        public IssueResult(boolean ok, String ticket, String expiresAt, String errorMessage) {
            this(ok, false, ticket, expiresAt, errorMessage);
        }
    }

    public record TicketIdentity(long uid, String username, String role, int tokenVersion, long jwtExpiresAtMs) {
        public JwtUtil.JwtPayload toPayload() {
            return new JwtUtil.JwtPayload(uid, username, role, tokenVersion, null,
                    jwtExpiresAtMs > 0 ? new java.util.Date(jwtExpiresAtMs) : null);
        }
    }

    public record ConsumeResult(boolean ok, boolean replay, boolean forbidden, boolean unavailable,
                                TicketIdentity identity) {
        public static ConsumeResult ofOk(TicketIdentity identity) {
            return new ConsumeResult(true, false, false, false, identity);
        }

        public static ConsumeResult ofReplay() {
            return new ConsumeResult(false, true, false, false, null);
        }

        public static ConsumeResult ofForbidden() {
            return new ConsumeResult(false, false, true, false, null);
        }

        public static ConsumeResult ofUnavailable() {
            return new ConsumeResult(false, false, false, true, null);
        }
    }
}
