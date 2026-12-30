package com.blog.gateway.filter;

import com.blog.common.core.AuthCacheKeys;
import com.blog.common.core.AuthHeaders;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.JwtUtil;
import com.blog.common.core.Result;
import com.blog.gateway.dm.DmWsGatewayHeaders;
import com.blog.gateway.dm.DmWsTicketService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * 全局认证过滤器（契约 v2.0 安全强化版 · R2-SEC-B01/B02/B03 闭环）：
 * <ol>
 *   <li>无条件按前缀大小写不敏感剥离外部请求自带的所有 {@code x-user*} 与 {@code x-dm*} 身份头（防伪造）；</li>
 *   <li>优先读取 Redis {@code user:auth:{uid}}（格式 {@code status|role|tokenVersion|banReason}）；
 *       若缓存缺失（如 Redis 重启清库或冷启动）、异常，自动回源 {@code user-service}
 *       {@code GET /internal/user/{uid}/auth-state} 核验 MySQL 权威态并回填缓存；</li>
 *   <li>严格核对封禁态（403/40301）、持久化 {@code token_version} 与角色一致性（401/40101）；
 *       缓存格式损坏或双源均不可用时，受保护路由严格 fail-closed（HTTP 503 / 50001），白名单路由安全降级为匿名访客；</li>
 *   <li>异常捕获严格限定在鉴权状态查询阶段，绝不包裹下游 {@code chain.filter}，避免误判业务异常或重复执行过滤链。</li>
 * </ol>
 *
 * <p>DM v1.0 §7：私信 WS 同链签票与握手票据裁决在 JWT + checkAuthState 之后同链短路完成
 * （禁止 Gateway 本地 {@code @RestController} 暴露签票）：</p>
 * <ol>
 *   <li>除精确无参无 Upgrade 的 {@code POST /api/v1/interaction/dm/ws-ticket} 外，
 *       任何 {@code path.startsWith("/api/v1/interaction/dm/ws")} 或任何携带 Upgrade 头的请求强制进入 WS 专门分支；</li>
 *   <li>专门分支只接受原始路径与规范化路径均精确等于 {@code GET /api/v1/interaction/dm/ws} 的标准握手，
 *       其余（含 {@code /ws/}、{@code /ws-ticket/}、错误方法、通配路由 Upgrade）一律拒绝，绝不降级普通 JWT 分支形成隧道；</li>
 *   <li>{@code rawQuery} 非空立即拒绝且不记录查询串；Origin 必填、同源或命中 {@code DM_WS_ALLOWED_ORIGINS}，
 *       且握手 Origin 与签票绑定 Origin 严格一致；</li>
 *   <li>握手使用 Redis GETDEL 单次消费票据后复核权威态，注入五个可信头并覆写
 *       {@code Sec-WebSocket-Protocol = dm.v1}（阻断 {@code ticket.*} 子协议下传）。</li>
 * </ol>
 */
@Slf4j
@Component
public class AuthGlobalFilter implements GlobalFilter, Ordered {

    /** 私信 WS 精确握手路径。 */
    static final String DM_WS_PATH = "/api/v1/interaction/dm/ws";
    /** 私信 WS 同链签票精确路径。 */
    static final String DM_WS_TICKET_PATH = "/api/v1/interaction/dm/ws-ticket";

    /** 精确公开（任何方法）。 */
    static final List<String> WHITELIST = List.of(
            "/api/v1/user/login",
            "/api/v1/user/register"
    );

    /** 前缀公开（仅 GET，强制路径段边界匹配，防止 /api/v1/search-admin 绕过）。 */
    private static final List<String> PREFIX_WHITELIST = List.of(
            "/api/v1/search",
            "/api/v1/comment/tree",
            "/v3/api-docs"
    );

    /** 精确 GET 公开。 */
    private static final List<String> EXACT_GET_WHITELIST = List.of(
            "/api/v1/article/list",
            "/api/v1/article/archives",
            "/api/v1/article/hot-authors",
            "/api/v1/category/list",
            "/api/v1/tag/list",
            "/api/v1/tag/hot"
    );

