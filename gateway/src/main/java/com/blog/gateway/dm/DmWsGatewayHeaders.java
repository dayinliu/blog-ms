package com.blog.gateway.dm;

/** DM WS 握手注入的可信身份头（DM v1.0 §7.5），与 x-dm* 清洗前缀对齐。 */
public final class DmWsGatewayHeaders {

    /** JWT 原始到期时间（毫秒），interaction-service 到达该时刻立即断连。 */
    public static final String JWT_EXP_MS = "X-Dm-Jwt-Exp-Ms";

    /** 签票时的权威 tokenVersion，持续复核比对用。 */
    public static final String TOKEN_VERSION = "X-Dm-Token-Version";

    /** 内部服务共享令牌请求头（严禁记录值到日志）。 */
    public static final String INTERNAL_SERVICE_TOKEN = "X-Internal-Service-Token";

    private DmWsGatewayHeaders() {
    }
}