    public static final String AUTH_STATE_KEY_PREFIX = AuthCacheKeys.USER_AUTH_STATE_PREFIX;
    public static final String BANNED_KEY_PREFIX = AuthCacheKeys.USER_BANNED_PREFIX;
    public static final String TOKEN_MIN_IAT_PREFIX = AuthCacheKeys.USER_TOKEN_MIN_IAT_PREFIX;

    private static final Duration AUTH_FALLBACK_TIMEOUT = Duration.ofSeconds(2);

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String jwtSecret;
    private final String internalServiceToken;
    private final ObjectProvider<ReactiveStringRedisTemplate> redisTemplateProvider;
    private final ObjectProvider<WebClient.Builder> webClientBuilderProvider;
    private final DmWsTicketService dmWsTicketService;

    @Autowired
    public AuthGlobalFilter(ObjectProvider<ReactiveStringRedisTemplate> redisTemplateProvider,
                            ObjectProvider<WebClient.Builder> webClientBuilderProvider,
                            @Value("${blog.jwt.secret}") String jwtSecret,
                            ObjectProvider<DmWsTicketService> dmWsTicketServiceProvider,
                            @Value("${blog.internal.service-token:}") String internalServiceToken) {
        JwtUtil.requireValidSecret(jwtSecret);
        this.jwtSecret = jwtSecret;
        this.internalServiceToken = internalServiceToken == null ? "" : internalServiceToken.trim();
        this.redisTemplateProvider = redisTemplateProvider;
        this.webClientBuilderProvider = webClientBuilderProvider;
        this.dmWsTicketService = dmWsTicketServiceProvider == null ? null : dmWsTicketServiceProvider.getIfAvailable();
    }

    /** 兼容 4 参单测构造。 */
    public AuthGlobalFilter(ObjectProvider<ReactiveStringRedisTemplate> redisTemplateProvider,
                            ObjectProvider<WebClient.Builder> webClientBuilderProvider,
                            String jwtSecret,
                            ObjectProvider<DmWsTicketService> dmWsTicketServiceProvider) {
        this(redisTemplateProvider, webClientBuilderProvider, jwtSecret, dmWsTicketServiceProvider, "");
    }

    /** 兼容 2 参单测构造。 */
    public AuthGlobalFilter(ObjectProvider<ReactiveStringRedisTemplate> redisTemplateProvider,
                            String jwtSecret) {
        this(redisTemplateProvider, null, jwtSecret, null, "");
    }

    /** 兼容 3 参单测构造。 */
    public AuthGlobalFilter(ObjectProvider<ReactiveStringRedisTemplate> redisTemplateProvider,
                            ObjectProvider<WebClient.Builder> webClientBuilderProvider,
                            String jwtSecret) {
        this(redisTemplateProvider, webClientBuilderProvider, jwtSecret, null, "");
    }

    /** 白名单判定（静态，路径段边界严格匹配，便于单测）。 */
    static boolean isWhitelisted(String method, String rawPath) {
        if (rawPath == null) {
            return false;
        }
        int q = rawPath.indexOf('?');
        String path = q >= 0 ? rawPath.substring(0, q) : rawPath;
        if (WHITELIST.contains(path)) {
            return true;
        }
        boolean isGet = "GET".equals(method);
        if (isGet) {
            for (String prefix : PREFIX_WHITELIST) {
                if (path.equals(prefix) || path.startsWith(prefix + "/")) {
                    return true;
                }
            }
            if (EXACT_GET_WHITELIST.contains(path)) {
                return true;
            }
            if (path.startsWith("/api/v1/article/")
                    && path.substring("/api/v1/article/".length()).matches("\\d+")) {
                return true;
            }
            if (path.startsWith("/api/v1/user/")) {
                String rest = path.substring("/api/v1/user/".length());
                if (rest.matches("\\d+") || rest.matches("\\d+/profile")) {
                    return true;
                }
            }
            if (path.startsWith("/api/v1/interaction/")) {
                String rest = path.substring("/api/v1/interaction/".length());
                if (rest.matches("author/\\d+/(stats|followers|following)")
                        || rest.matches("user/\\d+/favorites")
                        || rest.matches("article/\\d+/status")) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String rawPath = request.getURI().getRawPath();
        String path = request.getURI().getPath();
        String method = request.getMethod() == null ? "" : request.getMethod().name();

        // 1. 无条件按大小写不敏感前缀剥离全部 x-user* / x-dm* / x-internal-* 头
        //    （覆盖 X-User-Id / X-Username / X-User-Role / X-Dm-Jwt-Exp-Ms / X-Dm-Token-Version / X-Internal-* 及未来扩展）
        ServerHttpRequest.Builder cleaned = request.mutate();
        cleaned.headers(h -> {
            List<String> toRemove = h.keySet().stream()
                    .filter(k -> {
                        if (k == null) {
                            return false;
                        }
                        String lower = k.toLowerCase(Locale.ROOT);
                        return lower.startsWith("x-user")
                                || lower.startsWith("x-dm")
                                || lower.startsWith("x-internal-");
                    })
                    .toList();
            toRemove.forEach(h::remove);
        });

        String auth = request.getHeaders().getFirst("Authorization");
        boolean hasToken = auth != null && auth.startsWith("Bearer ");
        boolean hasUpgrade = request.getHeaders().containsKey(HttpHeaders.UPGRADE);

        // DM v1.0 §7.2：任何 /api/v1/interaction/dm/ws* 路径、含编码模糊片段的 dm/ws 路径，
        // 或任何携带 Upgrade 头的请求强制进入 WS 专门分支，绝不降级到普通 JWT 分支形成隧道。
        if (isDmWsRelatedPath(rawPath, path) || hasUpgrade) {
            return handleDmWsBranch(exchange, chain, cleaned, method, rawPath, path, hasToken, auth, hasUpgrade);
        }

        // 2. 白名单路由：可选 JWT 解析，仅包裹 checkAuthState 异常降级为匿名游客，绝不包裹 chain.filter
        if (isWhitelisted(method, path)) {
            if (!hasToken) {
                return chain.filter(exchange.mutate().request(cleaned.build()).build());
            }
            JwtUtil.JwtPayload payload = parseQuietly(auth);
            if (payload == null) {
                return chain.filter(exchange.mutate().request(cleaned.build()).build());
            }
            return checkAuthState(payload)
                    .onErrorResume(e -> {
                        log.warn("白名单路由实时鉴权查询异常，安全降级为匿名游客 uid={}: {}", payload.uid(), e.getMessage());
                        return Mono.just(AuthState.ofUnavailable());
                    })
                    .flatMap(state -> {
                        if (state.allowed()) {
                            return chain.filter(exchange.mutate()
                                    .request(withIdentity(cleaned, payload)).build());
                        }
                        return chain.filter(exchange.mutate().request(cleaned.build()).build());
                    });
        }

        // 3. 强制鉴权路由：严格校验 JWT + 权威鉴权态（Redis 优先，缺失/故障回源 user-service，双源不可用 fail-closed 503）
        if (!hasToken) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "请先登录");
        }
        JwtUtil.JwtPayload payload;
        try {
            payload = JwtUtil.parse(auth.substring(7).trim(), jwtSecret);
        } catch (Exception e) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED,
                    e.getMessage() == null ? "登录已失效，请重新登录" : e.getMessage());
        }
        return checkAuthState(payload)
                .onErrorResume(e -> {
                    log.error("强制鉴权路由实时状态校验失败（fail-closed）uid={}: {}", payload.uid(), e.getMessage());
                    return Mono.just(AuthState.ofUnavailable());
                })
                .flatMap(state -> {
                    if (state.unavailable()) {
                        return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR,
                                "鉴权状态服务暂不可用，请稍后重试");
                    }
                    if (state.banned()) {
                        return reject(exchange, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN,
                                "账号已被封禁：" + state.banReason());
                    }
                    if (state.revoked()) {
                        return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED,
                                "权限已变更，请重新登录");
                    }
                    return chain.filter(exchange.mutate()
                            .request(withIdentity(cleaned, payload)).build());
                });
    }

    // ---------- DM WS 专门分支（签票同链短路 + 握手票据消费） ----------

    private Mono<Void> handleDmWsBranch(ServerWebExchange exchange, GatewayFilterChain chain,
                                        ServerHttpRequest.Builder cleaned, String method,
                                        String rawPath, String path, boolean hasToken, String auth,
                                        boolean hasUpgrade) {
        ServerHttpRequest request = exchange.getRequest();

        // 签票：仅接受精确 POST /api/v1/interaction/dm/ws-ticket（无 query、无 Upgrade）
        if (DM_WS_TICKET_PATH.equals(rawPath) && DM_WS_TICKET_PATH.equals(path)) {
            if (!"POST".equals(method) || hasUpgrade) {
                return reject(exchange, HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "非法签票请求");
            }
            if (request.getURI().getRawQuery() != null && !request.getURI().getRawQuery().isEmpty()) {
                return reject(exchange, HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "签票请求不允许查询参数");
            }
            if (!hasToken) {
                return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "请先登录");
            }
            JwtUtil.JwtPayload payload;
            try {
                payload = JwtUtil.parse(auth.substring(7).trim(), jwtSecret);
            } catch (Exception e) {
                return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "登录已失效，请重新登录");
            }
            return checkAuthState(payload)
                    .onErrorResume(e -> {
                        log.error("DM WS 签票实时状态校验失败（fail-closed）uid={}: {}", payload.uid(), e.getMessage());
                        return Mono.just(AuthState.ofUnavailable());
                    })
                    .flatMap(state -> {
                        if (state.unavailable()) {
                            return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR,
                                    "鉴权状态服务暂不可用，请稍后重试");
                        }
                        if (state.banned()) {
                            return reject(exchange, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN,
                                    "账号已被封禁：" + state.banReason());
                        }
                        if (state.revoked()) {
                            return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED,
                                    "权限已变更，请重新登录");
                        }
                        String origin = uniqueOrigin(request.getHeaders());
                        if (origin == null || dmWsTicketService == null
                                || !dmWsTicketService.isOriginAllowed(origin, request.getURI().getScheme(),
                                hostHeader(request.getHeaders()))) {
                            return reject(exchange, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, "非法来源");
                        }
                        return dmWsTicketService.issue(payload, origin.trim(), Instant.now())
                                .flatMap(result -> {
                                    if (!result.ok()) {
                                        if (result.expired()) {
                                            return reject(exchange, HttpStatus.UNAUTHORIZED,
                                                    ErrorCode.UNAUTHORIZED,
                                                    result.errorMessage() == null ? "登录即将过期，请重新登录" : result.errorMessage());
                                        }
                                        return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                                ErrorCode.SERVER_ERROR,
                                                result.errorMessage() == null ? "票据签发失败" : result.errorMessage());
                                    }
                                    return writeJsonNoStore(exchange,
                                            Result.ok(java.util.Map.of(
                                                    "ticket", result.ticket(),
                                                    "expiresAt", result.expiresAt())));
                                });
                    });
        }

        // 握手：只接受原始路径与规范化路径均精确等于 /api/v1/interaction/dm/ws 的 GET WebSocket 升级
        if (!DM_WS_PATH.equals(rawPath) || !DM_WS_PATH.equals(path)) {
            // 仅记录路径分类，绝不输出完整 URI / 查询串 / 原始凭据
            log.warn("DM WS 非法路径访问（已拒绝）: classification=non-exact-ws-path");
            return reject(exchange, HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "非法 WebSocket 路径");
        }
        if (!"GET".equals(method) || !isValidWebSocketUpgrade(request)) {
            return reject(exchange, HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "非法 WebSocket 握手");
        }
        if (request.getURI().getRawQuery() != null && !request.getURI().getRawQuery().isEmpty()) {
            // 非空 rawQuery 立即拒绝且不打查询串日志
            log.warn("DM WS 握手携带查询串（已拒绝）: classification=non-empty-query");
            return reject(exchange, HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "握手不允许查询参数");
        }
        if (dmWsTicketService == null) {
            return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "票据服务不可用");
        }
        String ticket = extractTicket(request.getHeaders());
        if (ticket == null) {
            // 禁止通过 Authorization Bearer 代替握手票据
            return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "缺少有效握手票据");
        }
        String origin = uniqueOrigin(request.getHeaders());
        if (origin == null || !dmWsTicketService.isOriginAllowed(origin, request.getURI().getScheme(),
                hostHeader(request.getHeaders()))) {
            return reject(exchange, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, "非法来源");
        }
        return dmWsTicketService.consume(ticket, origin.trim(), Instant.now())
                .flatMap(result -> {
                    if (result.unavailable()) {
                        return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR,
                                "票据服务暂不可用，请稍后重试");
                    }
                    if (result.forbidden()) {
                        return reject(exchange, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, "来源与签票不一致");
                    }
                    if (result.replay()) {
                        return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "票据无效或已使用");
                    }
                    // GETDEL 单次消费后再复核权威态（封禁 403 / 版本或角色失配 401 / 依赖不可用 503）
                    DmWsTicketService.TicketIdentity identity = result.identity();
                    return checkAuthState(identity.toPayload())
                            .onErrorResume(e -> {
                                log.error("DM WS 握手权威态复核失败（fail-closed）uid={}: {}", identity.uid(),
                                        e.getMessage());
                                return Mono.just(AuthState.ofUnavailable());
                            })
                            .flatMap(state -> {
                                if (state.unavailable()) {
                                    return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR,
                                            "鉴权状态服务暂不可用，请稍后重试");
                                }
                                if (state.banned()) {
                                    return reject(exchange, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN,
                                            "账号已被封禁：" + state.banReason());
                                }
                                if (state.revoked()) {
                                    return reject(exchange, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED,
                                            "权限已变更，请重新登录");
                                }
                                if (internalServiceToken.isBlank()) {
                                    log.error("DM WS 握手缺少内部服务共享令牌配置（fail-closed）");
                                    return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR,
                                            "网关内部认证未配置");
                                }
                                // 注入五个可信头 + 内部服务令牌（覆盖语义），剥离 Authorization 并覆写子协议为 dm.v1，阻断 ticket.* 下传
                                ServerHttpRequest wsRequest = cleaned
                                        .headers(h -> h.remove(HttpHeaders.AUTHORIZATION))
                                        .header(AuthHeaders.USER_ID, String.valueOf(identity.uid()))
                                        .header(AuthHeaders.USERNAME, identity.username())
                                        .header(AuthHeaders.USER_ROLE, identity.role())
                                        .header(DmWsGatewayHeaders.JWT_EXP_MS,
                                                String.valueOf(identity.jwtExpiresAtMs()))
                                        .header(DmWsGatewayHeaders.TOKEN_VERSION,
                                                String.valueOf(identity.tokenVersion()))
                                        .header(DmWsGatewayHeaders.INTERNAL_SERVICE_TOKEN, internalServiceToken)
                                        .header("Sec-WebSocket-Protocol", "dm.v1")
                                        .build();
                                return chain.filter(exchange.mutate().request(wsRequest).build());
                            });
                });
    }

    /**
     * 判断路径是否与私信 WS/签票相关（覆盖原始路径、规范化路径及含编码分隔符/反斜杠/点段的模糊变体）。
     */
    static boolean isDmWsRelatedPath(String rawPath, String path) {
        if (rawPath != null && rawPath.startsWith(DM_WS_PATH)) {
            return true;
        }
        if (path != null && path.startsWith(DM_WS_PATH)) {
            return true;
        }
        if (rawPath != null && rawPath.startsWith("/api/v1/interaction/dm/")) {
            String lower = rawPath.toLowerCase(Locale.ROOT);
            if (lower.contains("%2f") || lower.contains("%5c") || lower.contains("\\")
                    || lower.contains("//") || lower.contains("/./") || lower.contains("/../")
                    || lower.contains(";") || lower.contains("%")) {
                return true;
            }
        }
        return false;
    }

    /** 唯一 Origin 头取值：缺失、多个或空串返回 null。 */
    private static String uniqueOrigin(HttpHeaders headers) {
        List<String> origins = headers.get("Origin");
        if (origins == null || origins.size() != 1) {
            return null;
        }
        String origin = origins.get(0);
        return origin == null || origin.isBlank() ? null : origin;
    }

    /** Host 头（保留有效端口；IPv6 字面量补齐方括号），用于同源推导。 */
    static String hostHeader(HttpHeaders headers) {
        var host = headers.getHost();
        if (host == null) {
            return null;
        }
        String hostString = host.getHostString();
        if (hostString.indexOf(':') >= 0 && !hostString.startsWith("[")) {
            hostString = "[" + hostString + "]";
        }
        return host.getPort() >= 0 ? hostString + ":" + host.getPort() : hostString;
    }

    /** 标准 WebSocket 握手头校验：Upgrade/Connection/Key/Version。 */
    private static boolean isValidWebSocketUpgrade(ServerHttpRequest request) {
        String upgrade = request.getHeaders().getUpgrade();
        if (upgrade == null || !"websocket".equalsIgnoreCase(upgrade.trim())) {
            return false;
        }
        String connection = request.getHeaders().getFirst(HttpHeaders.CONNECTION);
        if (connection == null) {
            return false;
        }
        boolean connectionUpgrade = false;
        for (String token : connection.split(",")) {
            if ("upgrade".equalsIgnoreCase(token.trim())) {
                connectionUpgrade = true;
                break;
            }
        }
        return connectionUpgrade
                && request.getHeaders().getFirst("Sec-WebSocket-Key") != null
                && "13".equals(request.getHeaders().getFirst("Sec-WebSocket-Version"));
    }

    /** 子协议解析：仅接受恰好 dm.v1 + 一个格式正确的 ticket.*，其余一律拒绝。 */
    private static String extractTicket(HttpHeaders headers) {
        List<String> protocols = headers.get("Sec-WebSocket-Protocol");
        if (protocols == null) {
            return null;
        }
        String dmV1 = null;
        String ticket = null;
        for (String header : protocols) {
            if (header == null) {
                return null;
            }
            for (String part : header.split(",")) {
                String token = part.trim();
                if (token.isEmpty()) {
                    return null;
                }
                if ("dm.v1".equals(token)) {
                    if (dmV1 != null) {
                        return null;
                    }
                    dmV1 = token;
                } else if (token.startsWith("ticket.")) {
                    if (ticket != null) {
                        return null;
                    }
                    String value = token.substring("ticket.".length());
                    if (value.isEmpty() || value.chars().anyMatch(Character::isWhitespace)) {
                        return null;
                    }
                    ticket = value;
                } else {
                    return null;
                }
            }
        }
        return dmV1 != null && ticket != null ? ticket : null;
    }

    private Mono<Void> writeJsonNoStore(ServerWebExchange exchange, Result<?> result) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.OK);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().setCacheControl("no-store");
        try {
            byte[] body = objectMapper.writeValueAsBytes(result);
            return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
        } catch (JsonProcessingException e) {
            byte[] fallback = "{\"code\":50001,\"message\":\"internal error\"}".getBytes(StandardCharsets.UTF_8);
            return response.writeWith(Mono.just(response.bufferFactory().wrap(fallback)));
        }
    }

    // ---------- 内部方法 ----------

    private JwtUtil.JwtPayload parseQuietly(String auth) {
        try {
            return JwtUtil.parse(auth.substring(7).trim(), jwtSecret);
        } catch (Exception e) {
            return null;
        }
    }

    private ServerHttpRequest withIdentity(ServerHttpRequest.Builder cleaned, JwtUtil.JwtPayload payload) {
        return cleaned
                .header(AuthHeaders.USER_ID, String.valueOf(payload.uid()))
                .header(AuthHeaders.USERNAME, payload.username() == null ? "" : payload.username())
                .header(AuthHeaders.USER_ROLE, payload.role() == null ? "" : payload.role())
                .build();
    }

    /**
     * 实时校验权威鉴权态（R2-SEC-B02 / R2-SEC-B03）：
     * 1) 读 Redis {@code user:auth:{uid}}；命中则严格解析 status|role|tv|banReason（损坏直接 fail-closed）；
     * 2) 缓存缺失（含 Redis 重启丢数据）或 Redis 异常 → 回源 {@code user-service /internal/user/{uid}/auth-state}；
     * 3) 双源均不可用 → 返回 Mono.error，由调用方按路由类型决定 503 fail-closed 或白名单降级匿名。
     */
    private Mono<AuthState> checkAuthState(JwtUtil.JwtPayload payload) {
        ReactiveStringRedisTemplate template =
                redisTemplateProvider == null ? null : redisTemplateProvider.getIfAvailable();
        long uid = payload.uid();
        if (template == null) {
            return fetchAuthoritativeFromUserService(payload, null);
        }
        return template.opsForValue().get(AUTH_STATE_KEY_PREFIX + uid)
                .flatMap(raw -> Mono.fromCallable(() -> parseAndEvaluateCachedState(payload, raw)))
                .switchIfEmpty(Mono.defer(() -> fetchAuthoritativeFromUserService(payload, template)))
                .onErrorResume(e -> {
                    if (e instanceof MalformedAuthStateException) {
                        return Mono.error(e);
                    }
                    log.warn("Redis 读取统一鉴权态异常，尝试回源 user-service uid={}: {}", uid, e.getMessage());
                    return fetchAuthoritativeFromUserService(payload, null);
                });
    }

    /** 严格解析 Redis 缓存值 "{status}|{role}|{tokenVersion}|{banReason}"，任何格式损坏一律抛异常拒绝放行。 */
    private AuthState parseAndEvaluateCachedState(JwtUtil.JwtPayload payload, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new MalformedAuthStateException("空的鉴权态缓存值");
        }
        String[] parts = raw.split("\\|", 4);
        if (parts.length < 3) {
            throw new MalformedAuthStateException("鉴权态缓存字段缺失: " + raw);
        }
        String status = parts[0].trim();
        String role = parts[1].trim();
        if (!"ACTIVE".equals(status) && !"BANNED".equals(status)) {
            throw new MalformedAuthStateException("非法用户状态: " + status);
        }
        int currentTv;
        try {
            currentTv = Integer.parseInt(parts[2].trim());
        } catch (NumberFormatException e) {
            throw new MalformedAuthStateException("非法权限版本号: " + parts[2]);
        }
        if (currentTv < 1) {
            throw new MalformedAuthStateException("无效权限版本号: " + currentTv);
        }
        String banReason = parts.length >= 4 ? parts[3] : "";
        return evaluateAuthoritative(payload, status, role, currentTv, banReason);
    }

    /** 回源 user-service 获取数据库权威鉴权态（status/role/tokenVersion），成功时尽力回填 Redis。 */
    private Mono<AuthState> fetchAuthoritativeFromUserService(JwtUtil.JwtPayload payload,
                                                              ReactiveStringRedisTemplate backfillTemplate) {
        WebClient.Builder builder = webClientBuilderProvider == null ? null : webClientBuilderProvider.getIfAvailable();
        if (builder == null) {
            return Mono.error(new IllegalStateException("Redis 鉴权态缺失/不可用且未配置 user-service 回源客户端"));
        }
        long uid = payload.uid();
        return builder.build()
                .get()
                .uri("http://user-service/internal/user/{id}/auth-state", uid)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .bodyToMono(String.class)
                .timeout(AUTH_FALLBACK_TIMEOUT)
                .flatMap(body -> {
                    try {
                        JsonNode root = objectMapper.readTree(body);
                        int code = root.path("code").asInt(-1);
                        if (code == ErrorCode.NOT_FOUND) {
                            return Mono.just(AuthState.ofRevoked());
                        }
                        if (code != Result.OK || root.path("data").isMissingNode() || root.path("data").isNull()) {
                            return Mono.error(new IllegalStateException("user-service 权威鉴权态响应异常 code=" + code));
                        }
                        JsonNode data = root.path("data");
                        String status = data.path("status").asText("");
                        String role = data.path("role").asText("");
                        int currentTv = data.path("tokenVersion").asInt(0);
                        String banReason = data.path("banReason").asText("");
                        if ((!"ACTIVE".equals(status) && !"BANNED".equals(status)) || currentTv < 1) {
                            return Mono.error(new IllegalStateException("user-service 返回无效权威鉴权态"));
                        }
                        AuthState evaluated = evaluateAuthoritative(payload, status, role, currentTv, banReason);
                        if (backfillTemplate != null) {
                            String encoded = AuthCacheKeys.encodeAuthState(status, role, currentTv, banReason);
                            return backfillTemplate.opsForValue()
                                    .setIfAbsent(AUTH_STATE_KEY_PREFIX + uid, encoded)
                                    .onErrorReturn(false)
                                    .thenReturn(evaluated);
                        }
                        return Mono.just(evaluated);
                    } catch (Exception e) {
                        return Mono.error(new IllegalStateException("解析 user-service 权威鉴权态失败: " + e.getMessage(), e));
                    }
                });
    }

    /** 权威态裁决：封禁优先 40301，权限版本落后或角色不一致一律 40101（封堵并发登录+降权窗口与历史旧 token）。 */
    private AuthState evaluateAuthoritative(JwtUtil.JwtPayload payload,
                                            String status, String role, int currentTv, String banReason) {
        if ("BANNED".equals(status)) {
            return AuthState.ofBanned(banReason == null || banReason.isBlank() ? "违反社区规范" : banReason);
        }
        int tokenTv = payload.effectiveTokenVersion();
        if (tokenTv != currentTv) {
            return AuthState.ofRevoked();
        }
        if (role != null && !role.isBlank() && !role.equals(payload.role())) {
            return AuthState.ofRevoked();
        }
        return AuthState.ofOk();
    }

    private static final class MalformedAuthStateException extends RuntimeException {
        MalformedAuthStateException(String message) {
            super(message);
        }
    }

    private record AuthState(boolean banned, String banReason, boolean revoked, boolean unavailable) {
        static AuthState ofOk() { return new AuthState(false, null, false, false); }
        static AuthState ofBanned(String reason) { return new AuthState(true, reason, false, false); }
        static AuthState ofRevoked() { return new AuthState(false, null, true, false); }
        static AuthState ofUnavailable() { return new AuthState(false, null, false, true); }
        boolean allowed() { return !banned && !revoked && !unavailable; }
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, int code, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        try {
            byte[] body = objectMapper.writeValueAsBytes(Result.fail(code, message));
            return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
        } catch (JsonProcessingException e) {
            byte[] fallback = ("{\"code\":" + code + ",\"message\":\"" + message + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            return response.writeWith(Mono.just(response.bufferFactory().wrap(fallback)));
        }
    }

    @Override
    public int getOrder() {
        return -100;
    }
}
